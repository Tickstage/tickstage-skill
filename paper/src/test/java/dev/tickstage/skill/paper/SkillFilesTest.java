package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Action;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class SkillFilesTest {
    @TempDir Path directory;

    @Test
    void bundledExampleCompilesAndSurvivesInvalidReplacement() throws IOException {
        Path example = directory.resolve("chain_lightning.yml");
        try (var input = getClass().getResourceAsStream("/skills/chain_lightning.yml")) {
            assertNotNull(input);
            Files.copy(input, example);
        }
        var skills = SkillFiles.load(directory);
        var lightning = skills.get("chain_lightning");
        assertNotNull(lightning);
        var chain = assertInstanceOf(Action.Chain.class, lightning.release().getFirst());
        assertEquals(new Action.Fx("lightning_arc"), chain.effects().getFirst());
        assertEquals("magic", assertInstanceOf(Action.Damage.class, chain.effects().getLast()).type());
        assertThrows(UnsupportedOperationException.class, skills::clear);
        Files.writeString(example, "id: broken");
        assertThrows(IllegalArgumentException.class, () -> SkillFiles.load(directory));
        assertSame(lightning, skills.get("chain_lightning"));
    }

    @Test
    void validatesPaperCapabilitiesInsideNestedEffects() throws IOException {
        for (String effect : new String[]{"fx: sparks", "damage: {amount: 5, type: frost}", "damage: caster.mana"}) {
            Files.writeString(directory.resolve("unsupported.yml"), """
                    id: spell
                    release:
                      - repeat:
                          count: 2
                          interval: 3t
                          effects:
                            - %s
                    """.formatted(effect));
            var error = assertThrows(IllegalArgumentException.class, () -> SkillFiles.load(directory));
            assertTrue(error.getMessage().contains("unsupported.yml"), error::getMessage);
        }
    }

    @Test
    void unusedLocalFragmentsStillRequirePaperCapabilities() throws IOException {
        Path file = directory.resolve("local.yml");
        for (String effect : new String[]{"fx: missing", "resource: {id: missing, add: 1}", "damage: caster.missing"}) {
            Files.writeString(file, """
                    id: ward
                    fragments:
                      spare: [{%s}]
                    release: [{heal: 1}]
                    """.formatted(effect));
            var failure = assertThrows(IllegalArgumentException.class, () -> SkillFiles.load(directory));
            assertTrue(failure.getMessage().contains("local.yml:3:10 $.fragments.spare:"), failure::getMessage);
            assertTrue(failure.getMessage().contains("missing"), failure::getMessage);
        }
    }

    @Test
    void rejectsEmptyDirectoryAndConflictingSources() throws IOException {
        Files.writeString(directory.resolve("example.yml.bak"), "broken");
        assertThrows(IllegalArgumentException.class, () -> SkillFiles.load(directory));
        String yaml = "id: bolt\nrelease:\n  - damage: 3\n";
        Files.writeString(directory.resolve("a.yaml"), yaml);
        assertEquals(1, SkillFiles.load(directory).size());
        Files.writeString(directory.resolve("b.yml"), yaml);
        var failure = assertThrows(IllegalArgumentException.class, () -> SkillFiles.load(directory));
        assertTrue(failure.getMessage().contains("a.yaml"));
        assertTrue(failure.getMessage().contains("b.yml"));
        assertTrue(failure.getMessage().contains("bolt"));
    }
}
