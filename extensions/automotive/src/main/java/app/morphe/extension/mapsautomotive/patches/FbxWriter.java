package app.morphe.extension.mapsautomotive.patches;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Deflater;

/**
 * Fork: writes a {@link CarModel} as the FBX 7.5 file that Maps' reader takes, built as Google's own icons are: one mesh
 * with one texture, hung on one bone, and the four poses "idle", "drive", "left" and "right". Maps makes every picture of
 * every pose ahead, 30 a second, each with all corners, so a second of this car would take far too much memory. The car
 * stands still on the map (see VehicleIconPatch), so a pose here is two equal pictures: Maps shows the first, but always
 * reads the one after it too. Plain Java.
 */
final class FbxWriter {
    static final String[] POSES = {"idle", "drive", "left", "right"};
    /** Two pictures of 30 a second, in FBX's units of time. */
    private static final long LENGTH = 2 * 46_186_158_000L / 30;
    private static final String SPLIT = "\u0000\u0001";
    private static final byte[] FOOT_ID = bytes(0xfa, 0xbc, 0xa8, 0x0d, 0xd7, 0xca, 0xd5, 0x64, 0xb2, 0x76, 0xfa, 0x81, 0x1c, 0xfd, 0x28, 0x72),
            FOOT_END = bytes(0xf8, 0x5a, 0x8c, 0x6a, 0xde, 0xf5, 0xd9, 0x7e, 0xec, 0xe9, 0x0c, 0xe3, 0x75, 0x8f, 0x29, 0x0b),
            FILE_ID = bytes(0x2b, 0xb7, 0x2e, 0xed, 0xb0, 0x24, 0xce, 0xc0, 0xbd, 0xca, 0xb1, 0x22, 0xa7, 0x2d, 0xfa, 0xf0);
    private static final int VERSION = 7500, NAME_ROOM = 255;

    private FbxWriter() {
    }

    private static byte[] bytes(int... values) {
        byte[] bytes = new byte[values.length];
        for (int i = 0; i < values.length; i++) bytes[i] = (byte) values[i];
        return bytes;
    }

    /** A named record with values and records in it. */
    private static final class Node {
        final String name;
        final Object[] values;
        final List<Node> in = new ArrayList<>();

        Node(String name, Object... values) {
            this.name = name;
            this.values = values;
        }

        Node with(String name, Object... values) {
            in.add(new Node(name, values));
            return this;
        }

        Node add(Node node) {
            in.add(node);
            return node;
        }
    }

    private static Node vector(Node properties, String name, String kind, String flags, double x, double y, double z) {
        return properties.with("P", name, kind, "", flags, x, y, z);
    }

