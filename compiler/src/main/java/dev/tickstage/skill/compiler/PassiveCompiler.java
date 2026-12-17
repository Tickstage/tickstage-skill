package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.passive.Passive;
import dev.tickstage.skill.core.passive.PassiveTrigger;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static dev.tickstage.skill.compiler.SkillCompiler.identifier;

/** Preserve declaration order when several passives share a trigger. */
public final class PassiveCompiler {
    public List<Passive> compile(String source, String yaml, Map<String, Skill> skills) {
        var root = YamlValue.parse(source, yaml);
        if (root.node() instanceof SequenceNode list && Tag.SEQ.equals(list.getTag())) {
            if (list.getValue().isEmpty()) return List.of();
            if (list.getValue().size() > 64) throw root.error("expected at most 64 passives");
        }
        var ids = new HashSet<String>();
        var result = new ArrayList<Passive>();
        for (var entry : root.sequence(64)) {
            var fields = entry.fields("id", "trigger", "skill");
            var name = fields.require("id");
            String id = identifier(name);
            if (!ids.add(id)) throw name.error("duplicate passive id: " + id);
            var trigger = fields.require("trigger");
            PassiveTrigger event = switch (trigger.string()) {
                case "melee_hit" -> PassiveTrigger.MELEE_HIT;
                case "damaged" -> PassiveTrigger.DAMAGED;
                default -> throw trigger.error("expected melee_hit or damaged");
            };
            var reference = fields.require("skill");
            String skillId = identifier(reference);
            Skill skill = skills.get(skillId);
            if (skill == null) throw reference.error("unknown skill: " + skillId);
            if (skill.aimTarget()) throw reference.error("passive cannot trigger an aim skill: " + skillId);
            if (skill.pointTarget()) throw reference.error("passive cannot trigger a point skill: " + skillId);
            if (skill.allyTarget()) throw reference.error("passive cannot trigger an ally skill: " + skillId);
            if (skill.charge() != null) throw reference.error("passive cannot trigger a charged skill: " + skillId);
            result.add(new Passive(id, event, skillId));
        }
        return List.copyOf(result);
    }
}
