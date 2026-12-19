package dev.tickstage.skill.offline;

import dev.tickstage.skill.core.zone.ZoneSpec;
import studio.fx.player.format.Issue;
import studio.fx.player.format.Playback;
import studio.fx.player.format.PlaybackParser;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Validate each file once. Only preview callers retain timelines across files. */
final class EffectFiles {
    private static final long MAX_PREVIEW_BYTES = 64L * 1024 * 1024;

    private EffectFiles() {}

    static Set<String> load(Path directory, String sha1) throws IOException {
        return load(directory, sha1, null);
    }

    static Set<String> load(Path directory, String sha1, Map<String, Playback> timelines) throws IOException {
        boolean checkPack = sha1 != null && !sha1.isEmpty();
        if (checkPack && !sha1.matches("[a-fA-F0-9]{40}"))
            throw new IllegalArgumentException(directory + " 资源包 SHA-1 应为 40 位十六进制字符串");

        var sources = new LinkedHashMap<String, Path>();
        try (var entries = Files.list(directory)) {
            var files = entries.filter(p -> p.getFileName().toString().endsWith(".fxp.json")).sorted().toList();
            // Reject oversized previews before allocating the first timeline. CLI validation streams one file at a time.
            if (timelines != null) {
                long remaining = MAX_PREVIEW_BYTES;
                for (Path file : files) {
                    remaining -= inputSize(file);
                    if (remaining < 0) throw invalid(file, new Issue("input_too_large", "", "预览播放文件合计超过 64 MiB"));
                }
            }
            for (Path file : files) {
                var parsed = PlaybackParser.parse(read(file));
                if (!parsed.ok()) throw invalid(file, parsed.errors().getFirst());
                var playback = parsed.playback();
                if (checkPack && !sha1.equalsIgnoreCase(playback.packSha1())) {
                    throw invalid(file, new Issue("version_mismatch", "/resourcePack/sha1",
                            "播放文件对应资源包 " + playback.packSha1() + "，期望 " + sha1));
                }
                var id = playback.id();
                if (id.equals("lightning_arc") || id.equals("tickstage:guard_ring") || dev.tickstage.skill.core.ParticleShape.find(id) != null || id.equals(ZoneSpec.BOUNDARY))
                    throw invalid(file, new Issue("reserved_id", "/effect/id", "内置特效已使用 " + id));
                var previous = sources.putIfAbsent(id, file);
                if (previous != null)
                    throw invalid(file, new Issue("duplicate_id", "/effect/id", "特效 " + id + " 已在 " + previous + " 定义"));
                if (timelines != null) timelines.put(id, playback);
            }
        } catch (UncheckedIOException error) {
            throw error.getCause();
        }
        return Collections.unmodifiableSet(sources.keySet());
    }

    private static long inputSize(Path file) throws IOException {
        if (!Files.isRegularFile(file)) throw new IOException(file + " 不是可读取的普通文件");
        long size = Files.size(file);
        if (size > PlaybackParser.MAX_INPUT_BYTES)
            throw invalid(file, new Issue("input_too_large", "", "播放文件超过 16 MiB"));
        return size;
    }

    private static String read(Path file) throws IOException {
        inputSize(file);
        try {
            return Files.readString(file);
        } catch (IOException error) {
            throw new IOException(file + " 读取失败 " + error.getMessage(), error);
        }
    }

    private static IllegalArgumentException invalid(Path file, Issue issue) {
        return new IllegalArgumentException(file + " " + issue);
    }
}
