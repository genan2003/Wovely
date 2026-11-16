package com.wovely.media.services;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Optional;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;

import org.springframework.stereotype.Component;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.wovely.media.config.MediaProperties;

/**
 * Turns an untrusted upload into a clean image (PLAN.md 8.1).
 *
 * <ol>
 * <li>The file type comes from the magic bytes, never from the name or the declared type, and must be JPEG, PNG or
 * WebP — SVG (scriptable), HTML, GIF and everything else is refused.</li>
 * <li>Width and height are read from the header and checked <em>before</em> the pixels are decoded, so a tiny file
 * claiming 100 000 × 100 000 pixels (a decompression bomb) never allocates its memory.</li>
 * <li>The pixels are decoded and re-encoded. Nothing of the original file survives except the pixels: EXIF (GPS
 * position, camera serial), XMP, comments, text chunks, and anything appended to or hidden in the file (polyglots)
 * are gone. The EXIF orientation is applied to the pixels first, so phone photos stay upright.</li>
 * </ol>
 * Opaque images become JPEG, images with transparency PNG; imgproxy serves WebP/AVIF from those.
 */
@Component
public class ImageSanitizer {

    static {
        ImageIO.setUseCache(false); // decode in memory, no temp files
        ImageIO.scanForPlugins();   // TwelveMonkeys readers inside the Spring Boot jar
    }

    /** A file type we accept, recognised by its leading bytes. */
    public enum Format {
        JPEG("image/jpeg", "jpeg"),
        PNG("image/png", "png"),
        WEBP("image/webp", "webp");

        public final String mimeType;
        final String imageIoName;

        Format(String mimeType, String imageIoName) {
            this.mimeType = mimeType;
            this.imageIoName = imageIoName;
        }

        public static Optional<Format> ofMimeType(String mimeType) {
            return Arrays.stream(values()).filter(f -> f.mimeType.equalsIgnoreCase(mimeType)).findFirst();
        }

        /** The MIME type the bytes really are, if accepted. */
        public static Optional<String> sniffed(byte[] b) {
            return sniff(b).map(f -> f.mimeType);
        }

        static Optional<Format> sniff(byte[] b) {
            if (startsWith(b, 0, 0xFF, 0xD8, 0xFF)) {
                return Optional.of(JPEG);
            }
            if (startsWith(b, 0, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) {
                return Optional.of(PNG);
            }
            if (startsWith(b, 0, 'R', 'I', 'F', 'F') && startsWith(b, 8, 'W', 'E', 'B', 'P')) {
                return Optional.of(WEBP);
            }
            return Optional.empty();
        }

        private static boolean startsWith(byte[] b, int offset, int... expected) {
            if (b.length < offset + expected.length) {
                return false;
            }
            for (int i = 0; i < expected.length; i++) {
                if ((b[offset + i] & 0xFF) != expected[i]) {
                    return false;
                }
            }
            return true;
        }
    }

    /** The re-encoded image that gets stored. */
    public record SanitizedImage(byte[] bytes, String contentType, String extension, int width, int height) {
    }

    /** The upload is not an image we accept; the message is safe to show the uploader. */
    public static class RejectedImageException extends Exception {
        public RejectedImageException(String message) {
            super(message);
        }
    }

    private final MediaProperties.Image limits;

    public ImageSanitizer(MediaProperties props) {
        this.limits = props.image();
    }

    public SanitizedImage sanitize(byte[] data, String declaredType) throws RejectedImageException {
        Format format = Format.sniff(data)
                .orElseThrow(() -> new RejectedImageException("Only JPEG, PNG and WebP images are accepted"));
        if (!format.mimeType.equalsIgnoreCase(declaredType)) {
            throw new RejectedImageException("The file is " + format.mimeType + ", not the declared " + declaredType);
        }
        BufferedImage pixels = orient(decode(data, format), orientation(data));
        return pixels.getColorModel().hasAlpha() ? encodePng(pixels) : encodeJpeg(pixels);
    }

