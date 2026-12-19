package dev.tickstage.skill.preview;

import org.junit.jupiter.api.Test;
import dev.tickstage.skill.embedded.fx.format.Transform;

import static org.junit.jupiter.api.Assertions.*;

class DisplayMotionTest {
    private static final double EPS = 1e-9;
    private static final double[] IDENTITY = {0,0,0,1};
    private static final double[] FLIP = {0,1,0,0};

    private Transform transform(double x, double[] q, double scale) {
        return new Transform(new double[]{x,0,0}, q, new double[]{scale,1,1});
    }

    @Test void retargetsAllComponentsFromTheVisiblePoseAndAllowsAnInstantChange() {
        var motion = new DisplayMotion(transform(0, IDENTITY, 1));
        var end = transform(8, FLIP, 3);
        motion.change(1, end, 8);
        var half = motion.at(5);
        assertEquals(4, half.tx(), EPS);
        assertEquals(2, half.scale()[0], EPS);
        double a = Math.sqrt(.5);
        assertArrayEquals(new double[]{0,a,0,a}, half.rotation(), EPS);
        motion.change(5, transform(0, IDENTITY, 0), 4);
        assertArrayEquals(half.rotation(), motion.at(5).rotation(), EPS);
        assertEquals(2, motion.at(7).tx(), EPS);
        assertEquals(1, motion.at(7).scale()[0], EPS);
        assertArrayEquals(new double[]{0,Math.sin(Math.PI/8),0,Math.cos(Math.PI/8)}, motion.at(7).rotation(), EPS);
        motion.change(7, end, 0);
        assertSame(end, motion.at(7));
        assertSame(end, motion.at(40));
    }

    @Test void followsShortestArcAndAppliesItemFlipAfterLocalRotation() {
        assertArrayEquals(IDENTITY, DisplayMotion.slerp(IDENTITY, new double[]{0,0,0,-1}, .5), EPS);
        assertArrayEquals(FLIP, DisplayMotion.worldRotation(IDENTITY, 0), EPS);
        double a = Math.sqrt(.5);
        assertArrayEquals(new double[]{0,a,0,-a}, DisplayMotion.worldRotation(IDENTITY, -90), EPS);
        assertArrayEquals(new double[]{.5,.5,.5,-.5}, DisplayMotion.worldRotation(new double[]{a,0,0,a}, -90), EPS);
    }
}
