package com.clusterjam.catalog.infrastructure.images;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;

import com.clusterjam.catalog.application.photos.CatalogPhotos;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Pixels;
import com.clusterjam.catalog.application.photos.PhotoFailure;
import com.clusterjam.catalog.application.photos.PhotoFailure.Reason;
import com.clusterjam.catalog.application.ports.PhotoImages;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.stereotype.Component;

@Component
public class CatalogImageProcessor implements PhotoImages {

    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
    private static final byte[] JPEG_SIGNATURE = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final String FORMAT_PNG = "png";
    private static final String FORMAT_JPEG = "jpeg";
    private static final int FIRST_IMAGE_INDEX = 0;
    private static final int MIN_IMAGE_DIMENSION = 1;
    private static final int MAX_IMAGE_DIMENSION = 8192;
    private static final long MAX_IMAGE_PIXELS = 16_000_000L;
    private static final double THUMBNAIL_MAX_SIDE = 320.0;

    @Override
    public Pixels normalize(byte[] content) {
        if (content.length > CatalogPhotos.MAX_FILE_BYTES) {
            throw new PhotoFailure(Reason.TOO_LARGE);
        }
        try {
            return decode(content);
        } catch (IOException | IllegalArgumentException error) {
            throw new PhotoFailure(Reason.INVALID_IMAGE);
        }
    }

    private Pixels decode(byte[] content) throws IOException {
        String expectedFormat = detectFormat(content);
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(content))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new PhotoFailure(Reason.INVALID_IMAGE);
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                return renderNormalizedPixels(reader, expectedFormat);
            } finally {
                reader.dispose();
            }
        }
    }

    private String detectFormat(byte[] content) {
        if (matchesSignature(content, PNG_SIGNATURE)) {
            return FORMAT_PNG;
        }
        if (matchesSignature(content, JPEG_SIGNATURE)) {
            return FORMAT_JPEG;
        }
        throw new PhotoFailure(Reason.INVALID_IMAGE);
    }

    private boolean matchesSignature(byte[] content, byte[] signature) {
        return content.length >= signature.length
            && Arrays.equals(signature, Arrays.copyOf(content, signature.length));
    }

    private Pixels renderNormalizedPixels(ImageReader reader, String expectedFormat) throws IOException {
        if (!expectedFormat.equalsIgnoreCase(reader.getFormatName())) {
            throw new PhotoFailure(Reason.INVALID_IMAGE);
        }
        int width = reader.getWidth(FIRST_IMAGE_INDEX);
        int height = reader.getHeight(FIRST_IMAGE_INDEX);
        validateDimensions(width, height);
        BufferedImage decoded = reader.read(FIRST_IMAGE_INDEX);
        if (decoded == null) {
            throw new PhotoFailure(Reason.INVALID_IMAGE);
        }
        BufferedImage normalized = resize(decoded, width, height);
        double scale = Math.min(1.0, THUMBNAIL_MAX_SIDE / Math.max(width, height));
        BufferedImage thumbnail = resize(decoded,
            Math.max(MIN_IMAGE_DIMENSION, (int) (width * scale)),
            Math.max(MIN_IMAGE_DIMENSION, (int) (height * scale)));
        return new Pixels(encode(normalized), encode(thumbnail));
    }

    private void validateDimensions(int width, int height) {
        if (width < MIN_IMAGE_DIMENSION || height < MIN_IMAGE_DIMENSION
            || width > MAX_IMAGE_DIMENSION || height > MAX_IMAGE_DIMENSION
            || (long) width * height > MAX_IMAGE_PIXELS) {
            throw new PhotoFailure(Reason.INVALID_IMAGE);
        }
    }

    private BufferedImage resize(BufferedImage source, int width, int height) {
        var output = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        var graphics = output.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return output;
    }

    private byte[] encode(BufferedImage image) throws IOException {
        var output = new LimitedOutput();
        ImageIO.write(image, FORMAT_PNG, output);
        if (output.size() > CatalogPhotos.MAX_FILE_BYTES) {
            throw new PhotoFailure(Reason.TOO_LARGE);
        }
        return output.toByteArray();
    }

    private static final class LimitedOutput extends ByteArrayOutputStream {

        @Override
        public synchronized void write(byte[] bytes, int offset, int length) {
            if ((long) count + length > CatalogPhotos.MAX_FILE_BYTES) {
                throw new PhotoFailure(Reason.TOO_LARGE);
            }
            super.write(bytes, offset, length);
        }

        @Override
        public synchronized void write(int value) {
            if (count >= CatalogPhotos.MAX_FILE_BYTES) {
                throw new PhotoFailure(Reason.TOO_LARGE);
            }
            super.write(value);
        }
    }
}