    static byte[] write(CarModel car, byte[] jpeg) {
        int corners = car.places.length / 3;
        double[] places = new double[corners * 3], normals = new double[corners * 3], textures = new double[corners * 2], weights = new double[corners];
        int[] order = new int[corners], numbers = new int[corners], materials = new int[corners / 3];
        for (int i = 0; i < corners * 3; i++) {
            places[i] = car.places[i];
            normals[i] = car.normals[i];
        }
        for (int i = 0; i < corners * 2; i++) textures[i] = car.textures[i];
        for (int i = 0; i < corners; i++) {
            numbers[i] = i;
            // The last corner of a polygon is written as its complement.
            order[i] = i % 3 == 2 ? ~i : i;
            weights[i] = 1;
        }
        long id = 1000, root = id++, bone = id++, mesh = id++, limb = id++, shape = id++, material = id++, skin = id++, cluster = id++, video = id++, texture = id++;
        Node file = new Node("");

        Node header = file.add(new Node("FBXHeaderExtension"));
        header.with("FBXHeaderVersion", 1003).with("FBXVersion", VERSION).with("EncryptionType", 0);
        header.add(new Node("CreationTimeStamp")).with("Version", 1000).with("Year", 2027).with("Month", 1).with("Day", 2)
                .with("Hour", 0).with("Minute", 0).with("Second", 0).with("Millisecond", 0);
        header.with("Creator", "Maps on the Omoda");
        file.with("FileId", (Object) FILE_ID).with("CreationTime", "2027-01-02 00:00:00:000").with("Creator", "Maps on the Omoda");

        Node settings = file.add(new Node("GlobalSettings")).with("Version", 1000).add(new Node("Properties70"));
        String[] axes = {"UpAxis", "UpAxisSign", "FrontAxis", "FrontAxisSign", "CoordAxis", "CoordAxisSign", "OriginalUpAxis", "OriginalUpAxisSign"};
        int[] axis = {1, 1, 2, 1, 0, 1, -1, 1};
        for (int i = 0; i < axes.length; i++) settings.with("P", axes[i], "int", "Integer", "", axis[i]);
        settings.with("P", "UnitScaleFactor", "double", "Number", "", 1.0).with("P", "OriginalUnitScaleFactor", "double", "Number", "", 1.0)
                .with("P", "TimeMode", "enum", "", "", 3).with("P", "TimeSpanStart", "KTime", "Time", "", 0L).with("P", "TimeSpanStop", "KTime", "Time", "", LENGTH);

        file.add(new Node("Documents")).with("Count", 1).add(new Node("Document", 900L, "", "Scene")).with("RootNode", 0L);
        file.with("References");
        Node kinds = file.add(new Node("Definitions")).with("Version", 100).with("Count", 31);
        Object[][] counts = {{"GlobalSettings", 1}, {"NodeAttribute", 1}, {"Model", 3}, {"Material", 1}, {"Texture", 1}, {"Video", 1}, {"Geometry", 1},
                {"Deformer", 2}, {"AnimationStack", 4}, {"AnimationLayer", 4}, {"AnimationCurveNode", 4}, {"AnimationCurve", 4}};
        for (Object[] count : counts) kinds.add(new Node("ObjectType", count[0])).with("Count", count[1]);

        Node objects = file.add(new Node("Objects"));
        objects.add(new Node("NodeAttribute", limb, SPLIT + "NodeAttribute", "LimbNode")).with("TypeFlags", "Skeleton");

        Node geometry = objects.add(new Node("Geometry", shape, SPLIT + "Geometry", "Mesh"));
        geometry.with("Vertices", (Object) places).with("PolygonVertexIndex", (Object) order).with("GeometryVersion", 124);
        geometry.add(new Node("LayerElementNormal", 0)).with("Version", 102).with("Name", "").with("MappingInformationType", "ByPolygonVertex")
                .with("ReferenceInformationType", "Direct").with("Normals", (Object) normals).with("NormalsW", (Object) weights);
        geometry.add(new Node("LayerElementUV", 0)).with("Version", 101).with("Name", "UVMap").with("MappingInformationType", "ByPolygonVertex")
                .with("ReferenceInformationType", "IndexToDirect").with("UV", (Object) textures).with("UVIndex", (Object) numbers);
        geometry.add(new Node("LayerElementMaterial", 0)).with("Version", 101).with("Name", "MaterialLayer").with("MappingInformationType", "ByPolygon")
                .with("ReferenceInformationType", "IndexToDirect").with("Materials", (Object) materials);
        Node layer = geometry.add(new Node("Layer", 0)).with("Version", 100);
        for (String kind : new String[]{"LayerElementNormal", "LayerElementMaterial", "LayerElementUV"}) layer.add(new Node("LayerElement")).with("Type", kind).with("TypedIndex", 0);

        objects.add(model(root, "Omoda", "Null"));
        objects.add(model(bone, "Body", "LimbNode"));
        objects.add(model(mesh, "Car", "Mesh"));

        Node look = objects.add(new Node("Material", material, "Color" + SPLIT + "Material", "")).with("Version", 102).with("ShadingModel", "lambert")
                .with("MultiLayer", 0).add(new Node("Properties70"));
        vector(look, "AmbientColor", "Color", "A", 0, 0, 0);
        look.with("P", "DiffuseFactor", "Number", "", "A", 0.8);
        look.with("P", "Diffuse", "Vector3D", "Vector", "", 0.64, 0.64, 0.64).with("P", "Opacity", "double", "Number", "", 1.0);

        objects.add(new Node("Deformer", skin, SPLIT + "Deformer", "Skin")).with("Version", 101).with("Link_DeformAcuracy", 50.0);
        double[] same = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
        objects.add(new Node("Deformer", cluster, SPLIT + "SubDeformer", "Cluster")).with("Version", 100).with("UserData", "", "")
                .with("Indexes", (Object) numbers).with("Weights", (Object) weights).with("Transform", (Object) same).with("TransformLink", (Object) same.clone());

        String picture = "car.jpg";
        Node clip = objects.add(new Node("Video", video, picture + SPLIT + "Video", "Clip")).with("Type", "Clip");
        clip.add(new Node("Properties70")).with("P", "Path", "KString", "XRefUrl", "", picture).with("P", "RelPath", "KString", "XRefUrl", "", picture);
        clip.with("UseMipMap", 0).with("Filename", picture).with("RelativeFilename", picture).with("Content", (Object) jpeg);
        Node paper = objects.add(new Node("Texture", texture, picture + SPLIT + "Texture", "")).with("Type", "TextureVideoClip").with("Version", 202)
                .with("TextureName", picture + SPLIT + "Texture");
        paper.with("Media", picture + SPLIT + "Video").with("FileName", picture).with("RelativeFilename", picture)
                .with("ModelUVTranslation", 0.0, 0.0).with("ModelUVScaling", 1.0, 1.0).with("Texture_Alpha_Source", "None").with("Cropping", 0, 0, 0, 0);

        Node links = new Node("Connections");
        link(links, root, 0);
        link(links, bone, root);
        link(links, mesh, root);
        link(links, limb, bone);
        link(links, shape, mesh);
        link(links, material, mesh);
        links.with("C", "OP", texture, material, "DiffuseColor");
        link(links, video, texture);
        link(links, skin, shape);
        link(links, cluster, skin);
        link(links, bone, cluster);
        Node takes = new Node("Takes").with("Current", "");
        for (String pose : POSES) {
            long stack = id++, level = id++, move = id++, curve = id++;
            objects.add(new Node("AnimationStack", stack, pose + SPLIT + "AnimStack", "")).add(new Node("Properties70"))
                    .with("P", "LocalStop", "KTime", "Time", "", LENGTH).with("P", "ReferenceStop", "KTime", "Time", "", LENGTH);
            objects.add(new Node("AnimationLayer", level, "Layer0" + SPLIT + "AnimLayer", ""));
            objects.add(new Node("AnimationCurveNode", move, "T" + SPLIT + "AnimCurveNode", "")).add(new Node("Properties70"))
                    .with("P", "d|X", "Number", "", "A", 0.0).with("P", "d|Y", "Number", "", "A", 0.0).with("P", "d|Z", "Number", "", "A", 0.0);
            objects.add(new Node("AnimationCurve", curve, SPLIT + "AnimCurve", "")).with("Default", 0.0).with("KeyVer", 4009)
                    .with("KeyTime", (Object) new long[]{0, LENGTH}).with("KeyValueFloat", (Object) new float[]{0, 0}).with("KeyAttrFlags", (Object) new int[]{260})
                    .with("KeyAttrDataFloat", (Object) new float[]{0, 0, 0, 0}).with("KeyAttrRefCount", (Object) new int[]{2});
            link(links, level, stack);
            link(links, move, level);
            links.with("C", "OP", move, bone, "Lcl Translation").with("C", "OP", curve, move, "d|Y");
            takes.add(new Node("Take", pose)).with("FileName", pose + ".tak").with("LocalTime", 0L, LENGTH).with("ReferenceTime", 0L, LENGTH);
        }
        file.add(links);
        file.add(takes);
        return file(file);
    }

