package com.wovely.media.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

import com.wovely.media.support.TestImages;

/** PLAN.md 7.3: the pHash fallback recognises the same picture after resizing and re-encoding, and only that. */
class PerceptualHashTest {

    private static BufferedImage read(byte[] bytes) throws IOException {
        return ImageIO.read(new ByteArrayInputStream(bytes));
    }

    /** Downscaled the way photo tools and phones do it (area averaging), not by skipping pixels. */
    private static BufferedImage scaled(BufferedImage src, double factor) {
        int w = Math.max(1, (int) (src.getWidth() * factor));
        int h = Math.max(1, (int) (src.getHeight() * factor));
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(src.getScaledInstance(w, h, java.awt.Image.SCALE_AREA_AVERAGING), 0, 0, null);
        g.dispose();
        return out;
    }

    /** A picture with its own structure: a light disc at (cx, cy) on a dark ground, with a band. */
    private static BufferedImage scene(int cx, int cy, boolean band) {
        BufferedImage img = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(40, 40, 60));
        g.fillRect(0, 0, 640, 480);
        g.setColor(new Color(230, 220, 200));
        g.fillOval(cx - 90, cy - 90, 180, 180);
        if (band) {
            g.fillRect(0, 400, 640, 50);
        }
        g.dispose();
        return img;
    }

    @Test
    void theSamePhotoResizedAndReencodedIsNearlyIdentical() throws Exception {
        byte[] basket = TestImages.fixture("seed-basket.jpg");
        long original = PerceptualHash.of(basket);
        long small = PerceptualHash.of(TestImages.encode(scaled(read(basket), 0.35), "png"));
        long recompressed = PerceptualHash.of(TestImages.encode(scaled(read(basket), 0.8), "jpg"));
        assertThat(PerceptualHash.distance(original, small)).isLessThanOrEqualTo(6);
        assertThat(PerceptualHash.distance(original, recompressed)).isLessThanOrEqualTo(6);
    }

    @Test
    void aDifferentPictureIsFarAway() {
        long a = PerceptualHash.of(scene(150, 120, false));
        long b = PerceptualHash.of(scene(480, 330, true));
        assertThat(PerceptualHash.distance(a, b)).isGreaterThan(16);
        assertThat(PerceptualHash.distance(a, PerceptualHash.of(scaled(scene(150, 120, false), 0.5)))).isLessThanOrEqualTo(4);
    }

    @Test
    void colourAloneIsNotADifferenceToPhash() throws Exception {
        // the seed photos share one layout in different colours: pHash compares structure, CLIP tells them apart
        long basket = PerceptualHash.of(TestImages.fixture("seed-basket.jpg"));
        long mug = PerceptualHash.of(TestImages.fixture("seed-mug.jpg"));
        assertThat(PerceptualHash.distance(basket, mug)).isLessThanOrEqualTo(8);
    }

    @Test
    void deterministicAndUsesAllBitsOfInformation() throws Exception {
        byte[] basket = TestImages.fixture("seed-basket.jpg");
        assertThat(PerceptualHash.of(basket)).isEqualTo(PerceptualHash.of(basket));
        // median split: roughly half of the 64 bits are set
        assertThat(Long.bitCount(PerceptualHash.of(basket))).isBetween(20, 44);
    }

    @Test
    void imagesSmallerThanTheGridStillHash() {
        BufferedImage tiny = new BufferedImage(5, 3, BufferedImage.TYPE_INT_RGB);
        tiny.setRGB(0, 0, Color.WHITE.getRGB());
        PerceptualHash.of(tiny); // no exception, no division by zero
        // many equal coefficients sit on the median: a couple of bits may flip, no more
        assertThat(PerceptualHash.distance(PerceptualHash.of(TestImages.halves(64, 64, false)),
                PerceptualHash.of(TestImages.halves(640, 640, false)))).isLessThanOrEqualTo(4);
    }

    @Test
    void notAnImageIsAnIOException() {
        assertThatThrownBy(() -> PerceptualHash.of("<svg/>".getBytes())).isInstanceOf(IOException.class);
    }

    @Test
    void distanceCountsDifferingBits() {
        assertThat(PerceptualHash.distance(0L, 0L)).isZero();
        assertThat(PerceptualHash.distance(0L, -1L)).isEqualTo(64);
        assertThat(PerceptualHash.distance(0b1010L, 0b0110L)).isEqualTo(2);
    }
}
