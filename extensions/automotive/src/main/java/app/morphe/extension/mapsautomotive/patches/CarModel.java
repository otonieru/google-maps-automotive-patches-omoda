package app.morphe.extension.mapsautomotive.patches;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.regex.Pattern;

/**
 * Fork: a car model from a glTF file (.glb) as triangles for the vehicle icon. The Omoda's firmware has one of the car for
 * its 360° camera ({@link OmodaIcon}). It is made for close views, so this keeps only the triangles that show from outside
 * and above, at a size well over the icon's. Plain Java, so it can be checked off the device.
 * <p>
 * glTF has +Y up, +Z to the front and the texture's origin at the top. The result has the axes of Google's icons: +X to the
 * front, +Y to the left, +Z up, and the texture's origin at the bottom.
 */
final class CarModel {
    /** Parts that no one sees from outside, and the camera view's glowing lamp shapes. */
    private static final Pattern LEFT_OUT = Pattern.compile("(?i).*(seat|interior|steering|brake|lamp|light).*");
    /** The pictures in which a triangle must show: this many pixels wide, from around the car and from above. */
    private static final int VIEW = 320, AROUND = 16;
    private static final double[] ABOVE_DEGREES = {12, 32, 55, 78};
    private static final int FLOAT = 5126, UNSIGNED_BYTE = 5121, UNSIGNED_SHORT = 5123, UNSIGNED_INT = 5125, TRIANGLES = 4;
    private static final int MAX_TRIANGLES = 200_000, MAX_DEPTH = 32;

    /** Per corner, three corners a triangle: place and normal (x, y, z) and place in the texture (u, v). */
    float[] places = new float[0], normals = new float[0], textures = new float[0];
    /** The color texture's picture file, as it is in the glb. */
    byte[] picture;
    /** Triangles in the file's outer parts, before the hidden ones were left out. */
    int found;

    private final JSONObject scene;
    private final ByteBuffer data;
    private int size;

    /** Thrown for a file that is not such a model. */
    static final class Unusable extends Exception {
        Unusable(String message) {
            super(message);
        }
    }

    private CarModel(JSONObject scene, ByteBuffer data) {
        this.scene = scene;
        this.data = data;
    }

    int triangles() {
        return places.length / 9;
    }

    static CarModel read(byte[] glb) throws Unusable {
        try {
            ByteBuffer file = ByteBuffer.wrap(glb).order(ByteOrder.LITTLE_ENDIAN);
            if (glb.length < 28 || file.getInt(0) != 0x46546C67 || file.getInt(4) != 2) throw new Unusable("is no glTF 2 file");
            int text = file.getInt(12);
            if (text < 0 || text > glb.length - 28 || file.getInt(16) != 0x4E4F534A) throw new Unusable("has no scene");
            JSONObject scene = new JSONObject(new String(glb, 20, text, StandardCharsets.UTF_8));
            int start = 20 + text + 8, length = file.getInt(20 + text);
            if (length < 0 || length > glb.length - start) throw new Unusable("is cut off");
            CarModel model = new CarModel(scene, ByteBuffer.wrap(glb, start, length).slice().order(ByteOrder.LITTLE_ENDIAN));
            model.build();
            return model;
        } catch (JSONException | RuntimeException damaged) {
            throw new Unusable("is damaged: " + damaged);
        }
    }

    private void build() throws JSONException, Unusable {
        JSONArray scenes = scene.getJSONArray("scenes");
        JSONArray roots = scenes.getJSONObject(scene.optInt("scene", 0)).getJSONArray("nodes");
        double[] same = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
        int material = -1;
        for (int i = 0; i < roots.length(); i++) material = Math.max(material, add(roots.getInt(i), same, 0));
        places = Arrays.copyOf(places, size * 3);
        normals = Arrays.copyOf(normals, size * 3);
        textures = Arrays.copyOf(textures, size * 2);
        found = triangles();
        if (found < 100) throw new Unusable("has only " + found + " triangles");
        keepVisible();
        fit();
        JSONObject look = scene.getJSONArray("materials").getJSONObject(Math.max(0, material)).getJSONObject("pbrMetallicRoughness");
        int texture = look.getJSONObject("baseColorTexture").getInt("index");
        int image = scene.getJSONArray("textures").getJSONObject(texture).getInt("source");
        JSONObject view = scene.getJSONArray("bufferViews").getJSONObject(scene.getJSONArray("images").getJSONObject(image).getInt("bufferView"));
        picture = new byte[view.getInt("byteLength")];
        ByteBuffer from = data.duplicate();
        from.position(view.optInt("byteOffset"));
        from.get(picture);
    }

