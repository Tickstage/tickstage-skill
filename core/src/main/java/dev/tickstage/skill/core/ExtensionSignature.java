package dev.tickstage.skill.core;

import java.util.Set;

/** A namespaced action with exact sets of numeric arguments and literal string options. */
public record ExtensionSignature(String id, Set<String> args, Set<String> options) {
    public ExtensionSignature {
        Skill.checkId(id);
        if (!id.contains(":")) throw new IllegalArgumentException("Extension id requires a namespace");
        args = Set.copyOf(args);
        options = Set.copyOf(options);
        if (args.size() + options.size() > 16) throw new IllegalArgumentException("At most 16 extension parameters");
        args.forEach(ExtensionSignature::checkName);
        options.forEach(ExtensionSignature::checkName);
        if (!java.util.Collections.disjoint(args, options))
            throw new IllegalArgumentException("Overlapping extension arguments and options");
    }

    private static void checkName(String name) {
        Skill.checkId(name);
        if (name.contains(":")) throw new IllegalArgumentException("Extension parameters cannot have namespaces");
    }
}
