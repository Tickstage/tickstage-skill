package dev.tickstage.skill.cli;

import dev.tickstage.skill.core.zone.ZoneSpec;
import studio.fx.player.format.Issue;
import studio.fx.player.format.PlaybackParser;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Set;

/** Validate the offline playback library without loading Paper or retaining timelines. */
final class EffectFiles {
    private EffectFiles() {}

    static Set<String> load(Path directory, String sha1) throws IOException {
        boolean checkPack = sha1 != null && !sha1.isEmpty();
        if (checkPack && !sha1.matches("[a-fA-F0-9]{40}"))
            throw new IllegalArgumentException(directory + " 资源包 SHA-1 应为 40 位十六进制字符串");

        var sources = new LinkedHashMap<String, Path>();
        try (var entries = Files.list(directory)) {
            for (Path file : entries.filter(p -> p.getFileName().toString().endsWith(".fxp.json")).sorted().toList()) {
                var parsed = PlaybackParser.parse(read(file));
                if (!parsed.ok()) throw invalid(file, parsed.errors().getFirst());
                var playback = parsed.playback();
                if (checkPack && !sha1.equalsIgnoreCase(playback.packSha1())) {
                    throw invalid(file, new Issue("version_mismatch", "/resourcePack/sha1",
                            "播放文件对应资源包 " + playback.packSha1() + "，期望 " + sha1));
                }
                var id = playback.id();
                if (id.equals("lightning_arc") || id.equals("tickstage:guard_ring") || id.equals(ZoneSpec.BOUNDARY))
                    throw invalid(file, new Issue("reserved_id", "/effect/id", "内置特效已使用 " + id));
                var previous = sources.putIfAbsent(id, file);
                if (previous != null)
                    throw invalid(file, new Issue("duplicate_id", "/effect/id", "特效 " + id + " 已在 " + previous + " 定义"));
            }
        } catch (UncheckedIOException error) {
            throw error.getCause();
        }
        return Collections.unmodifiableSet(sources.keySet());
    }

    private static String read(Path file) throws IOException {
        if (!Files.isRegularFile(file)) throw new IOException(file + " 不是可读取的普通文件");
        if (Files.size(file) > PlaybackParser.MAX_INPUT_BYTES)
            throw invalid(file, new Issue("input_too_large", "", "播放文件超过 16 MiB"));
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
