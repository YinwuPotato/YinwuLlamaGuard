package org.yinwu.llamaguard.defense;

import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 羊驼口水的弹道解算。
 *
 * <p>26.3 服务端的 LlamaSpit 每 tick 先位移、再乘 0.99 空气阻力、最后下坠 0.06 格，
 * 因此它和带重力的抛体一样通常有两个解：平射（飞行时间短）和高抛（飞行时间长）。
 * 速度不足、目标超出包线或没有实数解时返回空列表，调用方必须停火。
 *
 * <p>本类只做数学计算，不接触 Bukkit 实体，可在区域线程里安全调用。
 */
public final class BallisticSolver {

    private static final double MIN_TIME = 0.05;
    private static final double SCAN_STEP = 0.25;
    private static final double ROOT_EPSILON = 1.0E-9;
    private static final int MAX_ROOTS = 4;

    public enum Arc {
        FLAT,
        HIGH
    }

    /** 一个可命中的弹道解。 */
    public static final class Solution {
        private final Vector launchVelocity;
        private final Vector impactPoint;
        private final double flightTicks;
        private final double pitchDegrees;
        private final Arc arc;

        private Solution(Vector launchVelocity, Vector impactPoint, double flightTicks,
                         double pitchDegrees, Arc arc) {
            this.launchVelocity = launchVelocity;
            this.impactPoint = impactPoint;
            this.flightTicks = flightTicks;
            this.pitchDegrees = pitchDegrees;
            this.arc = arc;
        }

        public Vector launchVelocity() {
            return launchVelocity.clone();
        }

        public Vector impactPoint() {
            return impactPoint.clone();
        }

        public double flightTicks() {
            return flightTicks;
        }

        public double pitchDegrees() {
            return pitchDegrees;
        }

        public Arc arc() {
            return arc;
        }
    }

    private BallisticSolver() {
    }

    /**
     * 解算固定初速下能命中目标运动轨迹的所有弹道。
     *
     * @param origin         发射点（羊驼眼睛位置）
     * @param target         目标当前中心点
     * @param targetVelocity 目标速度（格/tick）
     * @param speed          口水初速（格/tick）
     * @param gravity        每 tick 重力（原版 0.06）
     * @param drag           每 tick 空气阻力倍率（原版 0.99）
     * @param maxFlightTicks 最长允许飞行时间（tick）
     * @return 按飞行时间从短到长排序的解；空列表表示打不到
     */
    public static List<Solution> solve(Vector origin, Vector target, Vector targetVelocity,
                                       double speed, double gravity, double drag,
                                       double maxFlightTicks) {
        if (origin == null || target == null || targetVelocity == null) {
            return List.of();
        }
        if (!isFinite(origin) || !isFinite(target) || !isFinite(targetVelocity)) {
            return List.of();
        }
        if (!Double.isFinite(speed) || speed <= 0.0
                || !Double.isFinite(maxFlightTicks) || maxFlightTicks <= MIN_TIME) {
            return List.of();
        }

        double g = Math.max(0.0, gravity);
        double d = clamp(drag, 0.5, 0.999999);

        List<Double> roots = new ArrayList<>(2);
        double prevTime = MIN_TIME;
        double prevValue = miss(origin, target, targetVelocity, prevTime, speed, g, d);
        if (!Double.isFinite(prevValue)) {
            return List.of();
        }

        for (double time = MIN_TIME + SCAN_STEP; time <= maxFlightTicks + 1.0E-9;
             time += SCAN_STEP) {
            double value = miss(origin, target, targetVelocity, time, speed, g, d);
            if (!Double.isFinite(value)) {
                break;
            }
            if (Math.abs(prevValue) <= ROOT_EPSILON) {
                addRoot(roots, prevTime);
            } else if (prevValue * value < 0.0) {
                double root = bisect(origin, target, targetVelocity, prevTime, time,
                        speed, g, d, prevValue);
                if (Double.isFinite(root)) {
                    addRoot(roots, root);
                }
            }
            if (roots.size() >= MAX_ROOTS) {
                break;
            }
            prevTime = time;
            prevValue = value;
        }

        if (roots.isEmpty()) {
            return List.of();
        }
        roots.sort(Comparator.naturalOrder());

        List<Solution> solutions = new ArrayList<>(roots.size());
        for (int i = 0; i < roots.size(); i++) {
            Solution solution = toSolution(origin, target, targetVelocity, roots.get(i),
                    speed, g, d, i == 0 ? Arc.FLAT : Arc.HIGH);
            if (solution != null) {
                solutions.add(solution);
            }
        }
        return solutions;
    }

