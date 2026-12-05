package com.clusterjam.catalog.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.clusterjam.catalog.application.photos.CatalogPhotos.Photo;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Side;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Slot;
import com.clusterjam.catalog.application.photos.PhotoCleanup;
import com.clusterjam.catalog.application.photos.PhotoFailure;
import com.clusterjam.catalog.application.photos.PhotoFailure.Reason;
import com.clusterjam.catalog.application.photos.PhotoService;
import com.clusterjam.catalog.application.ports.PhotoStorage;
import com.clusterjam.catalog.application.products.CatalogProducts.Status;
import com.clusterjam.catalog.support.CatalogFixtures;
import com.clusterjam.catalog.support.CatalogTestContainers;
import com.clusterjam.catalog.support.InMemoryPhotoStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.web.server.ResponseStatusException;

@Tag("integration")
@SpringBootTest(properties = {
    "catalog.messaging.enabled=false",
    "catalog.outbox.enabled=false",
    "catalog.reservations.expiration-enabled=false",
    "catalog.photos.cleanup-delay-ms=3600000"
})
class PhotoPersistenceIntegrationTest {
    private static final UUID ACTOR = UUID.fromString("33333333-3333-4333-8333-333333333333");

    @TestBean(methodName = "inMemoryStorage", enforceOverride = true)
    private PhotoStorage photoStorage;

    @Autowired
    private PhotoService photos;

    @Autowired
    private PhotoCleanup cleanup;

    static PhotoStorage inMemoryStorage() {
        return new InMemoryPhotoStorage();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        CatalogTestContainers.registerPostgres(registry);
    }

    @BeforeEach
    void resetState() {
        CatalogTestContainers.resetDatabase();
        ((InMemoryPhotoStorage) photoStorage).clear();
    }

    @Test
    void createsPhotoWithIfNoneMatchStarPersistingMetadataAuditAndRemovingPrepTask() {
        var fixture = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.DRAFT, Status.DRAFT, 19900L, 0, 0);
        var slot = new Slot(fixture.productId(), 1, Side.FRONT);
        byte[] png = CatalogFixtures.imageBytes("png", 64, 64);

        Photo created = photos.replace(ACTOR, slot, null, true, png);

