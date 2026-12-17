package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.ActionCatalog;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Only the frozen declarations leave the server thread. Readers always see a complete snapshot. */
final class ActionExport {
    private ActionExport() {}

    static Path write(Path root, ActionCatalog snapshot) throws IOException {
        var json = snapshot.json();
        var folder = root.resolve("exports");
        if (Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(folder);
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("exports 必须是实际目录");
        var output = folder.resolve("actions.json");
        if (Files.exists(output, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(output, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("无法替换非普通文件 " + output);
        var temp = Files.createTempFile(folder, "actions-", ".tmp");
        try {
            Files.writeString(temp, json);
            return Files.move(temp, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