    /**
     * f(t) = 目标到发射点的“必需速度曲面”距离 - 当前速度在 t tick 内能走到的距离。
     * f(t) 的两个零点分别对应平射和高抛解。
     */
    private static double miss(Vector origin, Vector target, Vector targetVelocity,
                               double time, double speed, double gravity, double drag) {
        double reachFactor = reachFactor(time, drag);
        if (reachFactor <= 1.0E-12) {
            return Double.POSITIVE_INFINITY;
        }

        double dx = target.getX() + targetVelocity.getX() * time - origin.getX();
        double dy = target.getY() + targetVelocity.getY() * time - origin.getY();
        double dz = target.getZ() + targetVelocity.getZ() * time - origin.getZ();
        double horizontal = Math.hypot(dx, dz);
        double gravityDrop = gravityDrop(time, gravity, drag);
        double required = Math.hypot(horizontal, dy + gravityDrop);
        return required - speed * reachFactor;
    }

    private static double bisect(Vector origin, Vector target, Vector targetVelocity,
                                 double low, double high, double speed, double gravity,
                                 double drag, double lowValue) {
        for (int i = 0; i < 60; i++) {
            double mid = (low + high) * 0.5;
            double midValue = miss(origin, target, targetVelocity, mid, speed, gravity, drag);
            if (Math.abs(midValue) <= ROOT_EPSILON || high - low <= 1.0E-7) {
                return mid;
            }
            if (lowValue * midValue <= 0.0) {
                high = mid;
            } else {
                low = mid;
                lowValue = midValue;
            }
        }
        return (low + high) * 0.5;
    }

    private static Solution toSolution(Vector origin, Vector target, Vector targetVelocity,
                                       double time, double speed, double gravity, double drag,
                                       Arc arc) {
        double reachFactor = reachFactor(time, drag);
        if (reachFactor <= 1.0E-12) {
            return null;
        }

        Vector impactPoint = target.clone().add(targetVelocity.clone().multiply(time));
        double dx = impactPoint.getX() - origin.getX();
        double dy = impactPoint.getY() - origin.getY();
        double dz = impactPoint.getZ() - origin.getZ();
        double horizontal = Math.hypot(dx, dz);
        double gravityDrop = gravityDrop(time, gravity, drag);
        double required = Math.hypot(horizontal, dy + gravityDrop);
        if (required <= 1.0E-9) {
            return null;
        }

        double vx = speed * dx / required;
        double vy = speed * (dy + gravityDrop) / required;
        double vz = speed * dz / required;
        Vector velocity = new Vector(vx, vy, vz);
        double pitch = Math.toDegrees(Math.atan2(vy, Math.hypot(vx, vz)));
        return new Solution(velocity, impactPoint, time, pitch, arc);
    }

    /**
     * 离散物理下，t tick 内口水沿初速方向能走的距离系数：
     * 1 + d + d^2 + ... + d^(t-1) = (1 - d^t) / (1 - d)。
     */
    static double reachFactor(double time, double drag) {
        if (Math.abs(1.0 - drag) < 1.0E-9) {
            return time;
        }
        return (1.0 - Math.pow(drag, time)) / (1.0 - drag);
    }

    /**
     * 重力在 t tick 内造成的位移：
     * g / (1 - d) * (t - (1 - d^t) / (1 - d))。
     */
    static double gravityDrop(double time, double gravity, double drag) {
        if (gravity <= 0.0) {
            return 0.0;
        }
        if (Math.abs(1.0 - drag) < 1.0E-9) {
            return 0.5 * gravity * time * (time - 1.0);
        }
        double reachFactor = reachFactor(time, drag);
        return gravity * (time - reachFactor) / (1.0 - drag);
    }

    private static void addRoot(List<Double> roots, double root) {
        if (!Double.isFinite(root) || root < MIN_TIME) {
            return;
        }
        for (double existing : roots) {
            if (Math.abs(existing - root) < 0.05) {
                return;
            }
        }
        roots.add(root);
    }

    private static boolean isFinite(Vector vector) {
        return Double.isFinite(vector.getX())
                && Double.isFinite(vector.getY())
                && Double.isFinite(vector.getZ());
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
