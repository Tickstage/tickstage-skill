package dev.tickstage.skill.preview;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static dev.tickstage.skill.preview.StudioPack.location;
import static dev.tickstage.skill.preview.StudioPack.path;

/** One item graph. Texture overrides apply to inherited faces, including aliases defined by a parent. */
final class ItemBaker {
    private final StudioPack pack;
    private final Map<String, String> aliases = new HashMap<>();
    private final Map<String, Batch> batches = new LinkedHashMap<>();

    ItemBaker(StudioPack pack) { this.pack = pack; }

    List<StudioPack.Mesh> bake(String item) throws IOException {
        var definition = pack.json(path("items", item)).getAsJsonObject("model");
        if (definition == null || !location(text(definition, "type")).equals("minecraft:model"))
            throw new IOException("只支持 model 类型的物品");
        String model = location(text(definition, "model"));
        var visited = new HashSet<String>();
        JsonElement elements = null;
        boolean generated = false;
        while (true) {
            if (!visited.add(model) || visited.size() > 32) throw new IOException("父模型循环或层级过深 " + model);
            String file = path("models", model);
            if (!pack.contains(file)) {
                if (model.equals("minecraft:item/generated") || model.equals("minecraft:item/handheld")
                        || model.equals("minecraft:builtin/generated")) {
                    generated = true;
                    break;
                }
                throw new IOException("资源包未包含" + (visited.size() == 1 ? "模型 " : "外部父模型 ") + model);
            }
            var json = pack.json(file);
            if (json.has("textures")) {
                for (var entry : json.getAsJsonObject("textures").entrySet()) {
                    var val = entry.getValue();
                    String ref = val.isJsonObject() ? text(val.getAsJsonObject(), "sprite") : string(val);
                    aliases.putIfAbsent(entry.getKey(), ref);
                }
            }
            if (elements == null) elements = json.get("elements");
            if (!json.has("parent")) break;
            model = location(text(json, "parent"));
        }
        if (elements != null) {
            for (var element : elements.getAsJsonArray()) element(element.getAsJsonObject());
        } else if (generated) {
            for (int layer = 0; aliases.containsKey("layer" + layer); layer++) {
                String id = resolve("#layer" + layer);
                extrude(batch(id), pack.texture(id));
            }
        }
        if (batches.isEmpty()) throw new IOException("模型缺少可绘制的面或 layer0");
        return batches.entrySet().stream().map(e -> new StudioPack.Mesh(e.getKey(), e.getValue().vertices())).toList();
    }

    private static String text(JsonObject object, String key) throws IOException {
        if (!object.has(key)) throw new IOException("缺少字段 " + key);
        return string(object.get(key));
    }

