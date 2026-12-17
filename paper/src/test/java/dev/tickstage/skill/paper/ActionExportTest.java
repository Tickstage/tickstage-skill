package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.ActionCatalog;
import dev.tickstage.skill.compiler.DefinitionFiles;
import dev.tickstage.skill.core.ExtensionSignature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ActionExportTest {
    @TempDir Path root;
    private final ActionCatalog actions = new ActionCatalog(List.of(
            new ExtensionSignature("demo:mark", Set.of("power"), Set.of("element"))));

    @Test void replacementIsCompleteAndLeavesNoTemporaryFiles() throws IOException {
        var output = ActionExport.write(root, actions);
        assertEquals(root.resolve("exports/actions.json"), output);
        assertEquals(actions.json(), ActionCatalog.parse(output.toString(), DefinitionFiles.read(output)).json());
        ActionExport.write(root, new ActionCatalog(List.of()));
        assertEquals(0, ActionCatalog.parse(output.toString(), DefinitionFiles.read(output)).size());
        try (var files = Files.list(output.getParent())) {
            assertEquals(List.of(output), files.toList());
        }
    }

    @Test void symbolicLinksCannotRedirectTheExport() throws IOException {
        var other = Files.createDirectory(root.resolve("other"));
        var file = Files.writeString(other.resolve("actions.json"), "unchanged");
        var exports = Files.createSymbolicLink(root.resolve("exports"), other);
        assertThrows(IOException.class, () -> ActionExport.write(root, actions));
        Files.delete(exports);
        Files.createDirectory(exports);
        Files.createSymbolicLink(exports.resolve("actions.json"), file);
        assertThrows(IOException.class, () -> ActionExport.write(root, actions));
        assertEquals("unchanged", Files.readString(file));
    }
}
