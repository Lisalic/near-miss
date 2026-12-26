package satcol.desktop;

import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;

import java.io.IOException;
import java.io.InputStream;

final class EarthTextures {
    static final int W = 2048, H = 1024, TILE = 256;
    static final double NIGHT_BELOW = -5, DAY_ABOVE = 3;
    /** The night side includes city lights. */
    final int[] day, night;

    private EarthTextures(int[] day, int[] night) {
        this.day = day;
        this.night = night;
    }

    static EarthTextures load() throws IOException {
        int[] src = new int[W * H];
        for (int x = 0; x < 8; x++)
            for (int y = 0; y < 4; y++) {
                String name = "/earth/ne2/" + x + "_" + y + ".jpg";
                try (InputStream in = EarthTextures.class.getResourceAsStream(name)) {
                    if (in == null) throw new IOException("Missing Earth tile " + name);
                    Image tile = new Image(in);
                    if (tile.isError() || tile.getWidth() != TILE || tile.getHeight() != TILE)
                        throw new IOException("Unreadable Earth tile " + name);

                    int top = (3 - y) * TILE, left = x * TILE;
                    tile.getPixelReader()
                            .getPixels(
                                    0,
                                    0,
                                    TILE,
                                    TILE,
                                    PixelFormat.getIntArgbInstance(),
                                    src,
                                    top * W + left,
                                    W);
                }
            }
        return fromSource(src, cityLights());
    }

    /** Brightness of the city lights for each pixel; null if the image can't be read. */
    private static int[] cityLights() {
        try (InputStream in = EarthTextures.class.getResourceAsStream("/earth/city-lights.png")) {
            Image lights = in == null ? null : new Image(in);
            if (lights == null
                    || lights.isError()
                    || lights.getWidth() != W
                    || lights.getHeight() != H) throw new IOException("unreadable image");
            int[] px = new int[W * H];
            lights.getPixelReader()
                    .getPixels(0, 0, W, H, PixelFormat.getIntArgbInstance(), px, 0, W);
            return px;
        } catch (IOException | RuntimeException ex) {
            System.err.println("City lights unavailable: " + ex.getMessage());
            return null;
        }
    }

    static boolean water(int rgb) {
        int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
        return b > r + 18 && b >= g - 6 && r < 175;
    }

    /** Derives both sides from an Earth image and, if there is one, a gray image of the lights. */
    static EarthTextures fromSource(int[] src, int[] lights) {
        if (src.length != W * H)
            throw new IllegalArgumentException("Expected " + W + "×" + H + " pixels");
        boolean[] wet = new boolean[src.length];
        for (int i = 0; i < src.length; i++) wet[i] = water(src[i]);
        int[] day = new int[src.length], night = new int[src.length];
        for (int y = 0; y < H; y++)
            for (int x = 0; x < W; x++) {
                int i = y * W + x, p = src[i];
                double lum = .299 * (p >> 16 & 255) + .587 * (p >> 8 & 255) + .114 * (p & 255);
                if (wet[i]) {
                    int v = clamp((int) Math.round(19 + (lum - 80) * .05), 16, 24);
                    day[i] = rgb(v, v, v + 4);
                    night[i] = rgb(10, 10, 12);
                } else if (coast(wet, x, y)) {
                    day[i] = rgb(108, 108, 117);
                    night[i] = rgb(44, 44, 50);
                } else {
                    int v = clamp((int) Math.round(46 + lum * .2), 46, 98),
                            n = clamp((int) Math.round(19 + lum * .025), 19, 26);
                    day[i] = rgb(v, v, v + 5);
                    night[i] = rgb(n, n, n + 3);
                }
            }
        if (lights != null)
            for (int i = 0; i < night.length; i++) night[i] = lit(night[i], lights[i] & 255);
        return new EarthTextures(day, night);
    }

    private static int lit(int night, int v) {
        return rgb(
                Math.min(255, (night >> 16 & 255) + v),
                Math.min(255, (night >> 8 & 255) + v * 210 / 255),
                Math.min(255, (night & 255) + v * 140 / 255));
    }

    private static boolean coast(boolean[] wet, int x, int y) {
        for (int dy = -1; dy <= 1; dy++) {
            int yy = y + dy;
            if (yy < 0 || yy >= H) continue;
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dy == 0) continue;
                int xx = (x + dx + W) % W;
                if (wet[yy * W + xx]) return true;
            }
        }
        return false;
    }

    int[] blend(double[] subsolar, int[] out) {
        if (out == null || out.length != W * H) out = new int[W * H];
        double sd = Math.sin(Math.toRadians(subsolar[0])),
                cd = Math.cos(Math.toRadians(subsolar[0]));
        double s0 = Math.sin(Math.toRadians(NIGHT_BELOW)), s1 = Math.sin(Math.toRadians(DAY_ABOVE));
        double[] cosH = new double[W];
        for (int x = 0; x < W; x++) cosH[x] = Math.cos(Math.toRadians(lon(x) - subsolar[1]));
        for (int y = 0; y < H; y++) {
            double lat = Math.toRadians(lat(y)), a = Math.sin(lat) * sd, b = Math.cos(lat) * cd;
            int row = y * W;
            for (int x = 0; x < W; x++) {
                double s = a + b * cosH[x];
                int i = row + x;
                if (s >= s1) {
                    out[i] = day[i];
                    continue;
                }
                if (s <= s0) {
                    out[i] = night[i];
                    continue;
                }
                double t = (s - s0) / (s1 - s0);
                t = t * t * (3 - 2 * t);
                int k = (int) Math.round(t * 256), d = day[i], n = night[i];
                out[i] =
                        0xFF000000
                                | mix(d >> 16 & 255, n >> 16 & 255, k) << 16
                                | mix(d >> 8 & 255, n >> 8 & 255, k) << 8
                                | mix(d & 255, n & 255, k);
            }
        }
        return out;
    }

    static double lat(int y) {
        return 90 - (y + .5) * 180.0 / H;
    }

    static double lon(int x) {
        return -180 + (x + .5) * 360.0 / W;
    }

    private static int mix(int day, int night, int k) {
        return (day * k + night * (256 - k)) >> 8;
    }

    private static int rgb(int r, int g, int b) {
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
