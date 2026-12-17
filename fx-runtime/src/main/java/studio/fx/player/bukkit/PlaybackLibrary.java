package studio.fx.player.bukkit;

import org.bukkit.Registry;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import studio.fx.player.format.Playback;

/** Server registries are read only while capturing the version-specific capabilities. */
public final class PlaybackLibrary {
    private final EffectRegistry.Settings settings;
    private final EffectRegistry.ServerCheck check;

    public static PlaybackLibrary capture(String version, String sha1) {
        var particles = new HashMap<String, Class<?>>();
        Registry.PARTICLE_TYPE.forEach(p -> particles.put(p.getKey().toString(), p.getDataType()));
        var sounds = new HashSet<String>();
        Registry.SOUND_EVENT.forEach(s -> sounds.add(s.getKey().toString()));
        return new PlaybackLibrary(version, sha1, particles, sounds);
    }

    PlaybackLibrary(String version, String sha1, Map<String, Class<?>> particles, Set<String> sounds) {
        if (!sha1.isEmpty() && !sha1.matches("[a-fA-F0-9]{40}"))
            throw new IllegalArgumentException("resource-pack.sha1 应为 40 位十六进制字符串");
        settings = new EffectRegistry.Settings(version, false, sha1, true);
        var supported = Map.copyOf(particles);
        var knownSounds = Set.copyOf(sounds);
        check = new EffectRegistry.ServerCheck() {
            @Override public String particle(String key, Class<?> expected) {
                return expected.equals(supported.get(key)) ? null : "粒子或参数不受支持 " + key;
            }
            @Override public String sound(String key) {
                return !key.startsWith("minecraft:") || knownSounds.contains(key) ? null : "未知声音 " + key;
            }
        };
    }

    /** No Bukkit registry access during reload. Reject the whole replacement on any error. */
    public Map<String, Playback> load(Path directory) {
        var library = EffectRegistry.load(directory, settings, check, p -> BukkitBackend.expectedDataType(p.kind()));
        if (!library.problems().isEmpty()) {
            var first = library.problems().getFirst();
            throw new IllegalArgumentException(first.file() + " " + first.issues().getFirst());
        }
        if (library.effects().containsKey("lightning_arc"))
            throw new IllegalArgumentException("lightning_arc 已由内置闪电使用");
        if (library.effects().containsKey("tickstage:guard_ring"))
            throw new IllegalArgumentException("tickstage:guard_ring 已由内置护盾使用");
        if (library.effects().containsKey("tickstage:boundary"))
            throw new IllegalArgumentException("tickstage:boundary 已由内置法阵边界使用");
        return library.effects();
    }
}
