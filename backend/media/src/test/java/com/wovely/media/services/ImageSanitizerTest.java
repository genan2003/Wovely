package com.wovely.media.services;

import static com.wovely.media.support.TestImages.INDIGO;
import static com.wovely.media.support.TestImages.MADDER;
import static com.wovely.media.support.TestImages.MARKER;
import static com.wovely.media.support.TestImages.fixture;
import static com.wovely.media.support.TestImages.near;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Directory;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.drew.metadata.exif.GpsDirectory;
import com.wovely.media.services.ImageSanitizer.RejectedImageException;
import com.wovely.media.services.ImageSanitizer.SanitizedImage;
import com.wovely.media.support.TestImages;
import com.wovely.media.support.TestProps;

/** PLAN.md 8.1 — only clean, re-encoded images get stored. */
class ImageSanitizerTest {

    private final ImageSanitizer sanitizer = new ImageSanitizer(TestProps.props());

    private static BufferedImage pixels(SanitizedImage image) throws Exception {
        return ImageIO.read(new ByteArrayInputStream(image.bytes()));
    }

    private static String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    private static boolean hasDirectory(byte[] bytes, Class<? extends Directory> type) throws Exception {
        return ImageMetadataReader.readMetadata(new ByteArrayInputStream(bytes)).getFirstDirectoryOfType(type) != null;
    }

    @Test
    void aPhoneJpegLosesItsGpsPositionAndEveryOtherExifTag() throws Exception {
        byte[] original = fixture("photo-gps.jpg");
        assertThat(hasDirectory(original, GpsDirectory.class)).as("fixture has GPS").isTrue();
        assertThat(text(original)).contains(MARKER);

        SanitizedImage clean = sanitizer.sanitize(original, "image/jpeg");

        assertThat(clean.contentType()).isEqualTo("image/jpeg");
        assertThat(clean.extension()).isEqualTo("jpg");
        assertThat(hasDirectory(clean.bytes(), GpsDirectory.class)).isFalse();
        assertThat(hasDirectory(clean.bytes(), ExifIFD0Directory.class)).isFalse();
        assertThat(text(clean.bytes())).doesNotContain(MARKER).doesNotContain("Exif");
    }

    @Test
    void theExifOrientationIsAppliedToThePixelsBeforeItIsDropped() throws Exception {
        // 640×480, left half madder, right half indigo, EXIF orientation 6 (rotate 90° clockwise to view)
        SanitizedImage clean = sanitizer.sanitize(fixture("photo-gps.jpg"), "image/jpeg");

        assertThat(clean.width()).isEqualTo(480);
        assertThat(clean.height()).isEqualTo(640);
        BufferedImage img = pixels(clean);
        assertThat(img.getWidth()).isEqualTo(480);
        // after a clockwise turn the left half is on top
        assertThat(near(img.getRGB(240, 100), MADDER, 24)).as("top is madder").isTrue();
        assertThat(near(img.getRGB(240, 540), INDIGO, 24)).as("bottom is indigo").isTrue();
    }

    @Test
    void webpIsDecodedAndStoredWithoutItsMetadata() throws Exception {
        byte[] original = fixture("photo-gps.webp");
        assertThat(text(original)).contains(MARKER);

        SanitizedImage clean = sanitizer.sanitize(original, "image/webp");

        assertThat(clean.contentType()).isEqualTo("image/jpeg");
        assertThat(clean.width()).isEqualTo(160);
        assertThat(clean.height()).isEqualTo(120);
        assertThat(text(clean.bytes())).doesNotContain(MARKER);
    }

    @Test
    void transparencyIsKeptAsPng() throws Exception {
        SanitizedImage clean = sanitizer.sanitize(TestImages.png(100, 80, true), "image/png");
        assertThat(clean.contentType()).isEqualTo("image/png");
        assertThat(clean.extension()).isEqualTo("png");
        assertThat(pixels(clean).getColorModel().hasAlpha()).isTrue();
    }

    @Test
    void anOpaquePngBecomesJpeg() throws Exception {
        assertThat(sanitizer.sanitize(TestImages.png(100, 80, false), "image/png").contentType()).isEqualTo("image/jpeg");
    }

