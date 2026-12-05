package com.clusterjam.catalog.application.photos;

import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

public final class CatalogPhotos {

    public static final int MAX_FILE_BYTES = 10_000_000;
    public static final int SIGNED_LINK_TTL_SECONDS = 60;

    private static final String PNG_EXTENSION = ".png";
    private static final String THUMBNAIL_SUFFIX = "-thumb.png";

    private CatalogPhotos() {
    }

    public enum Side {
        FRONT, BACK
    }

    public record Slot(UUID productId, int colorId, Side side) {
    }

    public record Photo(
        UUID id, Slot slot, String bucket, String original, String thumbnail, boolean active, int version
    ) {
        public String etag() {
            return "\"photo-" + id + "-" + version + "\"";
        }
    }

    public record Objects(UUID id, String bucket, String original, String thumbnail) {

        public static Objects fresh(String bucket) {
            UUID id = UUID.randomUUID();
            return new Objects(id, bucket, id + PNG_EXTENSION, id + THUMBNAIL_SUFFIX);
        }
    }

    public record Pixels(byte[] original, byte[] thumbnail) {

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Pixels that)) {
                return false;
            }
            return Arrays.equals(original, that.original) && Arrays.equals(thumbnail, that.thumbnail);
        }

        @Override
        public int hashCode() {
            return 31 * Arrays.hashCode(original) + Arrays.hashCode(thumbnail);
        }

        @Override
        public String toString() {
            int originalBytes = original == null ? 0 : original.length;
            int thumbnailBytes = thumbnail == null ? 0 : thumbnail.length;
            return "Pixels[original=" + originalBytes + "B, thumbnail=" + thumbnailBytes + "B]";
        }
    }

    public record Links(String imageUrl, String thumbnailUrl, Instant expiresAt) {
    }
}
