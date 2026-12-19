package dev.tickstage.skill.offline;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.tickstage.skill.embedded.fx.format.PlaybackParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OfflinePackTest {
    @TempDir Path root;
    private final List<OfflinePack> published = new ArrayList<>();
    private final ByteArrayOutputStream errors = new ByteArrayOutputStream();

    private int compile(String... args) {
        errors.reset();
        return OfflinePack.compile(args, new PrintStream(java.io.OutputStream.nullOutputStream()),
                new PrintStream(errors, true, StandardCharsets.UTF_8), published::add);
    }

    private static final Path EXAMPLES = Path.of("../paper/src/main/resources");

    @Test void onlyWholePacksPublish() {
        var source = EXAMPLES.resolve("skills/chain_lightning.yml");
        assertEquals(0, compile(source.toString()));
        assertEquals(0, compile("--help"));
        assertEquals(2, compile("--pack", EXAMPLES.toString(), source.toString()));
        assertTrue(published.isEmpty());
        assertEquals(0, compile("--pack", EXAMPLES.toString()));
        assertEquals(1, published.size());
        var snapshot = published.getFirst();
        assertTrue(snapshot.skills().containsKey("chain_lightning"));
        assertTrue(snapshot.effects().isEmpty());
    }

    @Test void publishesLinkedSkillsResourcesAndActualPlaybackOnlyAfterAllChecksPass() throws IOException {
        var effect = root.resolve("strike.fxp.json");
        try (var sample = getClass().getResourceAsStream("/playback/valid/minimal.fxp.json")) {
            assertNotNull(sample);
            Files.copy(sample, effect);
        }
        assertEquals(1, compile("--pack", EXAMPLES.toString(), "--bindings", EXAMPLES.resolve("resources.yml").toString()));
        assertEquals(1, compile("--pack", EXAMPLES.toString(), "--effects", root.toString(), "--pack-sha1", "1".repeat(40)));
        assertTrue(published.isEmpty());
        assertEquals(0, compile("--pack", EXAMPLES.toString(), "--effects", root.toString(), "--pack-sha1", "0".repeat(40)));
        assertEquals(1, published.size());
        var snapshot = published.getFirst();
        Files.delete(effect);
        assertTrue(snapshot.skills().containsKey("ember_bolt"));
        assertEquals(100, snapshot.resources().get("mana").max());
        assertEquals(2, snapshot.effects().get("fixture").timeline().get(0).size());
        assertThrows(UnsupportedOperationException.class, snapshot.skills()::clear);
        assertThrows(UnsupportedOperationException.class, snapshot.resources()::clear);
        assertThrows(UnsupportedOperationException.class, snapshot.effects()::clear);
    }

    @Test void previewsCheckTotalInputSizeBeforeParsingAnyTimeline() throws IOException {
        var effects = Files.createDirectory(root.resolve("effects"));
        for (int i = 0; i < 5; i++) {
            var file = effects.resolve(i + ".fxp.json");
            try (var channel = Files.newByteChannel(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                channel.position(PlaybackParser.MAX_INPUT_BYTES - 1);
                channel.write(ByteBuffer.wrap(new byte[]{0}));
            }
        }
        assertEquals(1, compile("--pack", EXAMPLES.toString(), "--effects", effects.toString()));
        var message = errors.toString(StandardCharsets.UTF_8);
        assertTrue(message.contains("4.fxp.json") && message.contains("64 MiB"), message);
        assertTrue(published.isEmpty());
    }
}
