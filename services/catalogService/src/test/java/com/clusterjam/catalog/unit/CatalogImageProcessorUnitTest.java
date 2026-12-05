package com.clusterjam.catalog.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

import com.clusterjam.catalog.application.photos.CatalogPhotos;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Pixels;
import com.clusterjam.catalog.application.photos.PhotoFailure;
import com.clusterjam.catalog.application.photos.PhotoFailure.Reason;
import com.clusterjam.catalog.infrastructure.images.CatalogImageProcessor;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("unit")
class CatalogImageProcessorUnitTest {
    private final CatalogImageProcessor processor = new CatalogImageProcessor();

    @Test
    void normalizesValidPngAndScalesThumbnailToAtMost320Pixels() throws IOException {
        byte[] input = encodeImage("png", 640, 320);

        Pixels pixels = processor.normalize(input);

        BufferedImage original = ImageIO.read(new ByteArrayInputStream(pixels.original()));
        BufferedImage thumb = ImageIO.read(new ByteArrayInputStream(pixels.thumbnail()));
        assertEquals(640, original.getWidth());
        assertEquals(320, original.getHeight());
        assertEquals(320, thumb.getWidth());
        assertEquals(160, thumb.getHeight());
        assertTrue(pixels.original().length > 8);
    }

    @Test
    void normalizesValidJpegToPngAndPreservesMinimumThumbnailDimension() throws IOException {
        byte[] input = encodeImage("jpeg", 1000, 1);

        Pixels pixels = processor.normalize(input);

        BufferedImage original = ImageIO.read(new ByteArrayInputStream(pixels.original()));
        BufferedImage thumb = ImageIO.read(new ByteArrayInputStream(pixels.thumbnail()));
        assertEquals(1000, original.getWidth());
        assertEquals(1, original.getHeight());
        assertEquals(320, thumb.getWidth());
        assertEquals(1, thumb.getHeight());
    }

    @Test
    void comparesPixelsByArrayContentAndFormatsSummaryInToString() {
        Pixels first = new Pixels(new byte[]{1, 2, 3}, new byte[]{4, 5});
        Pixels sameContent = new Pixels(new byte[]{1, 2, 3}, new byte[]{4, 5});
        Pixels different = new Pixels(new byte[]{1, 2, 9}, new byte[]{4, 5});

        assertEquals(first, sameContent);
        assertEquals(first.hashCode(), sameContent.hashCode());
        assertNotEquals(first, different);
        assertEquals("Pixels[original=3B, thumbnail=2B]", first.toString());
    }

    @Test
    void acceptsImageAtExactMaxFileByteLimit() throws IOException {
        byte[] input = paddedPng(CatalogPhotos.MAX_FILE_BYTES);

        Pixels pixels = processor.normalize(input);

        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(pixels.original()));
        assertEquals(1, decoded.getWidth());
        assertEquals(1, decoded.getHeight());
    }

    @Test
    void rejectsImageOneByteOverMaxFileLimit() {
        byte[] oversized = new byte[CatalogPhotos.MAX_FILE_BYTES + 1];

        PhotoFailure failure = assertThrows(PhotoFailure.class, () -> processor.normalize(oversized));

        assertEquals(Reason.TOO_LARGE, failure.reason());
    }

    @Test
    void acceptsMinimum1x1ImageDimension() throws IOException {
        byte[] oneByOne = encodeImage("png", 1, 1);

        Pixels result = processor.normalize(oneByOne);

        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(result.original()));
        assertEquals(1, decoded.getWidth());
        assertEquals(1, decoded.getHeight());
    }

    @Test
    void acceptsMaximum8192PixelSideDimension() throws IOException {
        byte[] maxWidth = encodeImage("png", 8192, 1);

        Pixels result = processor.normalize(maxWidth);

        assertEquals(8192, ImageIO.read(new ByteArrayInputStream(result.original())).getWidth());
        assertEquals(320, ImageIO.read(new ByteArrayInputStream(result.thumbnail())).getWidth());
    }

    @Test
    void acceptsExactSixteenMillionPixelBoundary() throws IOException {
        byte[] maxPixels = encodeBinaryPng(4000, 4000);

        Pixels pixels = processor.normalize(maxPixels);

        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(pixels.original()));
        assertEquals(4000, decoded.getWidth());
        assertEquals(4000, decoded.getHeight());
    }

    @Test
    void rejectsWidthOver8192Pixels() throws IOException {
        byte[] tooWide = encodeBinaryPng(8193, 1);

        PhotoFailure failure = assertThrows(PhotoFailure.class, () -> processor.normalize(tooWide));

        assertEquals(Reason.INVALID_IMAGE, failure.reason());
    }

    @Test
    void rejectsTotalPixelsOverSixteenMillion() throws IOException {
        byte[] tooManyPixels = encodeBinaryPng(4000, 4001);

        PhotoFailure failure = assertThrows(PhotoFailure.class, () -> processor.normalize(tooManyPixels));

        assertEquals(Reason.INVALID_IMAGE, failure.reason());
    }

    @Test
    void rejectsNonImageTextPayload() {
        byte[] plainText = "not-an-image".getBytes(StandardCharsets.UTF_8);

        PhotoFailure failure = assertThrows(PhotoFailure.class, () -> processor.normalize(plainText));

        assertEquals(Reason.INVALID_IMAGE, failure.reason());
    }

    @Test
    void rejectsCorruptPayloadWithPngSignature() {
        byte[] fakePng = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x01};

        PhotoFailure failure = assertThrows(PhotoFailure.class, () -> processor.normalize(fakePng));

        assertEquals(Reason.INVALID_IMAGE, failure.reason());
    }

    private byte[] encodeImage(String format, int width, int height) throws IOException {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(Color.BLUE);
            graphics.fillRect(0, 0, width, height);
        } finally {
            graphics.dispose();
        }
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, format, output);
        return output.toByteArray();
    }

    private byte[] encodeBinaryPng(int width, int height) throws IOException {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_BINARY);
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }

    private byte[] paddedPng(int exactBytes) throws IOException {
        byte[] base = encodeImage("png", 1, 1);
        int iendLength = 12;
        int chunkOverhead = 12;
        int dataLength = exactBytes - base.length - chunkOverhead;
        byte[] chunkData = new byte[dataLength];
        chunkData[0] = 'p';
        chunkData[1] = '\0';
        var output = new ByteArrayOutputStream(exactBytes);
        output.write(base, 0, base.length - iendLength);
        var dataOut = new DataOutputStream(output);
        dataOut.writeInt(dataLength);
        byte[] type = "tEXt".getBytes(StandardCharsets.US_ASCII);
        dataOut.write(type);
        dataOut.write(chunkData);
        var crc = new CRC32();
        crc.update(type);
        crc.update(chunkData);
        dataOut.writeInt((int) crc.getValue());
        output.write(base, base.length - iendLength, iendLength);
        return output.toByteArray();
    }
}
