package com.clusterjam.catalog.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;

import com.clusterjam.catalog.application.products.CatalogProductException;
import com.clusterjam.catalog.application.products.CatalogProductException.Reason;
import com.clusterjam.catalog.application.products.CatalogProductService;
import com.clusterjam.catalog.application.products.CatalogProducts.NewVariant;
import com.clusterjam.catalog.application.products.CatalogProducts.Product;
import com.clusterjam.catalog.application.products.CatalogProducts.ProductFields;
import com.clusterjam.catalog.application.products.CatalogProducts.Status;
import com.clusterjam.catalog.application.products.CatalogProducts.Variant;
import com.clusterjam.catalog.support.CatalogTestContainers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@Tag("integration")
@SpringBootTest(properties = {
    "catalog.messaging.enabled=false",
    "catalog.outbox.enabled=false",
    "catalog.reservations.expiration-enabled=false",
    "catalog.photos.cleanup-delay-ms=3600000"
})
class CatalogProductPersistenceIntegrationTest {
    private static final UUID ACTOR = UUID.fromString("11111111-1111-4111-8111-111111111111");

    @Autowired
    private CatalogProductService service;

    @Autowired
    private JdbcOperations appJdbc;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        CatalogTestContainers.registerPostgres(registry);
    }

    @BeforeEach
    void cleanDatabase() {
        CatalogTestContainers.resetDatabase();
    }

    @Test
    void creatingVariantAtomicallyInitializesZeroInventoryAndAuditRow() {
        Product product = service.createProduct(ACTOR, new ProductFields(1, "Playera Clásica", "Algodón"));

        Variant variant = service.createVariant(ACTOR, product.id(), new NewVariant(2, 1, "PLY-M-NEG", 24900L));

        var inventory = appJdbc.queryForMap(
            "SELECT stock_fisico, stock_reservado, version FROM app.inventario WHERE variante_id = ?",
            variant.id());
        assertEquals(0, ((Number) inventory.get("stock_fisico")).intValue());
        assertEquals(0, ((Number) inventory.get("stock_reservado")).intValue());
        assertEquals(0, ((Number) inventory.get("version")).intValue());

        Integer auditCount = CatalogTestContainers.adminJdbc().queryForObject(
            "SELECT count(*) FROM app.auditoria_local WHERE recurso = 'VARIANT' AND recurso_id = ?",
            Integer.class, variant.id());
        assertEquals(1, auditCount);
        assertNotNull(variant.id());
    }

    @Test
    void rejectsDuplicateSkuAcrossProductsWithDuplicateReason() {
        Product first = service.createProduct(ACTOR, new ProductFields(1, "Playera A", null));
        Product second = service.createProduct(ACTOR, new ProductFields(1, "Playera B", null));
        service.createVariant(ACTOR, first.id(), new NewVariant(1, 1, "SKU-UNICO-1", 19900L));

        CatalogProductException failure = assertThrows(CatalogProductException.class,
            () -> service.createVariant(ACTOR, second.id(), new NewVariant(2, 2, "SKU-UNICO-1", 19900L)));

        assertEquals(Reason.DUPLICATE, failure.reason());
    }

    @Test
    void rejectsDuplicateProductSizeColorCombinationWithDuplicateReason() {
        Product product = service.createProduct(ACTOR, new ProductFields(1, "Playera A", null));
        service.createVariant(ACTOR, product.id(), new NewVariant(1, 1, "SKU-UNICO-1", 19900L));

        CatalogProductException failure = assertThrows(CatalogProductException.class,
            () -> service.createVariant(ACTOR, product.id(), new NewVariant(1, 1, "SKU-UNICO-2", 19900L)));

        assertEquals(Reason.DUPLICATE, failure.reason());
    }

    @Test
    void mapsForeignKeyViolationToInvalidReference() {
        var invalidTypeFields = new ProductFields(999, "Tipo inexistente", null);

        CatalogProductException failure = assertThrows(CatalogProductException.class,
            () -> service.createProduct(ACTOR, invalidTypeFields));

        assertEquals(Reason.INVALID_REFERENCE, failure.reason());
    }

    @Test
    void rejectsStaleOptimisticVersionWhenEditingProduct() {
        Product created = service.createProduct(ACTOR, new ProductFields(1, "Sudadera", null));
        service.editProduct(ACTOR, created.id(), created.version(),
            new ProductFields(1, "Sudadera Editada", null), Status.PUBLISHED);

        CatalogProductException failure = assertThrows(CatalogProductException.class,
            () -> service.editProduct(ACTOR, created.id(), 0,
                new ProductFields(1, "Sudadera Vieja", null), Status.RETIRED));

        assertEquals(Reason.STALE, failure.reason());
    }

    @Test
    void rejectsStaleOptimisticVersionWhenEditingVariant() {
        Product created = service.createProduct(ACTOR, new ProductFields(1, "Sudadera", null));
        Variant variant = service.createVariant(ACTOR, created.id(), new NewVariant(2, 1, "SUD-M-NEG", 49900L));
        service.editVariant(ACTOR, created.id(), variant.id(), variant.version(), 52900L, Status.PUBLISHED);

        CatalogProductException failure = assertThrows(CatalogProductException.class,
            () -> service.editVariant(ACTOR, created.id(), variant.id(), 0, 50000L, Status.RETIRED));

        assertEquals(Reason.STALE, failure.reason());
    }
}