    private static Node model(long id, String name, String kind) {
        Node model = new Node("Model", id, name + SPLIT + "Model", kind).with("Version", 232);
        Node properties = model.add(new Node("Properties70"));
        vector(properties, "Lcl Translation", "Lcl Translation", "A", 0, 0, 0);
        vector(properties, "Lcl Rotation", "Lcl Rotation", "A", 0, 0, 0);
        vector(properties, "Lcl Scaling", "Lcl Scaling", "A", 1, 1, 1);
        return model.with("Shading", true).with("Culling", "CullingOff");
    }

    private static void link(Node links, long what, long to) {
        links.with("C", "OO", what, to);
    }

    // ---- The binary form ----

    private static byte[] file(Node file) {
        Out out = new Out();
        out.text("Kaydara FBX Binary  ");
        out.write(0);
        out.write(0x1A);
        out.write(0);
        out.number(VERSION);
        for (Node node : file.in) out.node(node);
        out.nothing();
        out.raw(FOOT_ID);
        out.raw(new byte[(16 - out.size() % 16) % 16 + 4]);
        out.number(VERSION);
        out.raw(new byte[120]);
        out.raw(FOOT_END);
        return out.toByteArray();
    }

    private static final class Out extends ByteArrayOutputStream {
        private static final int HEAD = 25;

