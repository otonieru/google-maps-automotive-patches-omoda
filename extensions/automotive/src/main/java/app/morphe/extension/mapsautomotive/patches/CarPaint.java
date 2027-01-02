package app.morphe.extension.mapsautomotive.patches;

/** Fork: paints the body of the Omoda's texture ({@link OmodaIcon}). Its paint is the only bright grey in it. Plain Java. */
final class CarPaint {
    /** Brightness from which a pixel is no longer tyre, glass or plastic, and from which it is paint. */
    private static final float DARK = 0.34f, PAINT = 0.5f;
    /** Colorfulness from which a pixel is a lamp, and up to which it is paint. */
    private static final float LAMP = 0.3f, GREY = 0.14f;

    private CarPaint() {
    }

    /** Gives the paint in [pixels] (0xAARRGGBB) the color [rgb], [light] times as bright; the rest stays. */
    static void paint(int[] pixels, int rgb, float light) {
        float red = (rgb >> 16 & 0xFF) / 255f * light, green = (rgb >> 8 & 0xFF) / 255f * light, blue = (rgb & 0xFF) / 255f * light;
        for (int i = 0; i < pixels.length; i++) {
            int pixel = pixels[i];
            float r = pixel >> 16 & 0xFF, g = pixel >> 8 & 0xFF, b = pixel & 0xFF;
            float most = Math.max(r, Math.max(g, b)), least = Math.min(r, Math.min(g, b));
            float much = most == 0 ? 0 : step(DARK, PAINT, (r + g + b) / 765) * (1 - step(GREY, LAMP, (most - least) / most));
            pixels[i] = 0xFF000000 | mix(r, red, much) << 16 | mix(g, green, much) << 8 | mix(b, blue, much);
        }
    }

    /** [pixels] as a square of [side], each pixel the mean of those it stands for; what is see-through counts as it is. */
    static int[] shrink(int[] pixels, int width, int height, int side) {
        int[] small = new int[side * side];
        for (int y = 0; y < side; y++) for (int x = 0; x < side; x++) {
            int left = (int) ((long) x * width / side), right = Math.max(left + 1, (int) ((x + 1L) * width / side));
            int top = (int) ((long) y * height / side), bottom = Math.max(top + 1, (int) ((y + 1L) * height / side));
            long r = 0, g = 0, b = 0;
            for (int v = top; v < bottom; v++) for (int u = left; u < right; u++) {
                int pixel = pixels[v * width + u];
                r += pixel >> 16 & 0xFF;
                g += pixel >> 8 & 0xFF;
                b += pixel & 0xFF;
            }
            long count = (long) (right - left) * (bottom - top);
            small[y * side + x] = 0xFF000000 | (int) (r / count) << 16 | (int) (g / count) << 8 | (int) (b / count);
        }
        return small;
    }

    private static int mix(float value, float color, float much) {
        return Math.min(255, Math.round(value * (1 - much + color * much)));
    }

    /** 0 below [from], 1 above [to], smooth between. */
    private static float step(float from, float to, float value) {
        float x = Math.max(0, Math.min(1, (value - from) / (to - from)));
        return x * x * (3 - 2 * x);
    }
}
