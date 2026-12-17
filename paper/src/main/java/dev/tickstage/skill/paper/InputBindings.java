package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.BindingCompiler.Binding;
import dev.tickstage.skill.compiler.BindingCompiler.Input;
import dev.tickstage.skill.compiler.BindingCompiler.Trigger;
import dev.tickstage.skill.compiler.BindingCompiler;
import dev.tickstage.skill.compiler.ClassAccess;
import dev.tickstage.skill.compiler.DefinitionFiles;
import org.bukkit.Material;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

final class InputBindings {
    static final InputBindings EMPTY = new InputBindings(Map.of());
    private final Map<Input, Binding> bindings;

    private final Set<Input> keys;

    InputBindings(Map<Input, Binding> bindings) {
        this.bindings = Map.copyOf(bindings);
        var keys = new HashSet<Input>();
        for (var key : bindings.keySet()) keys.add(new Input(key.trigger(), key.material()));
        this.keys = Set.copyOf(keys);
    }

    /** Snapshot on the server thread before handing files to the asynchronous loader. */
    static Set<String> items() {
        var items = new HashSet<String>();
        for (Material material : Material.values()) {
            if (material != Material.AIR && !material.isLegacy() && material.isItem()) items.add(material.name());
        }
        return Set.copyOf(items);
    }

    static InputBindings load(Path file, Set<String> skillIds, Set<String> items) throws IOException {
        return load(file, skillIds, items, Set.of());
    }

    static InputBindings load(Path file, Set<String> skillIds, Set<String> items, Set<String> combos) throws IOException {
        return new InputBindings(new BindingCompiler().compile(file.toString(), DefinitionFiles.read(file), skillIds, items, combos));
    }

    void validate(ClassAccess access) { access.validateBindings(bindings); }

    boolean hasInput(Trigger trigger, String material) {
        return keys.contains(new Input(trigger, material));
    }

    Binding lookup(Trigger trigger, String material, String classId) {
        if (classId != null) {
            var specific = bindings.get(new Input(trigger, material, classId));
            if (specific != null) return specific;
        }
        return lookup(trigger, material);
    }

    int size() { return bindings.size(); }

    Binding lookup(Trigger trigger, String material) {
        return bindings.get(new Input(trigger, material));
    }
}