        Out() {
            super(1 << 20);
        }

        void raw(byte[] bytes) {
            write(bytes, 0, bytes.length);
        }

        void text(String text) {
            raw(text.getBytes(StandardCharsets.UTF_8));
        }

        void number(int value) {
            raw(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array());
        }

        void nothing() {
            raw(new byte[HEAD]);
        }

        void node(Node node) {
            int start = size();
            byte[] name = node.name.getBytes(StandardCharsets.UTF_8);
            if (name.length > NAME_ROOM) throw new IllegalArgumentException(node.name);
            raw(new byte[24]);
            write(name.length);
            raw(name);
            int from = size();
            for (Object value : node.values) value(value);
            int values = size() - from;
            if (!node.in.isEmpty() || node.values.length == 0) {
                for (Node in : node.in) node(in);
                nothing();
            }
            ByteBuffer.wrap(buf, start, 24).order(ByteOrder.LITTLE_ENDIAN).putLong(size()).putLong(node.values.length).putLong(values);
        }

        private void value(Object value) {
            if (value instanceof String || value instanceof byte[]) {
                byte[] bytes = value instanceof String ? ((String) value).getBytes(StandardCharsets.UTF_8) : (byte[]) value;
                write(value instanceof String ? 'S' : 'R');
                number(bytes.length);
                raw(bytes);
            } else if (value instanceof Integer) {
                write('I');
                number((Integer) value);
            } else if (value instanceof Long) {
                write('L');
                raw(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong((Long) value).array());
            } else if (value instanceof Double) {
                write('D');
                raw(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble((Double) value).array());
            } else if (value instanceof Boolean) {
                write('C');
                write((Boolean) value ? 1 : 0);
            } else {
                array(value);
            }
        }

        private void array(Object value) {
            char kind;
            int count;
            ByteBuffer plain;
            if (value instanceof double[]) {
                double[] all = (double[]) value;
                kind = 'd';
                plain = room((count = all.length) * 8);
                plain.asDoubleBuffer().put(all);
            } else if (value instanceof float[]) {
                float[] all = (float[]) value;
                kind = 'f';
                plain = room((count = all.length) * 4);
                plain.asFloatBuffer().put(all);
            } else if (value instanceof int[]) {
                int[] all = (int[]) value;
                kind = 'i';
                plain = room((count = all.length) * 4);
                plain.asIntBuffer().put(all);
            } else if (value instanceof long[]) {
                long[] all = (long[]) value;
                kind = 'l';
                plain = room((count = all.length) * 8);
                plain.asLongBuffer().put(all);
            } else {
                throw new IllegalArgumentException(String.valueOf(value));
            }
            byte[] bytes = plain.array();
            boolean pack = bytes.length > 256;
            if (pack) bytes = packed(bytes);
            write(kind);
            number(count);
            number(pack ? 1 : 0);
            number(bytes.length);
            raw(bytes);
        }

        private static ByteBuffer room(int bytes) {
            return ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN);
        }

        private static byte[] packed(byte[] bytes) {
            Deflater deflater = new Deflater(Deflater.BEST_SPEED);
            try {
                deflater.setInput(bytes);
                deflater.finish();
                ByteArrayOutputStream out = new ByteArrayOutputStream(bytes.length / 2);
                byte[] part = new byte[16 * 1024];
                while (!deflater.finished()) out.write(part, 0, deflater.deflate(part));
                return out.toByteArray();
            } finally {
                deflater.end();
            }
        }
    }
}
