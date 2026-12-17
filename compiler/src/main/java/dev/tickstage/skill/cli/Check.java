package dev.tickstage.skill.cli;

import dev.tickstage.skill.offline.OfflinePack;

import java.io.PrintStream;

public final class Check {
    private Check() {}

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        return OfflinePack.compile(args, out, err, null);
    }
}