    /** Adds the node and what hangs on it; returns the material of its triangles, or -1. All outer parts share one. */
    private int add(int index, double[] parent, int depth) throws JSONException, Unusable {
        if (depth > MAX_DEPTH) throw new Unusable("has parts in a circle");
        JSONObject node = scene.getJSONArray("nodes").getJSONObject(index);
        double[] place = times(parent, place(node));
        int material = -1;
        if (node.has("mesh") && !LEFT_OUT.matcher(node.optString("name")).matches()) {
            JSONArray parts = scene.getJSONArray("meshes").getJSONObject(node.getInt("mesh")).getJSONArray("primitives");
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.getJSONObject(i), values = part.getJSONObject("attributes");
                if (part.optInt("mode", TRIANGLES) != TRIANGLES || !values.has("NORMAL") || !values.has("TEXCOORD_0")) continue;
                float[] at = floats(values.getInt("POSITION"), 3), up = floats(values.getInt("NORMAL"), 3), uv = floats(values.getInt("TEXCOORD_0"), 2);
                int[] corners = corners(part.getInt("indices"));
                add(place, at, up, uv, corners);
                material = Math.max(material, part.optInt("material", -1));
            }
        }
        JSONArray children = node.optJSONArray("children");
        if (children != null) for (int i = 0; i < children.length(); i++) material = Math.max(material, add(children.getInt(i), place, depth + 1));
        return material;
    }

    private void add(double[] m, float[] at, float[] up, float[] uv, int[] corners) throws Unusable {
        int count = corners.length / 3 * 3;
        if ((size + count) / 3 > MAX_TRIANGLES) throw new Unusable("has too many triangles");
        if (places.length < (size + count) * 3) {
            int room = Math.max((size + count) * 2, 3 * 4096);
            places = Arrays.copyOf(places, room * 3);
            normals = Arrays.copyOf(normals, room * 3);
            textures = Arrays.copyOf(textures, room * 2);
        }
        for (int i = 0; i < count; i++, size++) {
            int c = corners[i];
            double x = at[c * 3], y = at[c * 3 + 1], z = at[c * 3 + 2], nx = up[c * 3], ny = up[c * 3 + 1], nz = up[c * 3 + 2];
            // Front is glTF's Z, left its X, up its Y.
            places[size * 3] = (float) (m[2] * x + m[6] * y + m[10] * z + m[14]);
            places[size * 3 + 1] = (float) (m[0] * x + m[4] * y + m[8] * z + m[12]);
            places[size * 3 + 2] = (float) (m[1] * x + m[5] * y + m[9] * z + m[13]);
            double front = m[2] * nx + m[6] * ny + m[10] * nz, left = m[0] * nx + m[4] * ny + m[8] * nz, top = m[1] * nx + m[5] * ny + m[9] * nz;
            double length = Math.sqrt(front * front + left * left + top * top);
            if (length == 0) length = 1;
            normals[size * 3] = (float) (front / length);
            normals[size * 3 + 1] = (float) (left / length);
            normals[size * 3 + 2] = (float) (top / length);
            textures[size * 2] = uv[c * 2];
            textures[size * 2 + 1] = 1 - uv[c * 2 + 1];
        }
    }

    /** The node's place in its parent, column by column as in glTF. */
    private static double[] place(JSONObject node) throws JSONException {
        double[] m = new double[16];
        JSONArray given = node.optJSONArray("matrix");
        if (given != null) {
            for (int i = 0; i < 16; i++) m[i] = given.getDouble(i);
            return m;
        }
        double[] t = numbers(node.optJSONArray("translation"), 0, 0, 0), q = numbers(node.optJSONArray("rotation"), 0, 0, 0, 1), s = numbers(node.optJSONArray("scale"), 1, 1, 1);
        double x = q[0], y = q[1], z = q[2], w = q[3];
        double[] r = {1 - 2 * (y * y + z * z), 2 * (x * y + z * w), 2 * (x * z - y * w), 2 * (x * y - z * w), 1 - 2 * (x * x + z * z), 2 * (y * z + x * w),
                2 * (x * z + y * w), 2 * (y * z - x * w), 1 - 2 * (x * x + y * y)};
        for (int column = 0; column < 3; column++) for (int row = 0; row < 3; row++) m[column * 4 + row] = r[column * 3 + row] * s[column];
        for (int row = 0; row < 3; row++) m[12 + row] = t[row];
        m[15] = 1;
        return m;
    }

    private static double[] numbers(JSONArray given, double... otherwise) throws JSONException {
        if (given != null) for (int i = 0; i < otherwise.length; i++) otherwise[i] = given.getDouble(i);
        return otherwise;
    }

    private static double[] times(double[] a, double[] b) {
        double[] m = new double[16];
        for (int column = 0; column < 4; column++) for (int row = 0; row < 4; row++)
            for (int i = 0; i < 4; i++) m[column * 4 + row] += a[i * 4 + row] * b[column * 4 + i];
        return m;
    }

    private float[] floats(int accessor, int width) throws JSONException, Unusable {
        JSONObject from = scene.getJSONArray("accessors").getJSONObject(accessor);
        if (from.getInt("componentType") != FLOAT || from.has("sparse")) throw new Unusable("has values of another kind");
        JSONObject view = scene.getJSONArray("bufferViews").getJSONObject(from.getInt("bufferView"));
        int count = from.getInt("count"), start = view.optInt("byteOffset") + from.optInt("byteOffset"), step = view.optInt("byteStride", width * 4);
        float[] values = new float[count * width];
        for (int i = 0; i < count; i++) for (int k = 0; k < width; k++) values[i * width + k] = data.getFloat(start + i * step + k * 4);
        return values;
    }

    private int[] corners(int accessor) throws JSONException, Unusable {
        JSONObject from = scene.getJSONArray("accessors").getJSONObject(accessor);
        int kind = from.getInt("componentType"), count = from.getInt("count");
        int start = scene.getJSONArray("bufferViews").getJSONObject(from.getInt("bufferView")).optInt("byteOffset") + from.optInt("byteOffset");
        int[] values = new int[count];
        for (int i = 0; i < count; i++) {
            if (kind == UNSIGNED_SHORT) values[i] = data.getShort(start + i * 2) & 0xFFFF;
            else if (kind == UNSIGNED_INT) values[i] = data.getInt(start + i * 4);
            else if (kind == UNSIGNED_BYTE) values[i] = data.get(start + i) & 0xFF;
            else throw new Unusable("has corners of another kind");
        }
        return values;
    }

    /** Leaves out every triangle that shows in none of the pictures: what is inside, below or smaller than a pixel. */
    private void keepVisible() {
        int count = triangles();
        boolean[] seen = new boolean[count];
        int[] front = new int[VIEW * VIEW];
        float[] depth = new float[VIEW * VIEW];
        float[] box = box();
        float middleX = (box[0] + box[3]) / 2, middleY = (box[1] + box[4]) / 2, middleZ = (box[2] + box[5]) / 2;
        double radius = Math.sqrt(Math.pow(box[3] - box[0], 2) + Math.pow(box[4] - box[1], 2) + Math.pow(box[5] - box[2], 2)) / 2;
        double scale = VIEW / 2.0 / radius;
        for (double above : ABOVE_DEGREES) for (int turn = 0; turn < AROUND; turn++) {
            double tilt = Math.toRadians(above), around = 2 * Math.PI * turn / AROUND;
            // To the viewer, to the right and up in the picture.
            double vx = Math.cos(tilt) * Math.cos(around), vy = Math.cos(tilt) * Math.sin(around), vz = Math.sin(tilt);
            double rx = -Math.sin(around), ry = Math.cos(around);
            double ux = vy * 0 - vz * ry, uy = vz * rx, uz = vx * ry - vy * rx;
            Arrays.fill(front, -1);
            Arrays.fill(depth, Float.NEGATIVE_INFINITY);
            float[] sx = new float[3], sy = new float[3], sz = new float[3];
            for (int t = 0; t < count; t++) {
                for (int k = 0; k < 3; k++) {
                    int p = t * 9 + k * 3;
                    double x = places[p] - middleX, y = places[p + 1] - middleY, z = places[p + 2] - middleZ;
                    sx[k] = (float) ((x * rx + y * ry) * scale + VIEW / 2.0);
                    sy[k] = (float) ((x * ux + y * uy + z * uz) * scale + VIEW / 2.0);
                    sz[k] = (float) (x * vx + y * vy + z * vz);
                }
                draw(t, sx, sy, sz, front, depth);
            }
            for (int t : front) if (t >= 0) seen[t] = true;
        }
        int kept = 0;
        for (int t = 0; t < count; t++) {
            if (!seen[t]) continue;
            System.arraycopy(places, t * 9, places, kept * 9, 9);
            System.arraycopy(normals, t * 9, normals, kept * 9, 9);
            System.arraycopy(textures, t * 6, textures, kept * 6, 6);
            kept++;
        }
        places = Arrays.copyOf(places, kept * 9);
        normals = Arrays.copyOf(normals, kept * 9);
        textures = Arrays.copyOf(textures, kept * 6);
    }

    /** Only from its front side, where its corners turn to the left. */
    private static void draw(int triangle, float[] x, float[] y, float[] z, int[] front, float[] depth) {
        float area = (x[1] - x[0]) * (y[2] - y[0]) - (x[2] - x[0]) * (y[1] - y[0]);
        if (area <= 0) return;
        int left = Math.max(0, (int) Math.ceil(Math.min(x[0], Math.min(x[1], x[2])) - 0.5f)), right = Math.min(VIEW - 1, (int) Math.floor(Math.max(x[0], Math.max(x[1], x[2])) - 0.5f));
        int low = Math.max(0, (int) Math.ceil(Math.min(y[0], Math.min(y[1], y[2])) - 0.5f)), high = Math.min(VIEW - 1, (int) Math.floor(Math.max(y[0], Math.max(y[1], y[2])) - 0.5f));
        for (int py = low; py <= high; py++) for (int px = left; px <= right; px++) {
            float cx = px + 0.5f, cy = py + 0.5f;
            float a = (x[2] - x[1]) * (cy - y[1]) - (y[2] - y[1]) * (cx - x[1]);
            float b = (x[0] - x[2]) * (cy - y[2]) - (y[0] - y[2]) * (cx - x[2]);
            float c = area - a - b;
            if (a < 0 || b < 0 || c < 0) continue;
            float near = (a * z[0] + b * z[1] + c * z[2]) / area;
            int at = py * VIEW + px;
            if (near > depth[at]) {
                depth[at] = near;
                front[at] = triangle;
            }
        }
    }

    private float[] box() {
        float[] box = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int i = 0; i < places.length; i++) {
            box[i % 3] = Math.min(box[i % 3], places[i]);
            box[3 + i % 3] = Math.max(box[3 + i % 3], places[i]);
        }
        return box;
    }

    /** Puts the middle of the car at the origin, its wheels on the ground, and gives it the length of Google's SUV. */
    private void fit() {
        float[] box = box();
        float scale = 2.68f / (box[3] - box[0]), x = (box[0] + box[3]) / 2, y = (box[1] + box[4]) / 2, z = box[2];
        for (int i = 0; i < places.length; i += 3) {
            places[i] = (places[i] - x) * scale;
            places[i + 1] = (places[i + 1] - y) * scale;
            places[i + 2] = (places[i + 2] - z) * scale;
        }
    }
}
