package dev.tickstage.skill.compiler;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

/** Read an explicit definition directory in stable order and report both sides of an ID collision. */
public final class DefinitionFiles {
    static final int MAX_BYTES = 4 * 65_536;
    private DefinitionFiles() {}

    public static String read(Path path) throws IOException {
        if (!Files.isRegularFile(path)) throw new IOException(path + " 不是可读取的普通文件");
        if (Files.size(path) > MAX_BYTES) throw new IOException(path + " 文件过大");
        try {
            return Files.readString(path);
        } catch (IOException error) {
            throw new IOException(path + " 读取失败 " + error.getMessage(), error);
        }
    }

    public static <T> Map<String, T> load(Path directory, String kind, BiFunction<String, String, T> compile,
                                           Function<T, String> id) throws IOException {
        var definitions = new LinkedHashMap<String, T>();
        var sources = new HashMap<String, Path>();
        for (Path path : yamlFiles(directory)) {
            T definition = compile.apply(path.toString(), read(path));
            String key = id.apply(definition);
            var previous = sources.putIfAbsent(key, path);
            if (previous != null)
                throw new IllegalArgumentException(path + " 与 " + previous + " 重复的" + kind + " ID " + key);
            definitions.put(key, definition);
        }
        return Collections.unmodifiableMap(definitions);
    }

    public static List<Path> yamlFiles(Path directory) throws IOException {
        try (var entries = Files.list(directory)) {
            return entries.filter(DefinitionFiles::isYaml).sorted().toList();
        } catch (UncheckedIOException error) {
            throw error.getCause();
        }
    }

    private static boolean isYaml(Path path) {
        String name = path.getFileName().toString();
        return (name.endsWith(".yml") || name.endsWith(".yaml")) && Files.isRegularFile(path);
    }
}
