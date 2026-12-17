package dev.tickstage.skill.preview;

import studio.fx.player.format.Transform;

/** ItemDisplay interpolation at integer client ticks. Retarget from the currently displayed pose. */
final class DisplayMotion {
    private Transform start, goal;
    private int began, duration;

    DisplayMotion(Transform spawn) { start = goal = spawn; }

    void change(int tick, Transform target, int duration) {
        this.start = at(tick);
        this.goal = target;
        this.began = tick;
        this.duration = duration;
    }

    Transform at(int tick) {
        if (duration == 0 || tick >= began + duration) return goal;
        if (tick <= began) return start;
        double t = (tick - began) / (double) duration;
        return new Transform(Transform.lerpTranslation(start, goal, t),
                slerp(start.rotation(), goal.rotation(), t), blend(start.scale(), goal.scale(), 1 - t, t));
    }

    // Minecraft uses [x,y,z,w] and q and -q describe the same orientation.
    static double[] slerp(double[] from, double[] to, double t) {
        var a = unit(from);
        var b = unit(to);
        double dot = a[0]*b[0] + a[1]*b[1] + a[2]*b[2] + a[3]*b[3];
        double sign = dot < 0 ? -1 : 1;
        if (Math.abs(dot) > .9995) return unit(blend(a, b, 1 - t, sign*t));
        double theta = Math.acos(Math.abs(dot));
        return unit(blend(a, b, Math.sin((1-t)*theta), sign*Math.sin(t*theta)));
    }

    private static double[] blend(double[] a, double[] b, double wa, double wb) {
        var out = new double[a.length];
        for (int i = 0; i < a.length; i++) out[i] = a[i]*wa + b[i]*wb;
        return out;
    }

    private static double[] unit(double[] q) {
        double length = Math.sqrt(q[0]*q[0] + q[1]*q[1] + q[2]*q[2] + q[3]*q[3]);
        return new double[]{q[0]/length, q[1]/length, q[2]/length, q[3]/length};
    }

    /** Ry(-anchorYaw) · rotation · Ry(180°). The final flip commutes with the diagonal scale. */
    static double[] worldRotation(double[] q, double yaw) {
        double r = Math.toRadians(-yaw) * .5;
        double c = Math.cos(r), s = Math.sin(r);
        return unit(new double[]{-c*q[2] + s*q[0], c*q[3] - s*q[1],
                c*q[0] + s*q[2], -c*q[1] - s*q[3]});
    }
}