    @Test
    void aPayloadAppendedToARealJpegDoesNotSurvive() throws Exception {
        byte[] polyglot = TestImages.concat(TestImages.jpeg(120, 90),
                "<html><script>fetch('/api/auth/refresh')</script></html>".getBytes(StandardCharsets.US_ASCII));

        SanitizedImage clean = sanitizer.sanitize(polyglot, "image/jpeg");

        assertThat(text(clean.bytes())).doesNotContain("<script").doesNotContain("<html");
    }

    @Test
    void aPayloadHiddenInAJpegCommentDoesNotSurvive() throws Exception {
        byte[] hidden = TestImages.withJpegComment(TestImages.jpeg(120, 90), "<?php system($_GET['c']); ?>");
        assertThat(text(hidden)).contains("<?php");

        assertThat(text(sanitizer.sanitize(hidden, "image/jpeg").bytes())).doesNotContain("<?php");
    }

    @Test
    void aPayloadHiddenInAPngTextChunkDoesNotSurvive() throws Exception {
        byte[] hidden = TestImages.withPngText(TestImages.png(120, 90, true), "Comment", "<script>alert(1)</script>");
        assertThat(ImageIO.read(new ByteArrayInputStream(hidden))).as("still a valid PNG").isNotNull();

        assertThat(text(sanitizer.sanitize(hidden, "image/png").bytes())).doesNotContain("<script").doesNotContain("tEXt");
    }

    @Test
    void svgIsRefusedEvenWhenDeclaredAsAnImage() {
        assertThatThrownBy(() -> sanitizer.sanitize(fixture("script.svg"), "image/png"))
            .isInstanceOf(RejectedImageException.class)
            .hasMessage("Only JPEG, PNG and WebP images are accepted");
    }

    @ParameterizedTest
    @ValueSource(strings = { "<html><body>hi</body></html>", "GIF89a....", "%PDF-1.7", "PK\u0003\u0004zip" })
    void otherFileTypesAreRefused(String content) {
        assertThatThrownBy(() -> sanitizer.sanitize(content.getBytes(StandardCharsets.ISO_8859_1), "image/jpeg"))
            .isInstanceOf(RejectedImageException.class);
    }

    @Test
    void theContentMustBeTheDeclaredType() {
        assertThatThrownBy(() -> sanitizer.sanitize(TestImages.png(100, 100, false), "image/jpeg"))
            .isInstanceOf(RejectedImageException.class)
            .hasMessage("The file is image/png, not the declared image/jpeg");
    }

    @Test
    void aHeaderClaimingAHugeImageIsRefusedBeforeDecoding() {
        byte[] bomb = TestImages.pngHeaderClaiming(100_000, 100_000);
        assertThat(bomb.length).isLessThan(100);

        assertThatThrownBy(() -> sanitizer.sanitize(bomb, "image/png"))
            .isInstanceOf(RejectedImageException.class)
            .hasMessage("The image is too large (100000×100000)");
    }

    @Test
    void tooSmallImagesAreRefused() {
        assertThatThrownBy(() -> sanitizer.sanitize(TestImages.jpeg(32, 200), "image/jpeg"))
            .isInstanceOf(RejectedImageException.class)
            .hasMessageContaining("too small");
    }

    @Test
    void aBrokenFileWithAValidSignatureIsRefused() {
        byte[] broken = new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00, 0x13, 0x37 };
        assertThatThrownBy(() -> sanitizer.sanitize(broken, "image/jpeg"))
            .isInstanceOf(RejectedImageException.class)
            .hasMessage("The file could not be read as an image");
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 2, 3, 4, 5, 6, 7, 8 })
    void everyOrientationPutsTheLeftHalfWhereItBelongs(int orientation) {
        BufferedImage src = TestImages.halves(40, 20, false);
        BufferedImage out = ImageSanitizer.orient(src, orientation);
        boolean swapped = orientation >= 5;
        assertThat(out.getWidth()).isEqualTo(swapped ? 20 : 40);
        // where does the source's top-left pixel (madder) end up?
        int[][] corner = {
            {}, { 0, 0 }, { 39, 0 }, { 39, 19 }, { 0, 19 }, { 0, 0 }, { 19, 0 }, { 19, 39 }, { 0, 39 } };
        int x = corner[orientation][0];
        int y = corner[orientation][1];
        assertThat(near(out.getRGB(x, y), MADDER, 0)).as("orientation %d", orientation).isTrue();
    }
}
