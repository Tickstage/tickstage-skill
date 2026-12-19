package dev.tickstage.skill.offline;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.tickstage.skill.embedded.fx.format.PlaybackParser;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class EffectFilesTest {
    @TempDir Path directory;

    private String fixture(String name) throws IOException {
        try (var input = getClass().getResourceAsStream("/playback/" + name + ".fxp.json")) {
            assertNotNull(input, name);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private Path write(String file, String text) throws IOException {
        return Files.writeString(directory.resolve(file + ".fxp.json"), text);
    }

    private void rejects(Path path, String sha1, String issue) {
        var error = assertThrows(IllegalArgumentException.class, () -> EffectFiles.load(directory, sha1));
        assertTrue(error.getMessage().contains(path + " " + issue), error.getMessage());
    }

    @Test void returnsOnlyImportedIdsInFileOrderAndIgnoresUnrelatedFiles() throws IOException {
        assertEquals(Set.of(), EffectFiles.load(directory, null));
        var minimal = fixture("valid/minimal");
        Files.writeString(directory.resolve("ignored.json"), "broken");
        Files.createDirectory(directory.resolve("nested"));
        Files.writeString(directory.resolve("nested/bad.fxp.json"), "broken");
        write("z", minimal.replace("\"fixture\"", "\"alpha\""));
        write("a", minimal.replace("\"fixture\"", "\"zeta\""));
        var ids = EffectFiles.load(directory, "");
        assertEquals(List.of("zeta", "alpha"), List.copyOf(ids));
        assertThrows(UnsupportedOperationException.class, ids::clear);
    }

    @Test void reportsBothSourcesForDuplicateIdsEvenAcrossVersions() throws IOException {
        var minimal = fixture("valid/minimal");
        var later = write("z", minimal.replace("1.0.0", "2.0.0"));
        var earlier = write("a", minimal);
        var error = assertThrows(IllegalArgumentException.class, () -> EffectFiles.load(directory, null));
        assertTrue(error.getMessage().contains(later + " duplicate_id /effect/id"));
        assertTrue(error.getMessage().contains(earlier.toString()));
    }

    @Test void verifiesPackHashesCaseInsensitivelyAndValidatesTheFileEvenWithoutPinning() throws IOException {
        for (var bad : List.of(" ", "f".repeat(39), "g".repeat(40), "0".repeat(41))) {
            var error = assertThrows(IllegalArgumentException.class, () -> EffectFiles.load(directory, bad));
            assertTrue(error.getMessage().contains("SHA-1"));
        }
        var minimal = fixture("valid/minimal");
        var json = minimal.replace("\"" + "0".repeat(40) + "\"", "\"" + "a".repeat(40) + "\"");
        var path = write("one", json);
        assertEquals(Set.of("fixture"), EffectFiles.load(directory, "A".repeat(40)));
        assertEquals(Set.of("fixture"), EffectFiles.load(directory, null));
        rejects(path, "b".repeat(40), "version_mismatch /resourcePack/sha1");
        write("one", json.replace("a".repeat(40), "bad"));
        rejects(path, "", "invalid_value /resourcePack/sha1");
    }

    @Test void rejectsBuiltinsAndPreservesUpstreamCodesAndPointers() throws IOException {
        var minimal = fixture("valid/minimal");
        var file = write("test", fixture("invalid/op_order"));
        rejects(file, null, "op_order /timeline/2/ops/2/op");
        write("test", minimal.replace("\"fixture\"", "\"lightning_arc\""));
        rejects(file, null, "reserved_id /effect/id");
        write("test", minimal.replace("\"fixture\"", "\"tickstage:guard_ring\""));
        rejects(file, null, "invalid_value /effect/id");
        write("test", minimal.replace("1.21.11", "1.21.10"));
        rejects(file, null, "version_mismatch /target/minecraft");
        write("test", minimal.replace("\"resourcePackFormat\": 75", "\"resourcePackFormat\": 74"));
        rejects(file, null, "version_mismatch /target/resourcePackFormat");
        write("test", minimal.replace("\"formatVersion\": 1", "\"formatVersion\": 2"));
        rejects(file, null, "unsupported_version /formatVersion");
    }

    @Test void neverCreatesMissingDirectoriesAndRejectsOversizedOrUnreadableInput() throws IOException {
        var missing = directory.resolve("missing");
        assertThrows(IOException.class, () -> EffectFiles.load(missing, null));
        assertFalse(Files.exists(missing));
        var path = write("bad", "");
        try (var channel = Files.newByteChannel(path, StandardOpenOption.WRITE)) {
            channel.position(PlaybackParser.MAX_INPUT_BYTES);
            channel.write(ByteBuffer.wrap(new byte[]{0}));
        }
        rejects(path, null, "input_too_large /");
        Files.write(path, new byte[]{(byte) 0xff});
        var error = assertThrows(IOException.class, () -> EffectFiles.load(directory, null));
        assertTrue(error.getMessage().contains(path.toString()));
    }
}
