package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.ExtensionSignature;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ActionCatalogTest {
    @Test void sortedPortableSnapshotsPreserveEmptySetsAndExactNames() throws IOException {
        var empty = new ExtensionSignature("example:none", Set.of(), Set.of());
        var mark = new ExtensionSignature("demo:mark", Set.of("power", "factor"), Set.of("element"));
        var json = new ActionCatalog(List.of(empty, mark)).json();
        assertEquals("""
                {"version":1,"actions":[{"id":"demo:mark","args":["factor","power"],"options":["element"]},{"id":"example:none","args":[],"options":[]}]}
                """.strip(), json);
        assertEquals(json, ActionCatalog.parse("actions", json).json());
        var parsed = ActionCatalog.parse("actions", json);
        parsed.check("demo", mark);
        parsed.check("demo", empty);
        assertThrows(IllegalArgumentException.class, () -> new ActionCatalog(List.of(mark, mark)));
        assertEquals(0, ActionCatalog.parse("actions", new ActionCatalog(List.of()).json()).size());
    }

    @Test void malformedOrAmbiguousExportsAreRejectedWithSource() throws IOException {
        var one = new ActionCatalog(List.of(new ExtensionSignature("demo:mark", Set.of("power"), Set.of()))).json();
        for (String bad : List.of("", "{}", "[]", "null", one + "{}", one + "/* comment */",
                one.replace(":1,", ":2,"), one.replace(":1,", ":\"1\","),
                one.replace(":1,", ":1,\"version\":1,"), one.replace("actions", "zz"),
                one.replace("demo:mark", "mark"), one.replace("power", "foo:bar"),
                one.replace("[]", "[\"power\"]"), one.replace("power", "power\",\"power"),
                one.replace("args", "options"), one.replace("options", "unknown"),
                one.replace("\"power\"", "123"), one.replace("[]", "null"))) {
            var error = assertThrows(IllegalArgumentException.class, () -> ActionCatalog.parse("snap.json", bad), bad);
            assertTrue(error.getMessage().contains("snap.json"), bad);
        }
    }
}
