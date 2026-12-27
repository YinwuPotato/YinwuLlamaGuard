package org.yinwu.llamaguard.defense;

import net.yinwu.lib.scheduler.SchedulerUtil;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Llama;
import org.bukkit.entity.LlamaSpit;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.TraderLlama;
import org.bukkit.util.Vector;
import org.yinwu.llamaguard.YinwuLlamaGuardPlugin;
import org.yinwu.llamaguard.config.LlamaGuardConfig;
import org.yinwu.llamaguard.data.LlamaStatsStore;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 防卫调度核心。线程模型（Folia 关键，别改错）：
 *
 * <pre>
 * 全局定时器（初始延迟 1L，周期 check-interval-ticks）
 *   └─ 只取在线玩家快照并派发
 *      └─ atEntity(玩家)  ← 玩家所属区域线程
     *         ├─ 取附近羊驼，同轮按 UUID 去重
 *         └─ atEntity(羊驼) ← 羊驼所属区域线程
 *            ├─ 在羊驼自己的线程里取附近实体 → 选最近的幻翼（不跨区域读实体）
 *            ├─ setTarget（保留原版机制）
 *            └─ 额外补发 LlamaSpit（带预判），受冷却与全局上限约束
 * </pre>
 *
 * 绝不跨区域调用 setTarget / getNearbyEntities，也不在别的线程里碰实体。
 */
public class LlamaDefenseManager {

    private final YinwuLlamaGuardPlugin plugin;
    private final LlamaGuardConfig config;
    private final LlamaStatsStore stats;

    private Object task;

    /** 每只羊驼上次额外发射的时间戳（毫秒）。 */
    private final Map<UUID, Long> lastExtraSpit = new ConcurrentHashMap<>();

    /** 羊驼 → 主人 UUID。在羊驼自己的区域线程里刷新，供击杀提示用（避免跨区域取实体）。 */
    private final Map<UUID, UUID> llamaOwners = new ConcurrentHashMap<>();

    /** 当前这一秒内插件发射了多少发（全局限流用）。 */
    private volatile AtomicInteger spitsThisWindow = new AtomicInteger();
    private volatile long windowStart = System.currentTimeMillis();
    private final AtomicInteger rateLimitedTotal = new AtomicInteger();
    private final AtomicInteger extraSpitsTotal = new AtomicInteger();

    /** 上一轮扫描的统计（供 /ylg info）。 */
    private final AtomicInteger handledLlamas = new AtomicInteger();
    private volatile int lastHandled;
    private volatile long lastDispatchMicros;
    private final AtomicInteger noSolutionTotal = new AtomicInteger();
    private volatile double lastFlightTicks;
    private volatile double lastLaunchPitch;
    private volatile String lastArc = "-";

    /** 一次锁定的目标与对应弹道解。 */
    private record Engagement(Phantom target, BallisticSolver.Solution solution) {
    }

    /** 目标搜索结果；sawPhantom 只用于区分“附近没幻翼”和“有幻翼但打不到”。 */
    private record TargetSearch(Engagement engagement, boolean sawPhantom) {
    }

    public LlamaDefenseManager(YinwuLlamaGuardPlugin plugin, LlamaGuardConfig config, LlamaStatsStore stats) {
        this.plugin = plugin;
        this.config = config;
        this.stats = stats;
    }

    // ---- 生命周期 ----

    public void start() {
        start(config.checkIntervalTicks());
    }

    public void restart(long intervalTicks) {
        stop();
        start(intervalTicks);
    }

    private void start(long intervalTicks) {
        long period = Math.max(1L, intervalTicks);
        task = plugin.scheduler().globalTimer(this::tick, 1L, period);
        plugin.debug("防卫扫描已启动：周期 " + period + " tick");
    }

    public void stop() {
        if (task != null) {
            SchedulerUtil.cancel(task);
            task = null;
            plugin.debug("防卫扫描已停止");
        }
    }

    // ---- 全局区域线程 ----

    private void tick() {
        long begin = System.nanoTime();

        // 上一轮派发出去的羊驼处理量（异步执行，取下一轮开头读到的值）
        lastHandled = handledLlamas.get();

        long now = System.currentTimeMillis();
        if (now - windowStart >= 1000L) {
            windowStart = now;
            // 更换窗口而非清零，避免上个窗口未完成的投射回滚到本窗口。
            spitsThisWindow = new AtomicInteger();
            lastExtraSpit.entrySet().removeIf(e -> now - e.getValue() >= config.extraSpitCooldownMillis());
        }

        handledLlamas.set(0);
        var scheduled = ConcurrentHashMap.<UUID>newKeySet();
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            plugin.scheduler().atEntity(player, () -> scanForPlayer(player, scheduled));
        }