    private static String string(JsonElement value) throws IOException {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() || value.getAsString().isEmpty())
            throw new IOException("需要非空字符串");
        return value.getAsString();
    }

    private String resolve(String ref) throws IOException {
        for (int depth = 0; ref.startsWith("#"); depth++) {
            if (depth >= 32) throw new IOException("纹理别名循环或层级过深");
            String name = ref.substring(1);
            ref = aliases.get(name);
            if (ref == null) throw new IOException("未定义的纹理别名 #" + name);
        }
        return location(ref);
    }

    private Batch batch(String texture) throws IOException {
        var batch = batches.get(texture);
        if (batch == null) {
            pack.texture(texture);
            batch = new Batch();
            batches.put(texture, batch);
        }
        return batch;
    }

    private static float number(JsonElement value) throws IOException {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new IOException("模型字段需要数字");
        float n = value.getAsFloat();
        if (!Float.isFinite(n) || Math.abs(n) > 4096) throw new IOException("模型数值超限");
        return n;
    }

    private static float[] vector(JsonObject json, String key, int length) throws IOException {
        var values = json.getAsJsonArray(key);
        if (values == null || values.size() != length) throw new IOException(key + " 需要 " + length + " 个数字");
        float[] result = new float[length];
        for (int i = 0; i < length; i++) result[i] = number(values.get(i));
        return result;
    }

    // Corner bits select the upper X, Y, Z component respectively. Ordered for outward-facing triangles.
    private enum Face {
        DOWN(4, 0, 1, 5), UP(2, 6, 7, 3), NORTH(3, 1, 0, 2),
        SOUTH(6, 4, 5, 7), WEST(2, 0, 4, 6), EAST(7, 5, 1, 3);
        final int[] corners;
        Face(int... corners) { this.corners = corners; }

        float[] uv(float[] a, float[] b) {
            return switch (this) {
                case DOWN -> new float[]{a[0], 16-b[2], b[0], 16-a[2]};
                case UP -> new float[]{a[0], a[2], b[0], b[2]};
                case NORTH -> new float[]{16-b[0], 16-b[1], 16-a[0], 16-a[1]};
                case SOUTH -> new float[]{a[0], 16-b[1], b[0], 16-a[1]};
                case WEST -> new float[]{a[2], 16-b[1], b[2], 16-a[1]};
                case EAST -> new float[]{16-b[2], 16-b[1], 16-a[2], 16-a[1]};
            };
        }
    }

    private void element(JsonObject element) throws IOException {
        var from = vector(element, "from", 3);
        var to = vector(element, "to", 3);
        for (int axis = 0; axis < 3; axis++) {
            if (from[axis] < -16 || from[axis] > 32 || to[axis] < -16 || to[axis] > 32)
                throw new IOException("模型元素 from/to 必须在 -16..32 内");
        }
        var points = corners(from, to);
        if (element.has("rotation")) rotate(points, element.getAsJsonObject("rotation"));
        var faces = element.getAsJsonObject("faces");
        if (faces == null || faces.isEmpty()) throw new IOException("模型元素缺少 faces");
        for (var entry : faces.entrySet()) {
            var face = Face.valueOf(entry.getKey().toUpperCase(java.util.Locale.ROOT));
            var data = entry.getValue().getAsJsonObject();
            String ref = resolve(text(data, "texture"));
            var uv = data.has("uv") ? vector(data, "uv", 4) : face.uv(from, to);
            float degrees = data.has("rotation") ? number(data.get("rotation")) : 0;
            if (degrees < 0 || degrees >= 360 || degrees % 90 != 0) throw new IOException("无效的面旋转");
            batch(ref).quad(face, points, uv, (int) degrees / 90);
        }
    }

    private static float[][] corners(float[] from, float[] to) {
        var points = new float[8][3];
        for (int i = 0; i < 8; i++) for (int j = 0; j < 3; j++)
            points[i][j] = (i & (1 << j)) == 0 ? from[j] : to[j];
        return points;
    }

    private static void rotate(float[][] points, JsonObject rotation) throws IOException {
        var pivot = vector(rotation, "origin", 3);
        float[] angles = new float[3];
        var axes = List.of("x", "y", "z");
        if (rotation.has("axis") || rotation.has("angle")) {
            int axis = axes.indexOf(text(rotation, "axis"));
            if (axis < 0) throw new IOException("未知旋转轴");
            angles[axis] = number(rotation.get("angle"));
        } else {
            for (int i = 0; i < 3; i++) if (rotation.has(axes.get(i))) angles[i] = number(rotation.get(axes.get(i)));
        }
        if (rotation.has("rescale") && !rotation.getAsJsonPrimitive("rescale").isBoolean())
            throw new IOException("模型旋转 rescale 需要布尔值");
        boolean rescale = rotation.has("rescale") && rotation.get("rescale").getAsBoolean();
        // Rotate each basis vector about X, Y and Z, in that order. Rescale each column independently.
        float[][] basis = {{1,0,0}, {0,1,0}, {0,0,1}};
        for (int i = 0; i < 3; i++) {
            double angle = Math.toRadians(angles[i]);
            double sin = Math.sin(angle), cos = Math.cos(angle);
            int a = (i + 1) % 3, b = (i + 2) % 3;
            for (float[] col : basis) {
                float x = col[a], y = col[b];
                col[a] = (float) (x * cos - y * sin);
                col[b] = (float) (x * sin + y * cos);
            }
        }
        if (rescale) for (float[] col : basis) {
            float max = Math.max(Math.abs(col[0]), Math.max(Math.abs(col[1]), Math.abs(col[2])));
            for (int j = 0; j < 3; j++) col[j] /= max;
        }
        for (var p : points) {
            float x = p[0] - pivot[0], y = p[1] - pivot[1], z = p[2] - pivot[2];
            for (int j = 0; j < 3; j++) p[j] = pivot[j] + x * basis[0][j] + y * basis[1][j] + z * basis[2][j];
        }
    }

    private static boolean opaque(BufferedImage image, int x, int y) {
        return x >= 0 && y >= 0 && x < image.getWidth() && y < image.getHeight() && image.getRGB(x, y) >>> 24 != 0;
    }

    private void extrude(Batch batch, BufferedImage image) throws IOException {
        int w = image.getWidth(), h = image.getHeight();
        pack.scan(w * h);
        var panel = corners(new float[]{0, 0, 7.5f}, new float[]{16, 16, 8.5f});
        batch.quad(Face.SOUTH, panel, new float[]{0,0,16,16}, 0);
        batch.quad(Face.NORTH, panel, new float[]{16,0,0,16}, 0);
        float dx = 16f / w, dy = 16f / h;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            if (!opaque(image, x, y)) continue;
            boolean up = !opaque(image, x, y-1), down = !opaque(image, x, y+1);
            boolean left = !opaque(image, x-1, y), right = !opaque(image, x+1, y);
            if (!up && !down && !left && !right) continue;
            float[] uv = {(x+.25f)*dx, (y+.25f)*dy, (x+.75f)*dx, (y+.75f)*dy};
            var p = corners(new float[]{x*dx, 16-(y+1)*dy, 7.5f}, new float[]{(x+1)*dx, 16-y*dy, 8.5f});
            if (up) batch.quad(Face.UP, p, uv, 0);
            if (down) batch.quad(Face.DOWN, p, uv, 0);
            if (left) batch.quad(Face.WEST, p, uv, 0);
            if (right) batch.quad(Face.EAST, p, uv, 0);
        }
    }

    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};

    private final class Batch {
        private float[] data = new float[120];
        private int size;

        void quad(Face face, float[][] points, float[] uv, int shift) throws IOException {
            pack.quad();
            if (size + 30 > data.length) data = Arrays.copyOf(data, data.length * 2);
            for (int i : TRIANGLES) {
                for (float n : points[face.corners[i]]) data[size++] = n / 16 - .5f;
                int corner = (i + shift) % 4;
                data[size++] = uv[corner < 2 ? 0 : 2] / 16;
                data[size++] = uv[corner == 0 || corner == 3 ? 1 : 3] / 16;
            }
        }

        float[] vertices() { return Arrays.copyOf(data, size); }
    }
}
