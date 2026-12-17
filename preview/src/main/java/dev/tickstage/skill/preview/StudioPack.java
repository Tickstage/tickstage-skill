package dev.tickstage.skill.preview;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import studio.fx.player.format.Playback;
import studio.fx.player.format.PlaybackParser;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.ZipFile;

/** Local, read-only resource pack. Only item graphs referenced by the selected playbacks are decoded. */
final class StudioPack {
    record Assets(String sha1, String sha256, Map<String, List<Mesh>> models, Map<String, String> textures) {}
    record Mesh(String texture, float[] vertices) {}

    private static final int MIB = 1 << 20;
    private final ZipFile zip;
    private final Map<String, String> textures = new LinkedHashMap<>();
    private final Map<String, BufferedImage> images = new HashMap<>();
    private int jsonLeft = 8 * MIB;
    private int pngLeft = 6 * MIB;
    private int pixelsLeft = 8 * MIB;
    private int verticesLeft = 120_000;
    private int generatedPixelsLeft = 8 * MIB;

    static Assets load(Path path, Collection<Playback> effects) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 32 * MIB)
            throw new IOException("资源包必须是本地普通 ZIP 文件，最多 32 MiB");
        var sha1 = digest("SHA-1");
        var sha256 = digest("SHA-256");
        try (var stream = Files.newInputStream(path)) {
            byte[] buffer = new byte[16384];
            int read = 0;
            for (int n; (n = stream.read(buffer)) != -1;) {
                if ((read += n) > 32 * MIB) throw new IOException("资源包超过 32 MiB");
                sha1.update(buffer, 0, n);
                sha256.update(buffer, 0, n);
            }
        }
        String shortHash = HexFormat.of().formatHex(sha1.digest());
        String longHash = HexFormat.of().formatHex(sha256.digest());
        var items = new TreeSet<String>();
        for (var effect : effects) {
            if (!shortHash.equalsIgnoreCase(effect.packSha1()) || !longHash.equalsIgnoreCase(effect.packSha256()))
                throw new IOException(effect.id() + " 的资源包 SHA-1 或 SHA-256 不匹配");
            items.addAll(effect.models());
            if (items.size() > 1024) throw new IOException("预览模型超过 1024 个");
        }
        try (var zip = new ZipFile(path.toFile())) {
            var pack = new StudioPack(zip);
            var models = new LinkedHashMap<String, List<Mesh>>();
            for (String id : items) {
                try {
                    models.put(id, new ItemBaker(pack).bake(id));
                } catch (IOException | RuntimeException invalid) {
                    throw new IOException("无法烘焙模型 " + id + "，" + invalid.getMessage(), invalid);
                }
            }
            return new Assets(shortHash, longHash, Collections.unmodifiableMap(models),
                    Collections.unmodifiableMap(pack.textures));
        }
    }

    private static MessageDigest digest(String name) {
        try {
            return MessageDigest.getInstance(name);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private StudioPack(ZipFile zip) throws IOException {
        this.zip = zip;
        if (zip.size() > 4096) throw new IOException("资源包条目超过 4096 个");
        var names = new HashSet<String>();
        long expanded = 0;
        for (var entries = zip.entries(); entries.hasMoreElements();) {
            var entry = entries.nextElement();
            String name = entry.getName();
            if (entry.isDirectory()) name = name.substring(0, name.length() - 1);
            if (name.length() > 512 || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0
                    || name.chars().anyMatch(Character::isISOControl)) throw new IOException("资源包路径无效");
            for (String part : name.split("/", -1)) {
                if (part.isEmpty() || part.equals(".") || part.equals(".."))
                    throw new IOException("资源包路径不安全 " + name);
            }
            if (!names.add(name)) throw new IOException("资源包重复路径 " + name);
            if (entry.getSize() < 0 || entry.getSize() > 8 * MIB || (expanded += entry.getSize()) > 64 * MIB)
                throw new IOException("资源包条目或展开总量过大 " + name);
        }
    }

    static String location(String id) throws IOException {
        String key = id.contains(":") ? id : "minecraft:" + id;
        if (key.length() > 384 || key.startsWith(".:") || key.startsWith("..:") || !PlaybackParser.isResourceLocation(key))
            throw new IOException("资源 ID 无效");
        return key;
    }

    static String path(String type, String id) throws IOException {
        String key = location(id);
        return "assets/" + key.replace(":", "/" + type + "/") + (type.equals("textures") ? ".png" : ".json");
    }

    boolean contains(String name) { return zip.getEntry(name) != null; }

    private byte[] read(String name, int limit) throws IOException {
        var entry = zip.getEntry(name);
        if (entry == null || entry.isDirectory()) throw new IOException("缺少资源 " + name);
        if (entry.getSize() > limit) throw new IOException("资源大小超限 " + name);
        int size = (int) entry.getSize();
        try (var in = zip.getInputStream(entry)) {
            byte[] data = in.readNBytes(size + 1);
            var crc = new CRC32();
            crc.update(data);
            if (data.length != size || crc.getValue() != entry.getCrc()) throw new IOException("资源校验失败 " + name);
            return data;
        }
    }

    JsonObject json(String name) throws IOException {
        byte[] data = read(name, Math.min(MIB, jsonLeft));
        jsonLeft -= data.length;
        try (var reader = new JsonReader(new InputStreamReader(new ByteArrayInputStream(data), StandardCharsets.UTF_8.newDecoder()))) {
            reader.setStrictness(Strictness.STRICT);
            var root = JsonParser.parseReader(reader);
            if (!root.isJsonObject() || reader.peek() != JsonToken.END_DOCUMENT)
                throw new IOException("需要单个 JSON 对象 " + name);
            return root.getAsJsonObject();
        }
    }

    BufferedImage texture(String id) throws IOException {
        var cached = images.get(id);
        if (cached != null) return cached;
        byte[] data = read(path("textures", id), pngLeft);
        pngLeft -= data.length;
        checkPng(data, id);
        // ImageIO.read(InputStream) may create a disk cache. Keep even the decoder's cache in memory.
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            var reader = ImageIO.getImageReadersByFormatName("PNG").next();
            try {
                reader.setInput(input, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w < 1 || h < 1 || w > 2048 || h > 2048 || (pixelsLeft -= w * h) < 0)
                    throw new IOException("PNG 尺寸或累计像素超限 " + id);
                var image = reader.read(0);
                images.put(id, image);
                textures.put(id, Base64.getEncoder().encodeToString(data));
                return image;
            } finally {
                reader.dispose();
            }
        }
    }

    // The PNG reader may finish at the last scanline without checking chunk CRCs or IEND.
    private static void checkPng(byte[] data, String id) throws IOException {
        var input = ByteBuffer.wrap(data);
        if (data.length < 45 || input.getLong() != 0x89504e470d0a1a0aL) throw new IOException("不是 PNG " + id);
        var crc = new CRC32();
        while (input.remaining() >= 12) {
            int length = input.getInt();
            if (length < 0 || length > input.remaining() - 8) break;
            crc.reset();
            crc.update(data, input.position(), length + 4);
            int type = input.getInt();
            input.position(input.position() + length);
            if (input.getInt() != (int) crc.getValue()) break;
            if (type == 0x49454e44 && length == 0 && !input.hasRemaining()) return;
        }
        throw new IOException("PNG 数据损坏 " + id);
    }

    void scan(int pixels) throws IOException {
        if ((generatedPixelsLeft -= pixels) < 0) throw new IOException("生成物品累计像素过多");
    }

    void quad() throws IOException {
        if ((verticesLeft -= 6) < 0) throw new IOException("资源包顶点超过 120000 个");
    }
}
