package com.clusterjam.catalog.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import com.clusterjam.catalog.application.inventory.InventoryFailure;
import com.clusterjam.catalog.application.inventory.InventoryFailure.Reason;
import com.clusterjam.catalog.application.inventory.InventoryModels.Adjustment;
import com.clusterjam.catalog.application.inventory.InventoryModels.Movement;
import com.clusterjam.catalog.application.inventory.InventoryModels.Result;
import com.clusterjam.catalog.application.inventory.InventoryService;
import com.clusterjam.catalog.application.ports.InventoryStore;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

@Tag("unit")
class InventoryServiceUnitTest {
    @ParameterizedTest
    @ValueSource(ints = {-1_000_000, -1, 1, 1_000_000})
    void acceptsValidBoundaryDelta(int validDelta) {
        UUID actor = UUID.randomUUID();
        UUID variant = UUID.randomUUID();
        InventoryStore store = mock(InventoryStore.class);
        when(store.adjust(any(), any(), any(), any())).thenAnswer(invocation -> {
            Adjustment adj = invocation.getArgument(3);
            return new Result(new Movement(UUID.randomUUID(), variant, "AJUSTE", adj.quantityDelta(),
                adj.reason(), actor, 0, adj.quantityDelta(), 0, 0, 1, Instant.now()), false);
        });
        var service = new InventoryService(store);

        Result result = service.adjust(actor, UUID.randomUUID(), variant, validDelta, "Conteo");

        assertEquals(validDelta, result.movement().quantityDelta());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1_000_001, 1_000_001})
    void rejectsZeroOrOutOfRangeDeltaWithoutCallingStore(int invalidDelta) {
        InventoryStore store = mock(InventoryStore.class);
        var service = new InventoryService(store);

        InventoryFailure failure = assertThrows(InventoryFailure.class,
            () -> service.adjust(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                invalidDelta, "Conteo válido"));

        assertEquals(Reason.INVALID, failure.reason());
        verifyNoInteractions(store);
    }

    @ParameterizedTest
    @MethodSource("invalidReasons")
    void rejectsInvalidReasonWithoutCallingStore(String invalidReason) {
        InventoryStore store = mock(InventoryStore.class);
        var service = new InventoryService(store);

        InventoryFailure failure = assertThrows(InventoryFailure.class,
            () -> service.adjust(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 5, invalidReason));

        assertEquals(Reason.INVALID, failure.reason());
        verifyNoInteractions(store);
    }

    @Test
    void acceptsReasonAtExact200CharacterLimit() {
        InventoryStore store = mock(InventoryStore.class);
        when(store.adjust(any(), any(), any(), any())).thenReturn(new Result(null, false));
        var service = new InventoryService(store);
        UUID actor = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        UUID variant = UUID.randomUUID();
        String exact200 = "x".repeat(200);

        service.adjust(actor, key, variant, 10, exact200);

        ArgumentCaptor<String> hashCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Adjustment> adjCaptor = ArgumentCaptor.forClass(Adjustment.class);
        verify(store).adjust(eq(actor), eq(key), hashCaptor.capture(), adjCaptor.capture());
        assertEquals(64, hashCaptor.getValue().length());
        assertEquals(exact200, adjCaptor.getValue().reason());
    }

    @Test
    void stripsReasonWhitespaceAndProducesSameSha256HashForCanonicalReplay() {
        InventoryStore store = mock(InventoryStore.class);
        when(store.adjust(any(), any(), any(), any())).thenReturn(new Result(null, false));
        var service = new InventoryService(store);
        UUID actor = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        UUID variant = UUID.randomUUID();

        service.adjust(actor, key, variant, 10, "  Conteo físico  ");
        service.adjust(actor, key, variant, 10, "Conteo físico");

        ArgumentCaptor<String> hashCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Adjustment> adjCaptor = ArgumentCaptor.forClass(Adjustment.class);
        verify(store, times(2)).adjust(eq(actor), eq(key), hashCaptor.capture(), adjCaptor.capture());
        List<String> hashes = hashCaptor.getAllValues();
        assertEquals(hashes.get(0), hashes.get(1));
        assertEquals("Conteo físico", adjCaptor.getAllValues().get(0).reason());
    }

    private static Stream<String> invalidReasons() {
        return Stream.of(null, "", "   ", "a".repeat(201), "Linea\ncon salto",
            "Texto\u0000nulo", "Formato\u200Boculto");
    }
}
