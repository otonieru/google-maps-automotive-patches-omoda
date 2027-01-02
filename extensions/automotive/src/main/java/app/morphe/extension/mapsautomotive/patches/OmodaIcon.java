package app.morphe.extension.mapsautomotive.patches;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Fork: the Omoda for {@link VehicleIcon}, in the colors it is sold in. Nothing of it is in this app: its firmware keeps a
 * model of the car for the 360° camera's view, and this makes the icon from that file on the head unit itself, once for
 * each chosen color ({@link CarModel}, {@link CarPaint}, {@link FbxWriter}).
 */
final class OmodaIcon {
    private static final String MODEL = "/system/etc/avmdata/car/car.glb";
    private static final long LEAST_BYTES = 64 * 1024, MOST_BYTES = 24 * 1024 * 1024;
    /** In the file name on the head unit: a new number makes the icons anew after a change in how they are made. */
    private static final int MADE = 2;
    /** The texture's side: about twice the icon's size, since Maps does not smooth a texture that it shrinks further. */
    private static final int TEXTURE = 512, QUALITY = 90;
    /** The model's own paint is a light grey: white needs it brighter. */
    private static final float WHITER = 1.25f;

    private OmodaIcon() {
    }

    /** A color of the car, lighter than the real paint: the map is small and often dark. */
    enum Color {
        BLUE(0x6FA3F5), BLACK(0x646C77), WHITE(0xFFFFFF), RED(0xF55C57), DARK_GREY(0xA9B0B8), TEAL_GREEN(0x5FC4BA);

        final int rgb;
        final String id;

        Color(int rgb) {
            this.rgb = rgb;
            this.id = "omoda_" + name().toLowerCase(java.util.Locale.ROOT);
        }

        static Color of(String id) {
            for (Color color : values()) if (color.id.equals(id)) return color;
            return null;
        }

        String file() {
            return id + "-" + MADE + ".fbx";
        }

        String label(AppLanguage.Language language) {
            switch (this) {
                case BLUE: return language.choose("Omoda · Blue", "Omoda · น้ำเงิน", "Omoda · Azul");
                case BLACK: return language.choose("Omoda · Black", "Omoda · ดำ", "Omoda · Negro");
                case WHITE: return language.choose("Omoda · White", "Omoda · ขาว", "Omoda · Blanco");
                case RED: return language.choose("Omoda · Red", "Omoda · แดง", "Omoda · Rojo");
                case DARK_GREY: return language.choose("Omoda · Dark grey", "Omoda · เทาเข้ม", "Omoda · Gris oscuro");
                default: return language.choose("Omoda · Teal green", "Omoda · เขียวอมฟ้า", "Omoda · Verde azulado");
            }
        }
    }

    /** Whether this head unit has the model. A look at the file only. */
    static boolean here() {
        try {
            File file = new File(MODEL);
            return file.isFile() && file.canRead() && file.length() >= LEAST_BYTES && file.length() <= MOST_BYTES;
        } catch (RuntimeException error) {
            return false;
        }
    }

    /** What the problem report says about the file. */
    static String state() {
        File file = new File(MODEL);
        return !file.exists() ? "not on this head unit" : !file.canRead() ? "not readable" : here() ? "there" : file.length() + " bytes";
    }

    /** The icon in [color] as Maps reads it. Takes a few seconds and some tens of MB: never on the main thread. */
    static byte[] make(Color color) throws IOException, CarModel.Unusable {
        if (!here()) throw new CarModel.Unusable("is " + state());
        CarModel car = CarModel.read(read(new File(MODEL)));
        byte[] texture = texture(car.picture, color.rgb);
        car.picture = null;
        return FbxWriter.write(car, texture);
    }

    private static byte[] texture(byte[] picture, int rgb) throws CarModel.Unusable {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(picture, 0, picture.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0) throw new CarModel.Unusable("has a picture that can't be read");
        options.inJustDecodeBounds = false;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        // The colors under a see-through part count as they are.
        options.inPremultiplied = false;
        // Twice the size that is wanted, the rest is smoothed below.
        options.inSampleSize = 1;
        while (Math.min(options.outWidth, options.outHeight) / (options.inSampleSize * 2) >= TEXTURE * 2) options.inSampleSize *= 2;
        Bitmap bitmap = BitmapFactory.decodeByteArray(picture, 0, picture.length, options);
        if (bitmap == null) throw new CarModel.Unusable("has a picture that can't be read");
        int width = bitmap.getWidth(), height = bitmap.getHeight();
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        bitmap.recycle();
        int[] small = CarPaint.shrink(pixels, width, height, TEXTURE);
        CarPaint.paint(small, rgb, rgb == Color.WHITE.rgb ? WHITER : 1);
        Bitmap painted = Bitmap.createBitmap(small, TEXTURE, TEXTURE, Bitmap.Config.ARGB_8888);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
            if (!painted.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) throw new CarModel.Unusable("has a picture that can't be written");
            return out.toByteArray();
        } finally {
            painted.recycle();
        }
    }

    private static byte[] read(File file) throws IOException {
        byte[] body = new byte[(int) file.length()];
        try (InputStream in = new FileInputStream(file)) {
            int at = 0;
            for (int count; at < body.length && (count = in.read(body, at, body.length - at)) > 0; ) at += count;
            if (at < body.length) throw new IOException("read " + at + " of " + body.length + " bytes");
        }
        return body;
    }
}