        assertTrue(created.active());
        assertEquals(0, created.version());
        assertEquals(2, ((InMemoryPhotoStorage) photoStorage).size());
        assertEquals(0, CatalogTestContainers.adminJdbc().queryForObject(
            "SELECT count(*) FROM app.foto_limpieza", Integer.class));
        assertEquals(1, CatalogTestContainers.adminJdbc().queryForObject(
            "SELECT count(*) FROM app.auditoria_local WHERE accion = 'PHOTO_REPLACE' AND recurso_id = ?",
            Integer.class, created.id()));
    }

    @Test
    void rejectsDuplicateCreationWithIfNoneMatchStarAsPreconditionFailed() {
        var fixture = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.DRAFT, Status.DRAFT, 19900L, 0, 0);
        var slot = new Slot(fixture.productId(), 1, Side.FRONT);
        byte[] png = CatalogFixtures.imageBytes("png", 64, 64);
        photos.replace(ACTOR, slot, null, true, png);

        ResponseStatusException duplicate = assertThrows(ResponseStatusException.class,
            () -> photos.replace(ACTOR, slot, null, true, png));

        assertEquals(HttpStatus.PRECONDITION_FAILED, duplicate.getStatusCode());
    }

    @Test
    void serializesConcurrentReplacementsWithSameEtagLeavingOneWinner() throws Exception {
        var fixture = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.DRAFT, Status.DRAFT, 19900L, 0, 0);
        var slot = new Slot(fixture.productId(), 1, Side.FRONT);
        byte[] png = CatalogFixtures.imageBytes("png", 64, 64);
        Photo initial = photos.replace(ACTOR, slot, null, true, png);
        var barrier = new CountDownLatch(1);

        CompletableFuture<Integer> left = CompletableFuture.supplyAsync(
            () -> attemptReplace(barrier, slot, initial.etag(), png));
        CompletableFuture<Integer> right = CompletableFuture.supplyAsync(
            () -> attemptReplace(barrier, slot, initial.etag(), png));
        barrier.countDown();
        List<Integer> outcomes = List.of(left.get(10, TimeUnit.SECONDS), right.get(10, TimeUnit.SECONDS))
            .stream().sorted().toList();

        assertEquals(List.of(200, 412), outcomes);
        assertEquals(1, photos.get(slot).version());
    }

    @Test
    void keepsPreviousPhotoIntactWhenThumbnailUploadFailsMidReplacement() {
        var fixture = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.DRAFT, Status.DRAFT, 19900L, 0, 0);
        var slot = new Slot(fixture.productId(), 1, Side.BACK);
        Photo original = photos.replace(ACTOR, slot, null, true, CatalogFixtures.imageBytes("jpeg", 40, 40));
        var storage = (InMemoryPhotoStorage) photoStorage;
        storage.setFailOnThumbnail(true);

        PhotoFailure failure = assertThrows(PhotoFailure.class,
            () -> photos.replace(ACTOR, slot, original.etag(), false, CatalogFixtures.imageBytes("png", 40, 40)));
        storage.setFailOnThumbnail(false);

        assertEquals(Reason.STORAGE_UNAVAILABLE, failure.reason());
        Photo current = photos.get(slot);
        assertEquals(original.etag(), current.etag());
        assertEquals(original.original(), current.original());
        assertTrue(storage.contains(original.bucket(), original.original()));
    }

    @Test
    void retiresPhotoMarkingInactiveRecordingAuditAndDeferringCleanup() {
        var fixture = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.DRAFT, Status.DRAFT, 19900L, 0, 0);
        var slot = new Slot(fixture.productId(), 1, Side.FRONT);
        Photo created = photos.replace(ACTOR, slot, null, true, CatalogFixtures.imageBytes("png", 32, 32));
        var storage = (InMemoryPhotoStorage) photoStorage;

        Photo retired = photos.retire(ACTOR, slot, created.etag());

        assertFalse(retired.active());
        assertTrue(cleanup.due().isEmpty());
        assertTrue(storage.contains(created.bucket(), created.original()));
        assertEquals(1, CatalogTestContainers.adminJdbc().queryForObject(
            "SELECT count(*) FROM app.foto_limpieza", Integer.class));
        assertEquals(1, CatalogTestContainers.adminJdbc().queryForObject(
            "SELECT count(*) FROM app.auditoria_local WHERE accion = 'PHOTO_RETIRE' AND recurso_id = ?",
            Integer.class, retired.id()));
    }

    @Test
    void deletesRetiredObjectsOnceCleanupWindowExpires() {
        var fixture = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.DRAFT, Status.DRAFT, 19900L, 0, 0);
        var slot = new Slot(fixture.productId(), 1, Side.FRONT);
        Photo created = photos.replace(ACTOR, slot, null, true, CatalogFixtures.imageBytes("png", 32, 32));
        photos.retire(ACTOR, slot, created.etag());
        CatalogTestContainers.adminJdbc().update(
            "UPDATE app.foto_limpieza SET limpiar_despues = ?",
            Timestamp.from(Instant.now().minusSeconds(5)));
        var storage = (InMemoryPhotoStorage) photoStorage;

        List<UUID> dueTasks = cleanup.due();
        dueTasks.forEach(cleanup::clean);

        assertEquals(1, dueTasks.size());
        assertFalse(storage.contains(created.bucket(), created.original()));
        assertFalse(storage.contains(created.bucket(), created.thumbnail()));
        assertEquals(0, CatalogTestContainers.adminJdbc().queryForObject(
            "SELECT count(*) FROM app.foto_limpieza", Integer.class));
    }

    private int attemptReplace(CountDownLatch barrier, Slot slot, String etag, byte[] png) {
        try {
            barrier.await();
            photos.replace(ACTOR, slot, etag, false, png);
            return 200;
        } catch (ResponseStatusException status) {
            return status.getStatusCode().value();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }
}
