package com.clusterjam.catalog.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.clusterjam.catalog.application.photos.CatalogPhotos;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Links;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Objects;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Photo;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Pixels;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Side;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Slot;
import com.clusterjam.catalog.application.photos.PhotoFailure;
import com.clusterjam.catalog.application.photos.PhotoFailure.Reason;
import com.clusterjam.catalog.application.photos.PhotoService;
import com.clusterjam.catalog.application.photos.PhotoTransactions;
import com.clusterjam.catalog.application.ports.PhotoImages;
import com.clusterjam.catalog.application.ports.PhotoStorage;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Tag("unit")
class PhotoServiceUnitTest {
    @Test
    void rejectsThirdConcurrentUploadWithBusyAndReleasesPermitsAfterCompletion() throws Exception {
        var twoEntered = new CountDownLatch(2);
        var releaseUploads = new CountDownLatch(1);
        PhotoTransactions transactions = mock(PhotoTransactions.class);
        PhotoImages images = bytes -> {
            twoEntered.countDown();
            try {
                releaseUploads.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return new Pixels(new byte[] {1}, new byte[] {2});
        };
        PhotoStorage storage = mock(PhotoStorage.class);
        Slot slot = new Slot(UUID.randomUUID(), 1, Side.FRONT);
        Objects objects = Objects.fresh("catalog-photos");
        Photo expected = new Photo(objects.id(), slot, "catalog-photos",
            objects.original(), objects.thumbnail(), true, 0);
        when(transactions.prepare()).thenReturn(objects);
        when(transactions.replace(any(), any(), any(), anyBoolean(), any(), any())).thenReturn(expected);
        var service = new PhotoService(transactions, images, storage);
        UUID actor = UUID.randomUUID();

        CompletableFuture<Photo> first = CompletableFuture.supplyAsync(
            () -> service.replace(actor, slot, null, true, new byte[] {9}));
        CompletableFuture<Photo> second = CompletableFuture.supplyAsync(
            () -> service.replace(actor, slot, null, true, new byte[] {9}));
        assertTrue(twoEntered.await(5, TimeUnit.SECONDS));

        PhotoFailure busy = assertThrows(PhotoFailure.class,
            () -> service.replace(actor, slot, null, true, new byte[] {9}));
        releaseUploads.countDown();
        first.get(5, TimeUnit.SECONDS);
        second.get(5, TimeUnit.SECONDS);
        Photo afterRelease = service.replace(actor, slot, null, true, new byte[] {9});

        assertEquals(Reason.BUSY, busy.reason());
        assertEquals(expected, afterRelease);
    }

    @Test
    void issuesSignedLinksWithSixtySecondTtlForActivePhoto() {
        PhotoTransactions transactions = mock(PhotoTransactions.class);
        PhotoImages images = mock(PhotoImages.class);
        PhotoStorage storage = mock(PhotoStorage.class);
        Slot slot = new Slot(UUID.randomUUID(), 2, Side.BACK);
        Photo active = new Photo(UUID.randomUUID(), slot, "catalog-photos", "orig.png", "orig-thumb.png", true, 1);
        when(transactions.get(slot)).thenReturn(active);
        when(storage.sign("catalog-photos", "orig.png", 60)).thenReturn("https://storage.invalid/orig");
        when(storage.sign("catalog-photos", "orig-thumb.png", 60)).thenReturn("https://storage.invalid/thumb");
        var service = new PhotoService(transactions, images, storage);

        Instant before = Instant.now();
        Links links = service.links(slot);

        assertEquals("https://storage.invalid/orig", links.imageUrl());
        assertEquals("https://storage.invalid/thumb", links.thumbnailUrl());
        long ttlSeconds = Duration.between(before, links.expiresAt()).getSeconds();
        assertTrue(ttlSeconds >= CatalogPhotos.SIGNED_LINK_TTL_SECONDS - 1
            && ttlSeconds <= CatalogPhotos.SIGNED_LINK_TTL_SECONDS + 2);
    }

    @Test
    void throwsNotFoundWhenIssuingLinksForRetiredPhoto() {
        PhotoTransactions transactions = mock(PhotoTransactions.class);
        PhotoStorage storage = mock(PhotoStorage.class);
        Slot slot = new Slot(UUID.randomUUID(), 1, Side.FRONT);
        Photo retired = new Photo(UUID.randomUUID(), slot, "catalog-photos", "orig.png", "orig-thumb.png", false, 2);
        when(transactions.get(slot)).thenReturn(retired);
        when(storage.sign(anyString(), anyString(), anyInt())).thenThrow(new AssertionError("must not sign"));
        var service = new PhotoService(transactions, mock(PhotoImages.class), storage);

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> service.links(slot));

        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
    }
}
