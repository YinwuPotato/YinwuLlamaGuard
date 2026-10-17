package org.yinwu.llamaguard.defense;

import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BallisticSolverTest {

    private static final double GRAVITY = 0.06;
    private static final double DRAG = 0.99;

    @Test
    void findsTwoArcsForReachableMovingTarget() {
        Vector origin = new Vector(0.0, 1.5, 0.0);
        Vector target = new Vector(10.0, 6.0, 0.0);
        Vector velocity = new Vector(0.5, 0.1, 0.0);

        List<BallisticSolver.Solution> solutions =
                BallisticSolver.solve(origin, target, velocity, 2.5, GRAVITY, DRAG, 100.0);

        assertTrue(solutions.size() >= 2, "可命中的目标应同时存在平射和高抛解");
        BallisticSolver.Solution flat = solutions.get(0);
        BallisticSolver.Solution high = solutions.get(solutions.size() - 1);
        assertEquals(BallisticSolver.Arc.FLAT, flat.arc());
        assertEquals(BallisticSolver.Arc.HIGH, high.arc());
        assertTrue(flat.flightTicks() < high.flightTicks());
        assertTrue(flat.pitchDegrees() > 0.0);
        assertEquals(2.5, flat.launchVelocity().length(), 1.0E-9);
        assertEquals(2.5, high.launchVelocity().length(), 1.0E-9);

        assertTrue(minSweptDistance(origin, flat.launchVelocity(), target, velocity, 100) < 0.35,
                "平射解在逐 tick 模拟中应能扫过目标");
    }

    @Test
    void tooSlowProjectileHasNoSolution() {
        Vector origin = new Vector(0.0, 1.5, 0.0);
        Vector target = new Vector(20.0, 15.0, 0.0);
        Vector velocity = new Vector(0.5, 0.1, 0.0);

        assertTrue(BallisticSolver.solve(origin, target, velocity, 1.5, GRAVITY, DRAG, 100.0).isEmpty(),
                "1.5 格/tick 的初速打不到 20/15 的目标");
        assertFalse(BallisticSolver.solve(origin, target, velocity, 2.5, GRAVITY, DRAG, 100.0).isEmpty(),
                "提高初速后应重新出现解");
    }

    @Test
    void slowerProjectileMakesTheTwoArcsConvergeThenDisappear() {
        Vector origin = new Vector(0.0, 1.5, 0.0);
        Vector target = new Vector(15.0, 12.0, 0.0);
        Vector velocity = new Vector(0.6, -0.1, 0.0);

        assertTrue(BallisticSolver.solve(origin, target, velocity, 1.7, GRAVITY, DRAG, 100.0).isEmpty(),
                "速度低于包线时应无解");

        List<BallisticSolver.Solution> slow =
                BallisticSolver.solve(origin, target, velocity, 1.8, GRAVITY, DRAG, 100.0);
        List<BallisticSolver.Solution> fast =
                BallisticSolver.solve(origin, target, velocity, 2.5, GRAVITY, DRAG, 100.0);
        assertEquals(2, slow.size());
        assertEquals(2, fast.size());

        double slowSpread = slow.get(1).flightTicks() - slow.get(0).flightTicks();
        double fastSpread = fast.get(1).flightTicks() - fast.get(0).flightTicks();
        assertTrue(slowSpread > 0.0);
        assertTrue(fastSpread > slowSpread, "速度越快，平射/高抛两解应分得越开");
    }

    @Test
    void noSolutionBeyondFlightTimeLimit() {
        Vector origin = new Vector(0.0, 1.5, 0.0);
        Vector target = new Vector(10.0, 6.0, 0.0);

        assertTrue(BallisticSolver.solve(
                origin, target, new Vector(0.5, 0.1, 0.0), 2.5, GRAVITY, DRAG, 2.0).isEmpty());
    }

    @Test
    void stationaryOverheadTargetIsReachable() {
        Vector origin = new Vector(0.0, 1.5, 0.0);
        Vector target = new Vector(0.0, 12.0, 0.0);
        Vector velocity = new Vector();

        List<BallisticSolver.Solution> solutions =
                BallisticSolver.solve(origin, target, velocity, 2.5, GRAVITY, DRAG, 100.0);

        assertFalse(solutions.isEmpty());
        BallisticSolver.Solution flat = solutions.get(0);
        assertTrue(Math.abs(flat.launchVelocity().getX()) < 1.0E-9);
        assertTrue(Math.abs(flat.launchVelocity().getZ()) < 1.0E-9);
        assertTrue(minSweptDistance(origin, flat.launchVelocity(), target, velocity, 100) < 0.35);
    }

    @Test
    void crossingTargetSolutionHitsInDiscreteSimulation() {
        Vector origin = new Vector(0.0, 1.5, 0.0);
        Vector target = new Vector(15.0, 12.0, 0.0);
        Vector velocity = new Vector(0.6, -0.1, 0.0);

        List<BallisticSolver.Solution> solutions =
                BallisticSolver.solve(origin, target, velocity, 2.5, GRAVITY, DRAG, 100.0);

        assertFalse(solutions.isEmpty());
        for (BallisticSolver.Solution solution : solutions) {
            assertTrue(minSweptDistance(origin, solution.launchVelocity(), target, velocity, 100) < 0.5,
                    "每个解都应从目标预测位置附近扫过");
        }
    }

    @Test
    void zeroOrNegativeSpeedHasNoSolution() {
        Vector origin = new Vector(0.0, 1.5, 0.0);
        Vector target = new Vector(5.0, 5.0, 0.0);
        Vector velocity = new Vector();

        assertTrue(BallisticSolver.solve(origin, target, velocity, 0.0, GRAVITY, DRAG, 100.0).isEmpty());
        assertTrue(BallisticSolver.solve(origin, target, velocity, -1.0, GRAVITY, DRAG, 100.0).isEmpty());
    }

    @Test
    void dragAndGravityMatchDiscreteTickPhysics() {
        int ticks = 20;
        double expectedReach = 0.0;
        double expectedDrop = 0.0;
        for (int i = 0; i < ticks; i++) {
            expectedReach += Math.pow(DRAG, i);
            expectedDrop += GRAVITY * (1.0 - Math.pow(DRAG, i)) / (1.0 - DRAG);
        }

        assertEquals(expectedReach, BallisticSolver.reachFactor(ticks, DRAG), 1.0E-9);
        assertEquals(expectedDrop, BallisticSolver.gravityDrop(ticks, GRAVITY, DRAG), 1.0E-9);
    }

    private static double minSweptDistance(Vector origin, Vector initialVelocity,
                                           Vector target, Vector targetVelocity, int maxTicks) {
        Vector position = origin.clone();
        Vector velocity = initialVelocity.clone();
        double best = Double.MAX_VALUE;
        for (int tick = 1; tick <= maxTicks; tick++) {
            Vector previous = position.clone();
            position.add(velocity);
            velocity.multiply(DRAG);
            velocity.setY(velocity.getY() - GRAVITY);

            Vector predictedTarget = target.clone().add(targetVelocity.clone().multiply(tick));
            best = Math.min(best, pointSegmentDistance(previous, position, predictedTarget));
        }
        return best;
    }

    private static double pointSegmentDistance(Vector start, Vector end, Vector point) {
        Vector segment = end.clone().subtract(start);
        double lengthSquared = segment.lengthSquared();
        if (lengthSquared < 1.0E-12) {
            return point.distance(start);
        }
        Vector offset = point.clone().subtract(start);
        double t = offset.dot(segment) / lengthSquared;
        t = Math.max(0.0, Math.min(1.0, t));
        Vector closest = start.clone().add(segment.multiply(t));
        return point.distance(closest);
    }
}
