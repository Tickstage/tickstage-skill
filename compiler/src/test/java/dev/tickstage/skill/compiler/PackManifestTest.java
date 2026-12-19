package dev.tickstage.skill.compiler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PackManifestTest {
    private PackManifest parse(String text) { return PackManifest.parse("pack.yml", text); }

    @Test void namesAndDependenciesAreStrict() {
        assertEquals(Set.of("a"), parse("id: a\ndepends: []").namespaces());
        for (var yaml : List.of("id: ../a", "id: A", "id: a\nextra: 1", "id: a\nid: b",
                "id: a\ndepends: [a]", "id: a\nnamespaces: []", "id: a\nnamespaces: [a, a]",
                "id: a\ndepends: [b, b]", "id: a\ndepends: b", "id: a\ndepends: [../b]"))
            assertThrows(IllegalArgumentException.class, () -> parse(yaml), yaml);
    }

    @Test void stableOrderRejectsMissingCyclesAndDuplicateNamespace() {
        var a = parse("id: a\ndepends: [b]");
        var b = parse("id: b");
        assertEquals(List.of("b", "a", "c"), PackManifest.order(Map.of(
                "a", a, "b", b, "c", parse("id: c\ndepends: [a]"))));
        assertThrows(IllegalArgumentException.class, () -> PackManifest.order(Map.of("a", a)));
        assertThrows(IllegalArgumentException.class, () -> PackManifest.order(Map.of("a", a, "b", parse("id: b\ndepends: [a]"))));
        assertThrows(IllegalArgumentException.class, () -> PackManifest.order(Map.of("a", a, "b", parse("id: b\nnamespaces: [a]"))));
    }

    @Test void packCannotClaimForeignObjectOrZone(@TempDir Path root) throws IOException {
        var source = Files.createDirectories(root.resolve("skills")).resolve("a.yml");
        for (String action : List.of("spawn: {group: b:s}", "command: {group: b:s}", "zone: {key: b:k}",
                "endZone: b:k", "endZone: {key: b:k}", "endZone: local")) {
            Files.writeString(source, "id: a:bolt\nrelease: [{" + action + "}]");
            assertThrows(IllegalArgumentException.class, () -> PackManifest.checkDefinitions(root, parse("id: a")), action);
        }
    }

    @Test void localFragmentsCannotReachAnotherPacksObjects(@TempDir Path root) throws IOException {
        var source = Files.createDirectories(root.resolve("skills")).resolve("a.yml");
        for (String body : List.of("[{endZone: b:area}]", "{effects: [{command: {group: b:group, verb: recall}}]}")) {
            Files.writeString(source, "id: a:bolt\nfragments:\n  step: " + body + "\nrelease: [{call: step}]");
            assertThrows(IllegalArgumentException.class, () -> PackManifest.checkDefinitions(root, parse("id: a")));
        }
    }

    @Test void directoryIdMustMatch(@TempDir Path root) throws IOException {
        var dir = Files.createDirectory(root.resolve("a"));
        Files.writeString(dir.resolve("pack.yml"), "id: b");
        assertThrows(IllegalArgumentException.class, () -> PackManifest.discover(root));
        Files.writeString(dir.resolve("pack.yml"), "id: a");
        Files.writeString(dir.resolve("config.yml"), "{}");
        assertThrows(IllegalArgumentException.class, () -> PackManifest.discover(root));
    }
}
