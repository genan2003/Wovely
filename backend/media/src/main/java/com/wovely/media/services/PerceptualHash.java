package com.wovely.media.services;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;

import javax.imageio.ImageIO;

/**
 * 64-bit DCT perceptual hash (PLAN.md 7.3): the fallback similarity when the vision service is down. Survives
 * resizing, re-encoding and mild colour changes; does not survive a new photo of the same thing from another angle,
 * which is what the CLIP embedding is for.
 *
 * <ol>
 *   <li>Luminance, box-filtered down to 32×32 with exact fractional pixel weights (independent of the size).</li>
 *   <li>2-D DCT-II; keep the 8×8 lowest frequencies.</li>
 *   <li>One bit per coefficient: above the median of the 63 non-DC coefficients.</li>
 * </ol>
 */
public final class PerceptualHash {

    static final int SIZE = 32;
    static final int LOW = 8;
    private static final double[][] COS = new double[SIZE][SIZE];

    static {
        for (int k = 0; k < SIZE; k++) {
            for (int n = 0; n < SIZE; n++) {
                COS[k][n] = Math.cos(Math.PI * (2 * n + 1) * k / (2.0 * SIZE));
            }
        }
    }

    private PerceptualHash() {
    }

    /** Hash of encoded image bytes (the stored JPEG/PNG). */
    public static long of(byte[] imageBytes) throws IOException {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(imageBytes));
        if (image == null) {
            throw new IOException("Not a readable image");
        }
        return of(image);
    }

    public static long of(BufferedImage image) {
        double[][] pixels = luminance32(image);
        double[][] dct = dct(pixels);
        double[] low = new double[LOW * LOW];
        for (int y = 0; y < LOW; y++) {
            for (int x = 0; x < LOW; x++) {
                low[y * LOW + x] = dct[y][x];
            }
        }
        double[] ac = Arrays.copyOfRange(low, 1, low.length);
        Arrays.sort(ac);
        double median = (ac[ac.length / 2 - 1] + ac[ac.length / 2]) / 2;
        // coefficients equal to the median (flat or two-tone images have many zeros) must not flip on rounding noise
        double tolerance = 1e-9 * Math.max(Math.abs(ac[0]), Math.abs(ac[ac.length - 1]));
        long hash = 0;
        for (int i = 0; i < low.length; i++) {
            if (low[i] > median + tolerance) {
                hash |= 1L << i;
            }
        }
        return hash;
    }

    /** Number of differing bits, 0 (same picture) to 64. */
    public static int distance(long a, long b) {
        return Long.bitCount(a ^ b);
    }

    /**
     * Exact box filter: each target cell is the mean of the source area it covers, partial pixels weighted by the
     * fraction inside the cell. Whole-pixel binning gives cells uneven weights when the size isn't a multiple of 32,
     * which turns fine textures (a weave) into low-frequency moiré that flips hash bits.
     */
    static double[][] luminance32(BufferedImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        double[][] lum = new double[h][w];
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            image.getRGB(0, y, w, 1, row, 0, w);
            for (int x = 0; x < w; x++) {
                int rgb = row[x];
                lum[y][x] = 0.299 * ((rgb >> 16) & 0xff) + 0.587 * ((rgb >> 8) & 0xff) + 0.114 * (rgb & 0xff);
            }
        }
        // separable: first columns into 32 bins per row, then rows into 32 bins
        double[][] cols = new double[h][SIZE];
        for (int y = 0; y < h; y++) {
            cols[y] = boxResample(lum[y], SIZE);
        }
        double[][] out = new double[SIZE][SIZE];
        double[] column = new double[h];
        for (int x = 0; x < SIZE; x++) {
            for (int y = 0; y < h; y++) column[y] = cols[y][x];
            double[] resampled = boxResample(column, SIZE);
            for (int y = 0; y < SIZE; y++) out[y][x] = resampled[y];
        }
        return out;
    }

    /** Means of {@code n} equal-width spans of {@code in}, with fractional edge pixels. */
    static double[] boxResample(double[] in, int n) {
        double[] out = new double[n];
        double step = (double) in.length / n;
        for (int i = 0; i < n; i++) {
            double from = i * step;
            double to = from + step;
            double sum = 0;
            for (int p = (int) Math.floor(from); p < Math.ceil(to) && p < in.length; p++) {
                double overlap = Math.min(to, p + 1) - Math.max(from, p);
                if (overlap > 0) sum += in[p] * overlap;
            }
            out[i] = sum / step;
        }
        return out;
    }

    static double[][] dct(double[][] in) {
        double[][] rows = new double[SIZE][SIZE];
        for (int y = 0; y < SIZE; y++) {
            for (int k = 0; k < LOW; k++) {
                double s = 0;
                for (int n = 0; n < SIZE; n++) s += in[y][n] * COS[k][n];
                rows[y][k] = s;
            }
        }
        double[][] out = new double[SIZE][SIZE];
        for (int k = 0; k < LOW; k++) {
            for (int x = 0; x < LOW; x++) {
                double s = 0;
                for (int n = 0; n < SIZE; n++) s += rows[n][x] * COS[k][n];
                out[k][x] = s;
            }
        }
        return out;
    }
}
