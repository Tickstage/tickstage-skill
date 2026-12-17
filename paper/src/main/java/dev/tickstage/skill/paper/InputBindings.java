package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.BindingCompiler;
import dev.tickstage.skill.compiler.BindingCompiler.Binding;
import dev.tickstage.skill.compiler.BindingCompiler.Input;
import dev.tickstage.skill.compiler.BindingCompiler.Trigger;
import org.bukkit.Material;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

final class InputBindings {
    static final InputBindings EMPTY = new InputBindings(Map.of());
    private final Map<Input, Binding> bindings;

    private InputBindings(Map<Input, Binding> bindings) {
        this.bindings = bindings;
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
        if (Files.size(file) > 4L * 65_536) throw new IllegalArgumentException(file + " 文件过大");
        return new InputBindings(new BindingCompiler().compile(file.toString(), Files.readString(file), skillIds, items, combos));
    }

    int size() { return bindings.size(); }

    Binding lookup(Trigger trigger, String material) {
        return bindings.get(new Input(trigger, material));
    }
}
