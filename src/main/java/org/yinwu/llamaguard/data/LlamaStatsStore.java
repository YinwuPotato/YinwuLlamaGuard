package org.yinwu.llamaguard.data;

import net.yinwu.lib.scheduler.SchedulerUtil;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.yinwu.llamaguard.YinwuLlamaGuardPlugin;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 羊驼统计与开关的持久化（data.yml）。
 *
 * <p>内存里用 ConcurrentHashMap（会被多个区域线程访问）；落盘走异步调度器，
 * 不在区域线程里做文件 IO。
 */
public class LlamaStatsStore {

    /** 一只羊驼的记录。 */
    public static final class Entry {
        public volatile int spits;
        public volatile int kills;
        public volatile boolean enabled = true;
        public volatile long lastSeen = System.currentTimeMillis();
    }

    private final YinwuLlamaGuardPlugin plugin;
    private final File file;
    private volatile Map<UUID, Entry> entries = new ConcurrentHashMap<>();
    private final Object updates = new Object();
    private volatile boolean loaded;
    private volatile boolean writable;
    private final AtomicBoolean dirty = new AtomicBoolean(false);
    private Object saveTask;

    public LlamaStatsStore(YinwuLlamaGuardPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "data.yml");
    }

    /** 取记录，没有就新建。 */
    public Entry entry(UUID id) {
        return entries.computeIfAbsent(id, k -> new Entry());
    }

    /** 只读查询，可能为 null。 */
    public Entry peek(UUID id) {
        return entries.get(id);
    }

    public int size() {
        return entries.size();
    }

    /** 成组更新统计，避免多个区域同时计数和加载时丢失修改。 */
    public Entry update(UUID id, java.util.function.Consumer<Entry> action) {
        synchronized (updates) {
            Entry entry = entry(id);
            action.accept(entry);
            entry.lastSeen = System.currentTimeMillis();
            markDirty();
            return entry;
        }
    }

    public void markDirty() {
        dirty.set(true);
    }

    public boolean isLoaded() {
        return loaded && writable;
    }

    // ---- 读写 ----

    /** 先完整解析，再替换快照。若有尚未保存的运行时修改，优先保留内存数据。 */
    public synchronized boolean load() {
        if (isLoaded() && dirty.get()) return true;
        Map<UUID, Entry> snapshot = new ConcurrentHashMap<>();
        YamlConfiguration yml = new YamlConfiguration();
        try {
            if (file.exists()) yml.load(file);
        } catch (IOException | org.bukkit.configuration.InvalidConfigurationException ex) {
            writable = false;
            plugin.getLogger().warning("读取 data.yml 失败，已暂停写入以保护原文件: " + ex.getMessage());
            return false;
        }
        ConfigurationSection section = yml.getConfigurationSection("llamas");
        if (section == null && yml.contains("llamas")) {
            writable = false;
            plugin.getLogger().warning("data.yml 中的 llamas 格式无效，已暂停写入");
            return false;
        }
        if (section != null) for (String key : section.getKeys(false)) {
            try {
                UUID id = UUID.fromString(key);
                Entry entry = new Entry();
                entry.spits = section.getInt(key + ".spits", 0);
                entry.kills = section.getInt(key + ".kills", 0);
                entry.enabled = section.getBoolean(key + ".enabled", true);
                entry.lastSeen = section.getLong(key + ".last-seen", System.currentTimeMillis());
                snapshot.put(id, entry);
            } catch (IllegalArgumentException ex) {
                writable = false;
                plugin.getLogger().warning("data.yml 中的羊驼 UUID 无效，已暂停写入: " + key);
                return false;
            }
        }
        synchronized (updates) {
            if (!loaded || !dirty.get()) {
                entries = snapshot;
                dirty.set(false);
            }
            loaded = writable = true;
        }
        plugin.getLogger().info("已载入 " + entries.size() + " 条羊驼记录");
        return true;
    }

    public synchronized void saveNow() {
        if (!isLoaded()) return;
        if (!plugin.getDataFolder().exists() && !plugin.getDataFolder().mkdirs()) {
            plugin.getLogger().warning("无法创建插件数据目录，data.yml 未保存");
            return;
        }
        try {
            // 写入过程中产生的新修改必须留给下次保存。
            dirty.set(false);
            YamlConfiguration yml = new YamlConfiguration();
            yml.set("version", 1);
            for (Map.Entry<UUID, Entry> pair : entries.entrySet()) {
                String base = "llamas." + pair.getKey();
                Entry entry = pair.getValue();
                yml.set(base + ".spits", entry.spits);
                yml.set(base + ".kills", entry.kills);
                yml.set(base + ".enabled", entry.enabled);
                yml.set(base + ".last-seen", entry.lastSeen);
            }
            var temp = file.toPath().resolveSibling("data.yml.tmp");
            yml.save(temp.toFile());
            try {
                java.nio.file.Files.move(temp, file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                java.nio.file.Files.move(temp, file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            if (plugin.isDebug()) {
                plugin.debug("data.yml 已保存（" + entries.size() + " 条）");
            }
        } catch (IOException | RuntimeException ex) {
            dirty.set(true);
            plugin.getLogger().warning("保存 data.yml 失败: " + ex.getMessage());
        }
    }

    /** 定时异步落盘（只有脏了才写）。 */
    public void startAutoSave(int intervalSeconds) {
        stopAutoSave();
        long period = Math.max(1L, intervalSeconds) * 20L;
        saveTask = plugin.scheduler().globalTimer(
                () -> plugin.scheduler().async(this::saveIfDirty), 1L, period);
    }

    public void stopAutoSave() {
        if (saveTask != null) {
            SchedulerUtil.cancel(saveTask);
            saveTask = null;
        }
    }

    public synchronized void saveIfDirty() {
        if (dirty.get()) {
            saveNow();
        }
    }

    /** 清理超过 days 天没再出现的记录，返回清理条数。 */
    public int purge(int days) {
        if (days <= 0 || !isLoaded()) {
            return 0;
        }
        long cutoff = System.currentTimeMillis() - days * 86_400_000L;
        synchronized (updates) {
            var count = new java.util.concurrent.atomic.AtomicInteger();
            entries.entrySet().removeIf(pair -> {
                if (pair.getValue().lastSeen >= cutoff) return false;
                count.incrementAndGet();
                return true;
            });
            if (count.get() > 0) markDirty();
            return count.get();
        }
    }
}
