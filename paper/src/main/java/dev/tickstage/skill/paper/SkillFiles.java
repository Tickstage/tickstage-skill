package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class SkillFiles {
    static Map<String, Skill> load(Path directory) throws IOException {
        var compiler = new SkillCompiler();
        var skills = new LinkedHashMap<String, Skill>();
        var sources = new LinkedHashMap<String, String>();
        try (var entries = Files.list(directory)) {
            for (var path : entries.filter(SkillFiles::isYaml).sorted().toList()) {
                String source = path.getFileName().toString();
                if (Files.size(path) > 4L * 65_536) throw new IllegalArgumentException(source + " 文件过大");
                Skill skill = compiler.compile(source, Files.readString(path));
                validate(source, skill.release());
                String previous = sources.putIfAbsent(skill.id(), source);
                if (previous != null) {
                    throw new IllegalArgumentException(source + " 与 " + previous + " 的技能 ID 重复 " + skill.id());
                }
                skills.put(skill.id(), skill);
            }
        }
        if (skills.isEmpty()) throw new IllegalArgumentException(directory + " 中没有技能文件");
        return Collections.unmodifiableMap(skills);
    }

    private static void validate(String source, List<Action> actions) {
        for (var action : actions) {
            switch (action) {
                case Action.Chain chain -> validate(source, chain.effects());
                case Action.Repeat repeat -> validate(source, repeat.effects());
                case Action.Delay ignored -> {}
                case Action.Fx fx -> {
                    if (!fx.id().equals("lightning_arc")) {
                        throw new IllegalArgumentException(source + " 不支持的特效 " + fx.id());
                    }
                }
                case Action.Damage damage -> {
                    if (!damage.type().equals("magic") && !damage.type().equals("physical")) {
                        throw new IllegalArgumentException(source + " 不支持的伤害类型 " + damage.type());
                    }
                    for (String key : damage.amount().attributes()) {
                        if (!PaperCombatWorld.ATTRIBUTES.contains(key)) {
                            throw new IllegalArgumentException(source + " 不支持的属性 " + key);
                        }
                    }
                }
            }
        }
    }

    private static boolean isYaml(Path path) {
        String name = path.getFileName().toString();
        return (name.endsWith(".yml") || name.endsWith(".yaml")) && Files.isRegularFile(path);
    }
}
