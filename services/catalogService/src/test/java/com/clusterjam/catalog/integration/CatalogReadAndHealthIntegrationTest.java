package com.clusterjam.catalog.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;

import com.clusterjam.catalog.application.photos.CatalogPhotos.Side;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Slot;
import com.clusterjam.catalog.application.ports.ReadinessProbe;
import com.clusterjam.catalog.application.products.CatalogProducts.Status;
import com.clusterjam.catalog.application.reads.CatalogReadModels.Card;
import com.clusterjam.catalog.application.reads.CatalogReadModels.Compatibility;
import com.clusterjam.catalog.application.reads.CatalogReadModels.Detail;
import com.clusterjam.catalog.application.reads.CatalogReadModels.Filter;
import com.clusterjam.catalog.application.reads.CatalogReadModels.Page;
import com.clusterjam.catalog.application.reads.CatalogReadModels.ProductSize;
import com.clusterjam.catalog.application.reads.CatalogReadService;
import com.clusterjam.catalog.support.CatalogFixtures;
import com.clusterjam.catalog.support.CatalogTestContainers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;

@Tag("integration")
@SpringBootTest(properties = {
    "catalog.messaging.enabled=false",
    "catalog.outbox.enabled=false",
    "catalog.reservations.expiration-enabled=false",
    "catalog.photos.cleanup-delay-ms=3600000"
})
class CatalogReadAndHealthIntegrationTest {
    @Autowired
    private CatalogReadService reads;