        lastDispatchMicros = (System.nanoTime() - begin) / 1000L;
    }

    // ---- 玩家所属区域线程 ----

    private void scanForPlayer(Player player, java.util.Set<UUID> scheduled) {
        if (!config.enabled() || !player.isOnline() || player.isDead()) {
            return;
        }

        double radius = config.playerRadius();
        List<Entity> nearby = player.getNearbyEntities(radius, radius, radius);

        // 玩家范围只决定哪些羊驼参战。幻翼可能在玩家范围外、羊驼射程内。
        int max = config.maxLlamasPerPlayer();
        int count = 0;
        for (Entity entity : nearby) {
            if (!(entity instanceof Llama llama) || !isEligible(llama, player, radius)) continue;
            if (!scheduled.add(llama.getUniqueId())) continue;
            count++;
            handledLlamas.incrementAndGet();
            plugin.scheduler().atEntity(llama, () -> handleLlama(llama));
            if (max > 0 && count >= max) break;
        }
    }

    /** 参战条件：类型、驯服、以及（可选的）真实球体距离。 */
    private boolean isEligible(Llama llama, Player player, double radius) {
        if (llama.isDead() || !llama.isValid()) {
            return false;
        }
        if (llama instanceof TraderLlama && !config.includeTraderLlamas()) {
            return false;
        }
        if (config.onlyTamed() && !llama.isTamed()) {
            return false;
        }
        if (config.useSphereCheck()
                && llama.getWorld().equals(player.getWorld())
                && llama.getLocation().distance(player.getLocation()) > radius) {
            return false;
        }
        return true;
    }

    // ---- 羊驼所属区域线程 ----

    private void handleLlama(Llama llama) {
        if (!config.enabled() || llama.isDead() || !llama.isValid()) {
            return;
        }

        LlamaStatsStore.Entry entry = stats.peek(llama.getUniqueId());
        if (entry != null && !entry.enabled) {
            return;
        }

        // 顺手刷新主人缓存（此刻在羊驼自己的线程上，读它是安全的）
        if (llama instanceof Tameable tameable && tameable.getOwner() instanceof Player owner) {
            llamaOwners.put(llama.getUniqueId(), owner.getUniqueId());
        } else {
            llamaOwners.remove(llama.getUniqueId());
        }

        // 保留原版机制：羊驼正忙着打别的东西（比如狼）时不抢
        LivingEntity current = llama.getTarget();
        if (config.modeUsesVanillaAi() && config.keepVanillaTargets()
                && current != null && !(current instanceof Phantom)
                && !current.isDead() && current.isValid()) {
            return;
        }

        TargetSearch search = findEngagement(llama);
        Engagement engagement = search.engagement();
        if (engagement == null) {
            if (search.sawPhantom()) {
                noSolutionTotal.incrementAndGet();
            }
            // 没有弹道解就不攻击；连原版 AI 的幻翼目标也清掉，避免继续空吐
            if (config.clearUnreachableTargets() && llama.getTarget() instanceof Phantom) {
                llama.setTarget(null);
            }
            return;
        }

        Phantom target = engagement.target();
        if (entry != null) entry.lastSeen = System.currentTimeMillis();

        if (config.modeUsesVanillaAi()) {
            llama.setTarget(target);
        }

        if (config.modeUsesExtraSpit()) {
            maybeExtraSpit(llama, target, engagement.solution());
        }
    }

    /**
     * 在自己（羊驼）的区域线程里查询附近幻翼，并逐只解算弹道。
     * 选择飞行时间最短的可命中目标；全部无解则返回 null（停火）。
     */
    private TargetSearch findEngagement(Llama llama) {
        double h = config.targetRadiusHorizontal();
        double v = config.targetRadiusVertical();
        Vector origin = llama.getEyeLocation().toVector();
        double maxDistance = config.extraSpitMaxDistance();

        Engagement best = null;
        double bestScore = Double.MAX_VALUE;
        boolean sawPhantom = false;
        for (Entity entity : llama.getNearbyEntities(h, v, h)) {
            if (!(entity instanceof Phantom phantom) || phantom.isDead() || !phantom.isValid()) {
                continue;
            }
            sawPhantom = true;

            Vector target = phantom.getBoundingBox().getCenter();
            double horizontalDistance = Math.hypot(
                    target.getX() - origin.getX(),
                    target.getZ() - origin.getZ());
            if (horizontalDistance > maxDistance) {
                continue;
            }

            List<BallisticSolver.Solution> solutions = BallisticSolver.solve(
                    origin,
                    target,
                    phantom.getVelocity(),
                    ballisticSpeed(),
                    config.extraSpitGravity(),
                    config.extraSpitDrag(),
                    config.extraSpitMaxFlightTicks());
            if (solutions.isEmpty()) {
                continue;
            }

            BallisticSolver.Solution solution = config.extraSpitTrajectory().equals("high")
                    ? solutions.get(solutions.size() - 1)
                    : solutions.get(0);
            double score = solution.flightTicks() + Math.sqrt(origin.distanceSquared(target)) * 0.02;
            if (score < bestScore) {
                bestScore = score;
                best = new Engagement(phantom, solution);
            }
        }
        return new TargetSearch(best, sawPhantom);
    }

    /** 纯原版 AI 模式的弹道按原版 1.5 计算；插件补发模式才使用配置速度。 */
    private double ballisticSpeed() {
        return config.modeUsesExtraSpit() ? config.extraSpitSpeed() : 1.5;
    }

    /**
     * 额外补发一发 LlamaSpit —— 只提高频率，不改变伤害（投射物走原版逻辑）。
     * 距离、冷却、全局限流三道闸门。
     */
    private void maybeExtraSpit(Llama llama, Phantom target, BallisticSolver.Solution solution) {
        UUID id = llama.getUniqueId();
        long now = System.currentTimeMillis();

        Long last = lastExtraSpit.get(id);
        if (last != null && now - last < config.extraSpitCooldownMillis()) {
            return;
        }

        Location eye = llama.getEyeLocation();
        Vector direction = solution.launchVelocity();
        if (direction.lengthSquared() < 1.0E-6) {
            return;
        }

        double inaccuracy = config.extraSpitInaccuracy();
        if (inaccuracy > 0.0) {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            direction.add(new Vector(
                    random.nextGaussian() * inaccuracy * 0.01,
                    random.nextGaussian() * inaccuracy * 0.01,
                    random.nextGaussian() * inaccuracy * 0.01));
        }
        direction.normalize().multiply(config.extraSpitSpeed());

        AtomicInteger window = spitsThisWindow;
        if (!reserve(window, config.maxSpitsPerSecond())) {
            rateLimitedTotal.incrementAndGet();
            return;
        }
        LlamaSpit spit = null;
        try {
            spit = llama.launchProjectile(LlamaSpit.class, direction);
            if (spit == null) return;
        } finally {
            if (spit == null) window.decrementAndGet();
        }

        lastExtraSpit.put(id, now);
        extraSpitsTotal.incrementAndGet();
        lastFlightTicks = solution.flightTicks();
        lastLaunchPitch = solution.pitchDegrees();
        lastArc = solution.arc() == BallisticSolver.Arc.FLAT ? "平射" : "高抛";

        if (config.extraSpitPlaySound()) {
            llama.getWorld().playSound(eye, Sound.ENTITY_LLAMA_SPIT, 1.0f, 1.0f);
        }
        plugin.debug("额外发射：羊驼 " + id + " → 幻翼 " + target.getUniqueId()
                + "，速度 " + String.format("%.2f", direction.length()) + " 格/tick"
                + "，飞行 " + String.format("%.2f", solution.flightTicks()) + " tick"
                + "，仰角 " + String.format("%.1f", solution.pitchDegrees()) + "°"
                + "，" + lastArc + "（本轮已发 " + spitsThisWindow.get() + " 发）");
    }

    private static boolean reserve(AtomicInteger window, int limit) {
        int previous;
        do {
            previous = window.get();
            if (limit > 0 && previous >= limit) return false;
        } while (!window.compareAndSet(previous, previous + 1));
        return true;
    }

    // ---- 供 /ylg info ----

    public int lastHandledLlamas() {
        return lastHandled;
    }

    public long lastDispatchMicros() {
        return lastDispatchMicros;
    }

    public int extraSpitsTotal() {
        return extraSpitsTotal.get();
    }

    public int rateLimitedTotal() {
        return rateLimitedTotal.get();
    }

    public int currentSpitRate() {
        return spitsThisWindow.get();
    }

    public int trackedLlamas() {
        return lastExtraSpit.size();
    }

    public int noSolutionTotal() {
        return noSolutionTotal.get();
    }

    public double lastFlightTicks() {
        return lastFlightTicks;
    }

    public double lastLaunchPitch() {
        return lastLaunchPitch;
    }

    public String lastArc() {
        return lastArc;
    }

    /** 击杀提示用：取这只羊驼的主人 UUID（可能为 null）。 */
    public UUID ownerOf(UUID llamaId) {
        return llamaOwners.get(llamaId);
    }
}
