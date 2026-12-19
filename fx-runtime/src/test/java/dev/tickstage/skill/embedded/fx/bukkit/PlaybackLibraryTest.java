package dev.tickstage.skill.embedded.fx.bukkit;

import org.bukkit.Particle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PlaybackLibraryTest {
    @Test void singleInvalidFileRejectsNewCatalogAndPreservesThePreviousMap(@TempDir Path dir) throws IOException {
        var types = Map.<String, Class<?>>of("minecraft:dust", Particle.DustOptions.class, "minecraft:end_rod", Void.class);
        var sounds = Set.of("minecraft:block.amethyst_block.chime");
        var library = new PlaybackLibrary("1.21.11", "0".repeat(40), types, sounds);
        try (var stream = getClass().getResourceAsStream("/playback/valid/minimal.fxp.json")) {
            assertNotNull(stream);
            Files.copy(stream, dir.resolve("one.fxp.json"));
        }
        var valid = library.load(dir);
        assertEquals(Set.of("fixture"), valid.keySet());
        assertThrows(IllegalArgumentException.class, () -> new PlaybackLibrary("1.21.11", "a".repeat(40), types, sounds).load(dir));
        assertThrows(IllegalArgumentException.class, () -> new PlaybackLibrary("1.21.11", "", types, Set.of()).load(dir));
        var source = dir.resolve("one.fxp.json");
        var json = Files.readString(source);
        Files.writeString(source, json.replace("\"id\": \"fixture\"", "\"id\": \"lightning_arc\""));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> library.load(dir)).getMessage().contains("lightning_arc"));
        Files.writeString(source, json);
        Files.writeString(dir.resolve("bad.fxp.json"), "{not valid");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> library.load(dir)).getMessage().contains("bad.fxp.json"));
        assertEquals(20, valid.get("fixture").durationTicks());
    }
}