    @Autowired
    private ReadinessProbe readinessProbe;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        CatalogTestContainers.registerPostgres(registry);
    }

    @BeforeEach
    void cleanDatabase() {
        CatalogTestContainers.resetDatabase();
    }

    @Test
    void searchesPublishedProductsMatchingAllFiltersOnSingleVariant() {
        var jdbc = CatalogTestContainers.adminJdbc();
        var matching = CatalogFixtures.insertVariant(jdbc, 1, 2, 1, "Playera Urbana Alpha",
            Status.PUBLISHED, Status.PUBLISHED, 25000L, 4, 1);
        CatalogFixtures.insertVariant(jdbc, 1, 2, 1, "Playera Urbana Borrador",
            Status.PUBLISHED, Status.DRAFT, 25000L, 10, 0);
        var split = CatalogFixtures.insertVariant(jdbc, 1, 2, 1, "Playera Urbana Split",
            Status.PUBLISHED, Status.PUBLISHED, 10000L, 5, 0);
        CatalogFixtures.insertAdditionalVariant(jdbc, split.productId(), 3, 2, Status.PUBLISHED, 25000L, 5, 0);
        var filter = new Filter("urbana", 1, 2, 1, 20000L, 30000L);

        Page<Card> result = reads.search(filter, 10, null);

        assertEquals(1, result.items().size());
        assertEquals(matching.productId(), result.items().getFirst().id());
        assertTrue(result.items().getFirst().available());
        assertNull(result.nextCursor());
    }

    @Test
    void paginatesSearchResultsWithSignedCursor() {
        var jdbc = CatalogTestContainers.adminJdbc();
        var first = CatalogFixtures.insertVariant(jdbc, 1, 2, 1, "Playera Urbana Alpha",
            Status.PUBLISHED, Status.PUBLISHED, 25000L, 4, 1);
        var second = CatalogFixtures.insertVariant(jdbc, 1, 2, 1, "Playera Urbana Beta",
            Status.PUBLISHED, Status.PUBLISHED, 28000L, 0, 0);
        var filter = new Filter("urbana", 1, 2, 1, 20000L, 30000L);

        Page<Card> firstPage = reads.search(filter, 1, null);
        Page<Card> secondPage = reads.search(filter, 1, firstPage.nextCursor());

        assertEquals(1, firstPage.items().size());
        assertNotNull(firstPage.nextCursor());
        assertEquals(1, secondPage.items().size());
        assertNull(secondPage.nextCursor());
        List<UUID> foundIds = List.of(firstPage.items().getFirst().id(), secondPage.items().getFirst().id());
        assertTrue(foundIds.containsAll(List.of(first.productId(), second.productId())));
    }

    @Test
    void rejectsSignedCursorReusedWithDifferentFilter() {
        var jdbc = CatalogTestContainers.adminJdbc();
        CatalogFixtures.insertVariant(jdbc, 1, 2, 1, "Playera Urbana Alpha",
            Status.PUBLISHED, Status.PUBLISHED, 25000L, 4, 1);
        CatalogFixtures.insertVariant(jdbc, 1, 2, 1, "Playera Urbana Beta",
            Status.PUBLISHED, Status.PUBLISHED, 28000L, 2, 0);
        var originalFilter = new Filter("urbana", 1, 2, 1, 20000L, 30000L);
        String cursor = reads.search(originalFilter, 1, null).nextCursor();
        var alteredFilter = new Filter("otra", 1, 2, 1, 20000L, 30000L);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
            () -> reads.search(alteredFilter, 1, cursor));

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, error.getStatusCode());
    }

    @Test
    void returnsPublishedProductDetailWithAvailableQuantityAndActivePhotos() {
        var jdbc = CatalogTestContainers.adminJdbc();
        var active = CatalogFixtures.insertVariant(jdbc, 1, 2, 1, "Playera Activa",
            Status.PUBLISHED, Status.PUBLISHED, 22000L, 7, 2);
        jdbc.update("""
            INSERT INTO app.foto_producto(id, producto_id, color_id, cara, bucket, objeto_clave,
                                          miniatura_objeto_clave, activo)
            VALUES (?, ?, 1, 'FRENTE', 'catalog-photos', 'a.png', 'a-thumb.png', true)
            """, UUID.randomUUID(), active.productId());

        Detail detail = reads.detail(active.productId(), 10, null);

        assertEquals(1, detail.variants().items().size());
        assertEquals(5, detail.variants().items().getFirst().availableQuantity());
        assertEquals(1, detail.photos().size());
    }

    @Test
    void returnsPublishedVariantCompatibilityWithCommerceData() {
        var active = CatalogFixtures.insertVariant(CatalogTestContainers.adminJdbc(), 1, 2, 1, "Playera Activa",
            Status.PUBLISHED, Status.PUBLISHED, 22000L, 7, 2);

        Compatibility compat = reads.compatibility(active.variantId());
        ProductSize productSize = reads.productSize(active.productId(), 2);

        assertTrue(compat.published());
        assertEquals(5, compat.commerce().availableQuantity());
        assertEquals(22000L, compat.commerce().basePriceCents());
        assertTrue(productSize.compatible());
    }

    @Test
    void returnsRetiredVariantCompatibilityAsNotPublished() {
        var retired = CatalogFixtures.insertVariant(CatalogTestContainers.adminJdbc(), 1, 3, 2, "Playera Retirada",
            Status.PUBLISHED, Status.RETIRED, 22000L, 4, 0);

        Compatibility compat = reads.compatibility(retired.variantId());

        assertFalse(compat.published());
        assertEquals(Status.RETIRED, compat.variantStatus());
    }

    @Test
    void rejectsPhotoLinksForRetiredVariantWithNotFound() {
        var retired = CatalogFixtures.insertVariant(CatalogTestContainers.adminJdbc(), 1, 3, 2, "Playera Retirada",
            Status.PUBLISHED, Status.RETIRED, 22000L, 4, 0);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
            () -> reads.links(new Slot(retired.productId(), 2, Side.FRONT)));

        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
    }

    @Test
    void reportsPostgresReadinessTrueAfterV1ThroughV3Migrations() {
        boolean ready = readinessProbe.isAvailable();

        assertTrue(ready);
    }

    @Test
    void loadsSeededCatalogReferencesFromMigrations() {
        var references = reads.references();

        assertFalse(references.types().isEmpty());
        assertFalse(references.sizes().isEmpty());
        assertFalse(references.colors().isEmpty());
    }
}
