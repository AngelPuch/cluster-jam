package com.clusterjam.catalog.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;

import com.clusterjam.catalog.application.ports.CatalogProductStore;
import com.clusterjam.catalog.application.products.CatalogProductException;
import com.clusterjam.catalog.application.products.CatalogProductException.Reason;
import com.clusterjam.catalog.application.products.CatalogProductService;
import com.clusterjam.catalog.application.products.CatalogProducts.Change;
import com.clusterjam.catalog.application.products.CatalogProducts.Product;
import com.clusterjam.catalog.application.products.CatalogProducts.ProductFields;
import com.clusterjam.catalog.application.products.CatalogProducts.Status;
import com.clusterjam.catalog.application.products.CatalogProducts.Variant;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

@Tag("unit")
class CatalogProductServiceUnitTest {
    @Test
    void rejectsStaleVersionOnProductEditWithoutUpdating() {
        CatalogProductStore store = mock(CatalogProductStore.class);
        UUID productId = UUID.randomUUID();
        when(store.product(productId)).thenReturn(
            Optional.of(new Product(productId, 1, "Playera", null, Status.DRAFT, 2)));
        var service = new CatalogProductService(store);

        CatalogProductException error = assertThrows(CatalogProductException.class,
            () -> service.editProduct(UUID.randomUUID(), productId, 1,
                new ProductFields(1, "Playera", null), Status.PUBLISHED));

        assertEquals(Reason.STALE, error.reason());
        verify(store, never()).updateProduct(any(), any(), any());
    }

    @Test
    void rejectsProductTransitionFromPublishedBackToDraft() {
        CatalogProductStore store = mock(CatalogProductStore.class);
        UUID productId = UUID.randomUUID();
        when(store.product(productId)).thenReturn(
            Optional.of(new Product(productId, 1, "Playera", null, Status.PUBLISHED, 1)));
        var service = new CatalogProductService(store);

        CatalogProductException error = assertThrows(CatalogProductException.class,
            () -> service.editProduct(UUID.randomUUID(), productId, 1,
                new ProductFields(1, "Playera", null), Status.DRAFT));

        assertEquals(Reason.INVALID_TRANSITION, error.reason());
        verify(store, never()).updateProduct(any(), any(), any());
    }

    @Test
    void rejectsVariantTransitionFromRetiredBackToDraft() {
        CatalogProductStore store = mock(CatalogProductStore.class);
        UUID productId = UUID.randomUUID();
        UUID variantId = UUID.randomUUID();
        when(store.variant(productId, variantId)).thenReturn(
            Optional.of(new Variant(variantId, productId, 1, 1, "SKU-1", 1000L, Status.RETIRED, 2)));
        var service = new CatalogProductService(store);

        CatalogProductException error = assertThrows(CatalogProductException.class,
            () -> service.editVariant(UUID.randomUUID(), productId, variantId, 2, 1000L, Status.DRAFT));

        assertEquals(Reason.INVALID_TRANSITION, error.reason());
        verify(store, never()).updateVariant(any(), any(), anyLong(), any());
    }

    @Test
    void recordsAuditChangeWithPreviousAndUpdatedValuesOnValidVariantEdit() {
        CatalogProductStore store = mock(CatalogProductStore.class);
        UUID actor = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID variantId = UUID.randomUUID();
        when(store.variant(productId, variantId)).thenReturn(
            Optional.of(new Variant(variantId, productId, 1, 1, "SKU-1", 15000L, Status.DRAFT, 0)));
        when(store.updateVariant(productId, variantId, 19900L, Status.PUBLISHED)).thenReturn(
            new Variant(variantId, productId, 1, 1, "SKU-1", 19900L, Status.PUBLISHED, 1));
        var service = new CatalogProductService(store);

        Variant updated = service.editVariant(actor, productId, variantId, 0, 19900L, Status.PUBLISHED);

        assertEquals(Status.PUBLISHED, updated.status());
        assertEquals(19900L, updated.basePriceCents());
        ArgumentCaptor<Change> changeCaptor = ArgumentCaptor.forClass(Change.class);
        verify(store).record(changeCaptor.capture());
        assertEquals(Status.DRAFT, changeCaptor.getValue().previousStatus());
        assertEquals(Status.PUBLISHED, changeCaptor.getValue().status());
        assertEquals(15000L, changeCaptor.getValue().previousPrice());
        assertEquals(19900L, changeCaptor.getValue().price());
        assertEquals(1, changeCaptor.getValue().version());
    }
}
