package dev.tickstage.skill.embedded.fx;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class PlaybackFixtures {
    private PlaybackFixtures() {}

    public static String minimal() throws IOException {
        return read("valid/minimal.fxp.json");
    }

    public static String read(String name) throws IOException {
        try (var in = PlaybackFixtures.class.getResourceAsStream("/playback/" + name)) {
            if (in == null) throw new IOException("Missing playback fixture " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
