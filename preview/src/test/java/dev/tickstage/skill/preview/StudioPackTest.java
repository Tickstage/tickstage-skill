package dev.tickstage.skill.preview;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import studio.fx.player.format.Playback;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class StudioPackTest {
    private static final String ITEM = "demo:staff", ITEM_PATH = "assets/demo/items/staff.json";
    private static final String MODEL = "assets/demo/models/item/staff.json", TEXTURE = "assets/demo/textures/item/gem.png";
    private static final String GENERATED = """
            {"parent":"minecraft:item/generated","textures":{"layer0":"demo:item/gem"}}
            """;
    @TempDir Path temp;

    private static byte[] json(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    private static byte[] png(int width, int height) throws IOException {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) for (int x = y % 2; x < width; x += 2) image.setRGB(x, y, 0xff336699);
        var bytes = new ByteArrayOutputStream();
        try (var out = new MemoryCacheImageOutputStream(bytes)) {
            assertTrue(ImageIO.write(image, "PNG", out));
        }
        return bytes.toByteArray();
    }

    private static Map<String, byte[]> files(String model) throws IOException {
        var result = new LinkedHashMap<String, byte[]>();
        result.put(ITEM_PATH, json("""
                {"model":{"type":"minecraft:model","model":"demo:item/staff"}}
                """));
        result.put(MODEL, json(model));
        result.put(TEXTURE, png(2, 1));
        return result;
    }

    private Path write(Map<String, byte[]> entries) throws IOException {
        Path zip = temp.resolve("pack.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (var entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return zip;
    }

    private static String hash(Path file, String algorithm) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(Files.readAllBytes(file)));
    }

    private static Playback effect(String sha1, String sha256) {
        return new Playback("visual", "1", "demo", "1.21.11", 75, sha1, sha256, 20, 40, false,
                false, Set.of(ITEM), List.of(), List.of(), List.of(), Map.of(), 0);
    }

    private StudioPack.Assets bake(Map<String, byte[]> entries) throws Exception {
        var zip = write(entries);
        return StudioPack.load(zip, List.of(effect(hash(zip, "SHA-1"), hash(zip, "SHA-256"))));
    }

    @Test void generatedLayerExtrudesOnlyVisiblePixelsAndEmbedsReferencedPngWithoutPrefix() throws Exception {
        var entries = files(GENERATED);
        entries.put("assets/demo/items/unused.json", json("invalid"));
        entries.put("assets/demo/textures/unused.png", json("invalid"));
        var assets = bake(entries);
        assertEquals(Set.of(ITEM), assets.models().keySet());
        assertEquals(Set.of("demo:item/gem"), assets.textures().keySet());
        var mesh = assets.models().get(ITEM).getFirst();
        assertEquals("demo:item/gem", mesh.texture());
        assertArrayEquals(entries.get(TEXTURE), Base64.getDecoder().decode(assets.textures().get(mesh.texture())));
        float[] v = mesh.vertices();
        assertEquals(6 * 6 * 5, v.length); // front + back + 4 sides of the only opaque pixel
        assertArrayEquals(new float[]{-.5f, .5f, .03125f, 0, 0}, Arrays.copyOf(v, 5));
        for (int offset = 60; offset < v.length; offset += 5) {
            assertTrue(v[offset] <= 0);
            assertTrue(v[offset + 3] > 0 && v[offset + 3] < .5f);
        }
    }

    @Test void inheritedGeometryUsesChildAliasPivotRotationAndRotatedOrDefaultUvs() throws Exception {
        var entries = files("""
                {"parent":"demo:base","textures":{"metal":{"sprite":"demo:item/gem"}}}
                """);
        entries.put("assets/demo/models/base.json", json("""
                {"textures":{"body":"#metal","metal":"demo:not_in_pack"},
                 "elements":[{"from":[4,2,0],"to":[12,14,16],
                  "rotation":{"origin":[8,8,8],"axis":"z","angle":90},
                  "faces":{"south":{"texture":"#body","uv":[2,4,8,12],"rotation":90},
                           "north":{"texture":"#body"}}}]}
                """));
        var result = bake(entries);
        assertEquals(1, result.models().get(ITEM).size());
        var v = result.models().get(ITEM).getFirst().vertices();
        assertEquals(60, v.length);
        assertArrayEquals(new float[]{-.375f,-.25f,.5f,.125f,.75f}, Arrays.copyOf(v, 5), 1e-6f);
        assertArrayEquals(new float[]{-.375f,.25f,-.5f,.25f,.125f}, Arrays.copyOfRange(v, 30, 35), 1e-6f);
    }

    @Test void singleAndMultiAxisRotationsRescaleAboutTheSameOrigin() throws Exception {
        var model = """
                {"elements":[{"from":[0,0,0],"to":[16,16,16],
                 "rotation":{"origin":[8,8,8],"rescale":true,"axis":"y","angle":45},
                 "faces":{"south":{"texture":"demo:item/gem"}}}]}
                """;
        var single = bake(files(model)).models().get(ITEM).getFirst().vertices();
        var multi = bake(files(model.replace("\"axis\":\"y\",\"angle\":45", "\"y\":45"))).models().get(ITEM).getFirst().vertices();
        assertArrayEquals(single, multi);
        assertThrows(IOException.class, () -> bake(files(model.replace("[16,16,16]", "[16,33,16]"))));
        assertArrayEquals(new float[]{0,.5f,1,0,0}, Arrays.copyOf(single, 5), 1e-6f);
    }

    @Test void verifiesBothHashesOfEverySelectedEffect() throws Exception {
        var zip = write(files(GENERATED));
        String sha1 = hash(zip, "SHA-1"), sha256 = hash(zip, "SHA-256");
        var valid = effect(sha1, sha256);
        var assets = StudioPack.load(zip, List.of(valid, valid));
        assertEquals(sha1, assets.sha1());
        assertEquals(sha256, assets.sha256());
        assertEquals(1, assets.models().size());
        for (var wrong : List.of(effect("0".repeat(40), sha256), effect(sha1, "0".repeat(64)))) {
            var failure = assertThrows(IOException.class, () -> StudioPack.load(zip, List.of(valid, wrong)));
            assertTrue(failure.getMessage().contains("SHA"));
        }
    }

    @Test void rejectsAmbiguousTraversalAndOversizeEvenForUnusedEntries() throws Exception {
        for (var path : List.of("/tmp/a", "../a", "dir/./b", "dir/../b", "dir//a", "C:/dir", "a\\b")) {
            var zip = write(Map.of(path, new byte[0]));
            assertThrows(IOException.class, () -> StudioPack.load(zip, List.of()), path);
        }
        var duplicate = write(Map.of("pathB", new byte[0], "pathA", new byte[0]));
        var raw = new String(Files.readAllBytes(duplicate), StandardCharsets.ISO_8859_1);
        Files.write(duplicate, raw.replace("pathB", "pathA").getBytes(StandardCharsets.ISO_8859_1));
        assertTrue(assertThrows(IOException.class, () -> StudioPack.load(duplicate, List.of())).getMessage().contains("重复"));
        var large = write(Map.of("large", new byte[(8 << 20) + 1]));
        assertThrows(IOException.class, () -> StudioPack.load(large, List.of()));
        var entries = new LinkedHashMap<String, byte[]>();
        for (int i = 0; i <= 4096; i++) entries.put("empty-" + i, new byte[0]);
        var many = write(entries);
        assertThrows(IOException.class, () -> StudioPack.load(many, List.of()));
    }

    @Test void invalidParentCyclesInvalidPngAndExcessiveGeometryFailBeforePublication() throws Exception {
        var missing = assertThrows(IOException.class, () -> bake(files("{\"parent\":\"minecraft:block/cube_all\"}")));
        assertTrue(missing.getMessage().contains("外部父模型 minecraft:block/cube_all"));
        assertThrows(IOException.class, () -> bake(files("{\"parent\":\"demo:item/staff\"}")));
        assertThrows(IOException.class, () -> bake(files(GENERATED.replace("demo:item/gem", "#layer0"))));
        var entries = files(GENERATED);
        var damaged = entries.get(TEXTURE).clone();
        damaged[damaged.length - 1] ^= 1;
        for (var invalid : List.of(json("not PNG"), damaged, png(2049, 1))) {
            entries.put(TEXTURE, invalid);
            assertThrows(IOException.class, () -> bake(entries));
        }
        entries.put(TEXTURE, png(128, 128));
        assertTrue(assertThrows(IOException.class, () -> bake(entries)).getMessage().contains("顶点"));
    }
}
