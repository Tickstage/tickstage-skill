package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.BindingCompiler.*;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SkillLoadoutTest {
    private Skill skill(String id) {
        return new Skill(id, id, 16, new Skill.Preparation(0, true, null, null), 30,
                List.of(new Action.Fx("bolt")), Map.of(), Skill.Target.ENEMY, 0, 1);
    }

    private final Skill a = skill("a"), b = skill("b"), c = skill("c");

    private SkillCatalog catalog(InputBindings inputs) {
        return new SkillCatalog(Map.of("a", a, "b", b, "c", c), inputs, Map.of(), Map.of(), List.of());
    }

    @Test void followsHeldItemInTriggerOrderAndDeduplicatesBindings() {
        var catalog = catalog(new InputBindings(Map.of(
                new Input(Trigger.LEFT_CLICK, "STICK"), new Binding("a", true),
                new Input(Trigger.RIGHT_CLICK, "STICK"), new Binding("b", true),
                new Input(Trigger.SWAP_HAND, "STICK"), new Binding("a", true),
                new Input(Trigger.RIGHT_CLICK, "BOW"), new Binding("c", true))));
        assertEquals(List.of(b, a), SkillLoadout.select(catalog, "STICK", skill -> true));
        assertEquals(List.of(a), SkillLoadout.select(catalog, "STICK", skill -> skill != b));
        assertTrue(SkillLoadout.select(catalog, "AIR", skill -> true).isEmpty());
    }

    @Test void unboundCatalogIsStableAndOmitsUnauthorizedSkills() {
        assertEquals(List.of(a, c), SkillLoadout.select(catalog(InputBindings.EMPTY), "AIR", skill -> skill != b));
    }

    @Test void weaponAndPhaseReplaceAndRestoreTheSameSlot() {
        var compiler = new dev.tickstage.skill.compiler.SkillCompiler();
        var skills = new ArrayList<Skill>();
        for (String id:List.of("blade","bow","break")) {
            var material = id.equals("bow") ? "BOW" : "IRON_SWORD";
            var phase = id.equals("break") ? ", phase: hot" : "";
            skills.add(compiler.compile("test.yml","id: "+id+"\ntarget: self\ncontext: {slot: 0, boss: smith, material: "
                    +material+phase+"}\nrelease: [{heal: 1}]"));
        }
        java.util.function.BiFunction<String,String,List<Skill>> select = (hand,phase) ->
                SkillLoadout.contextual(skills,s->s.preparation().context().matches(hand,"",phase));
        assertEquals(List.of(skills.getFirst()),select.apply("IRON_SWORD","start"));
        assertEquals(List.of(skills.get(1)),select.apply("BOW","hot"));
        assertEquals(List.of(skills.getLast()),select.apply("IRON_SWORD","hot"));
        assertTrue(select.apply("IRON_SWORD","").isEmpty());
        assertTrue(select.apply("AIR","hot").isEmpty());
    }

    @Test void truncatesAtUnicodeBoundaries() {
        assertEquals("火".repeat(42), SkillLoadout.text("火".repeat(50)));
        assertEquals("🔥".repeat(32), SkillLoadout.text("🔥".repeat(50)));
    }
}