    private BufferedImage decode(byte[] data, Format format) throws RejectedImageException {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName(format.imageIoName);
            if (!readers.hasNext()) {
                throw new IllegalStateException("No ImageIO reader for " + format);
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true); // ignore metadata: we never keep it
                checkDimensions(reader.getWidth(0), reader.getHeight(0));
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (RejectedImageException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new RejectedImageException("The file could not be read as an image");
        }
    }

    private void checkDimensions(int width, int height) throws RejectedImageException {
        if (width < limits.minSide() || height < limits.minSide()) {
            throw new RejectedImageException(
                    "The image is too small (" + width + "×" + height + "); at least " + limits.minSide() + " px a side");
        }
        if (width > limits.maxSide() || height > limits.maxSide() || (long) width * height > limits.maxPixels()) {
            throw new RejectedImageException("The image is too large (" + width + "×" + height + ")");
        }
    }

    /** EXIF orientation 1–8, or 1 when there is none (or it can't be read). */
    static int orientation(byte[] data) {
        try {
            Metadata metadata = ImageMetadataReader.readMetadata(new ByteArrayInputStream(data));
            ExifIFD0Directory exif = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
            if (exif != null && exif.containsTag(ExifIFD0Directory.TAG_ORIENTATION)) {
                int value = exif.getInt(ExifIFD0Directory.TAG_ORIENTATION);
                return value >= 1 && value <= 8 ? value : 1;
            }
        } catch (Exception e) {
            // unreadable metadata: keep the pixels as they are
        }
        return 1;
    }

    /** Applies an EXIF orientation to the pixels (5–8 swap width and height). */
    static BufferedImage orient(BufferedImage src, int orientation) {
        if (orientation <= 1) {
            return src;
        }
        int w = src.getWidth();
        int h = src.getHeight();
        boolean swap = orientation >= 5;
        int type = src.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        BufferedImage dst = new BufferedImage(swap ? h : w, swap ? w : h, type);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int dx;
                int dy;
                switch (orientation) {
                    case 2 -> { dx = w - 1 - x; dy = y; }             // mirror horizontal
                    case 3 -> { dx = w - 1 - x; dy = h - 1 - y; }     // rotate 180
                    case 4 -> { dx = x; dy = h - 1 - y; }             // mirror vertical
                    case 5 -> { dx = y; dy = x; }                     // transpose
                    case 6 -> { dx = h - 1 - y; dy = x; }             // rotate 90 clockwise
                    case 7 -> { dx = h - 1 - y; dy = w - 1 - x; }     // transverse
                    default -> { dx = y; dy = w - 1 - x; }            // 8: rotate 90 counter-clockwise
                }
                dst.setRGB(dx, dy, src.getRGB(x, y));
            }
        }
        return dst;
    }

    private SanitizedImage encodeJpeg(BufferedImage src) {
        BufferedImage rgb = src;
        if (src.getType() != BufferedImage.TYPE_INT_RGB) {
            rgb = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.drawImage(src, 0, 0, Color.WHITE, null);
            g.dispose();
        }
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam param = writer.getDefaultWriteParam();
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionQuality(limits.jpegQuality());
        return new SanitizedImage(write(writer, param, rgb), Format.JPEG.mimeType, "jpg", rgb.getWidth(), rgb.getHeight());
    }

    private SanitizedImage encodePng(BufferedImage src) {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("png").next();
        return new SanitizedImage(write(writer, writer.getDefaultWriteParam(), src), Format.PNG.mimeType, "png",
                src.getWidth(), src.getHeight());
    }

    private static byte[] write(ImageWriter writer, ImageWriteParam param, BufferedImage image) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            writer.write(null, new IIOImage(image, null, null), param); // no metadata written
        } catch (IOException e) {
            throw new IllegalStateException("Re-encoding failed", e);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }
}
