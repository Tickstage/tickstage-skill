package dev.tickstage.skill.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class PackSetCheckTest {
    @TempDir Path root;

    private void write(String path, String contents) throws IOException {
        var dest = root.resolve(path);
        Files.createDirectories(dest.getParent());
        Files.writeString(dest, contents);
    }

    private String check(int code) {
        var errors = new ByteArrayOutputStream();
        int result = Check.run(new String[]{"--packs", root.toString()},
                new PrintStream(new ByteArrayOutputStream()), new PrintStream(errors));
        assertEquals(code, result, errors::toString);
        return errors.toString();
    }

    @Test void dependenciesDoNotTransitivelyExportResources() throws IOException {
        write("resources.yml", "mana: {max: 10}");
        write("packs/base/pack.yml", "id: base");
        write("packs/base/resources.yml", "'base:energy': {max: 10}");
        write("packs/helper/pack.yml", "id: helper\ndepends: [base]");
        write("packs/test/pack.yml", "id: test\ndepends: [helper]");
        write("packs/test/skills/bolt.yml", """
                id: test:bolt
                cost: {mana: 1, 'base:energy': 1}
                release: [{damage: 3}]
                """);
        assertTrue(check(1).contains("base:energy"));
        write("packs/test/pack.yml", "id: test\ndepends: [helper, base]");
        check(0);
        write("config.yml", "api-only-skills: ['test:bolt']");
        check(0);
        write("packs/test/bindings.yml", "[{trigger: right_click, material: STICK, skill: 'test:bolt'}]");
        assertTrue(check(1).contains("api-only-skills"));
    }

    @Test void rejectsLooseNamespaceAndOverlappingBinding() throws IOException {
        write("packs/test/pack.yml", "id: test");
        write("packs/test/skills/one.yml", "id: test:one\nrelease: [{damage: 2}]");
        write("skills/two.yml", "id: test:two\nrelease: [{damage: 2}]");
        assertTrue(check(1).contains("namespace"));
        write("skills/two.yml", "id: two\nrelease: [{damage: 2}]");
        write("bindings.yml", "[{trigger: right_click, material: STICK, skill: two}]");
        check(0);
        write("packs/test/bindings.yml", "[{trigger: right_click, material: STICK, skill: 'test:one'}]");
        assertTrue(check(1).contains("Duplicate"));
    }
}
