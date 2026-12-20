package dev.tickstage.skill.cli;

import dev.tickstage.skill.offline.OfflinePack;

import dev.tickstage.skill.offline.PackSetCheck;
import java.io.PrintStream;
import java.nio.file.Path;

public final class Check {
    private Check() {}

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("--version")) {
            System.out.println(Check.class.getPackage().getImplementationVersion());
            return;
        }
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length > 0 && args[0].equals("--packs")) {
            if (args.length != 2 || args[1].isBlank() || args[1].startsWith("-")) {
                err.println("--packs requires one plugin root containing packs/");
                return 2;
            }
            return PackSetCheck.check(Path.of(args[1]), out, err);
        }
        return OfflinePack.compile(args, out, err, null);
    }
}
