package com.clusterjam.catalog.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import com.clusterjam.catalog.application.reservations.InvalidReservationMessage;
import com.clusterjam.catalog.application.reservations.ReservationMessages;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConfirmCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConfirmData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConsumeCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConsumeData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReleaseCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReleaseData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReserveCommand;
import com.clusterjam.catalog.interfaces.messaging.ReservationMessageReader;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Tag("unit")
class ReservationMessageReaderUnitTest {
    private static ValidatorFactory validatorFactory;
    private static JsonMapper json;
    private static ReservationMessageReader reader;

    @BeforeAll
    static void setUp() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();
        reader = new ReservationMessageReader(json, validatorFactory.getValidator());
    }

    @AfterAll
    static void tearDown() {
        validatorFactory.close();
    }

    @Test
    void parsesReserveCommandAtMinimumQuantityAndPriceBoundary() {
        byte[] payload = reserveJson(ReservationMessages.RESERVE, "2026-11-25T18:00:00.123456Z", 1, 1L);

        ReserveCommand command = reader.read(payload, ReservationMessages.RESERVE);

        assertEquals(Instant.parse("2026-11-25T18:00:00.123456Z"), command.occurredAt());
        assertEquals(1, command.data().lines().getFirst().quantity());
        assertEquals(1L, command.data().lines().getFirst().expectedBasePriceCents());
    }

    @Test
    void parsesReserveCommandAtMaximumBasePriceBoundary() {
        byte[] payload = reserveJson(ReservationMessages.RESERVE, "2026-11-25T18:00:00Z", 5, 10_000_000L);

        ReserveCommand command = reader.read(payload, ReservationMessages.RESERVE);

        assertEquals(10_000_000L, command.data().lines().getFirst().expectedBasePriceCents());
    }

    @Test
    void parsesValidConfirmCommand() {
        var expected = new ConfirmCommand(UUID.randomUUID(), ReservationMessages.CONFIRM, UUID.randomUUID(),
            Instant.now(), new ConfirmData(UUID.randomUUID(), UUID.randomUUID()));
        byte[] payload = json.writeValueAsBytes(expected);

        var parsed = reader.readCommand(payload, ReservationMessages.CONFIRM);

        assertEquals(expected, parsed);
    }

    @Test
    void parsesValidReleaseCommandAt200CharReasonLimit() {
        var expected = new ReleaseCommand(UUID.randomUUID(), ReservationMessages.RELEASE, UUID.randomUUID(),
            Instant.now(), new ReleaseData(UUID.randomUUID(), "r".repeat(200)));
        byte[] payload = json.writeValueAsBytes(expected);

        var parsed = reader.readCommand(payload, ReservationMessages.RELEASE);

        assertEquals(expected, parsed);
    }

    @Test
    void parsesValidConsumeCommand() {
        var expected = new ConsumeCommand(UUID.randomUUID(), ReservationMessages.CONSUME, UUID.randomUUID(),
            Instant.now(), new ConsumeData(UUID.randomUUID()));
        byte[] payload = json.writeValueAsBytes(expected);

        var parsed = reader.readCommand(payload, ReservationMessages.CONSUME);

        assertEquals(expected, parsed);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void rejectsNonPositiveQuantity(int invalidQuantity) {
        byte[] payload = reserveJson(ReservationMessages.RESERVE, "2026-11-25T18:00:00Z", invalidQuantity, 100L);

        assertThrows(InvalidReservationMessage.class, () -> reader.readCommand(payload, ReservationMessages.RESERVE));
    }

    @ParameterizedTest
    @ValueSource(longs = {0L, 10_000_001L})
    void rejectsOutOfBoundsBasePrice(long invalidPrice) {
        byte[] payload = reserveJson(ReservationMessages.RESERVE, "2026-11-25T18:00:00Z", 1, invalidPrice);

        assertThrows(InvalidReservationMessage.class, () -> reader.readCommand(payload, ReservationMessages.RESERVE));
    }

    @Test
    void rejectsDuplicateVariantIdsInReserveLines() {
        String variant = UUID.randomUUID().toString();
        byte[] payload = """
            {"messageId":"AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA","type":"cmd.catalog.reserve-stock.v1",
             "orderId":"00000000-0000-4000-8000-000000000001","occurredAt":"2026-11-25T18:00:00Z",
             "data":{"quoteValidUntil":"2026-11-25T18:05:00Z","lines":[
               {"variantId":"%s","quantity":1,"expectedBasePriceCents":1000},
               {"variantId":"%s","quantity":2,"expectedBasePriceCents":1000}
             ]}}
            """.formatted(variant, variant).getBytes(StandardCharsets.UTF_8);

        assertThrows(InvalidReservationMessage.class, () -> reader.readCommand(payload, ReservationMessages.RESERVE));
    }

    @Test
    void rejectsEmptyReserveLines() {
        byte[] payload = """
            {"messageId":"AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA","type":"cmd.catalog.reserve-stock.v1",
             "orderId":"00000000-0000-4000-8000-000000000001","occurredAt":"2026-11-25T18:00:00Z",
             "data":{"quoteValidUntil":"2026-11-25T18:05:00Z","lines":[]}}
            """.getBytes(StandardCharsets.UTF_8);

        assertThrows(InvalidReservationMessage.class, () -> reader.readCommand(payload, ReservationMessages.RESERVE));
    }

    @Test
    void rejectsUnknownJsonProperty() {
        byte[] payload = """
            {"messageId":"AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA","type":"cmd.catalog.consume-stock.v1",
             "orderId":"00000000-0000-4000-8000-000000000001","occurredAt":"2026-11-25T18:00:00Z",
             "extra":"unexpected","data":{"reservationId":"00000000-0000-4000-8000-000000000004"}}
            """.getBytes(StandardCharsets.UTF_8);

        assertThrows(InvalidReservationMessage.class, () -> reader.readCommand(payload, ReservationMessages.CONSUME));
    }

    @Test
    void rejectsBlankReleaseReason() {
        byte[] payload = json.writeValueAsBytes(new ReleaseCommand(
            UUID.randomUUID(), ReservationMessages.RELEASE, UUID.randomUUID(),
            Instant.now(), new ReleaseData(UUID.randomUUID(), "   ")));

        assertThrows(InvalidReservationMessage.class, () -> reader.readCommand(payload, ReservationMessages.RELEASE));
    }

    @Test
    void rejectsReleaseReasonOver200Characters() {
        byte[] payload = json.writeValueAsBytes(new ReleaseCommand(
            UUID.randomUUID(), ReservationMessages.RELEASE, UUID.randomUUID(),
            Instant.now(), new ReleaseData(UUID.randomUUID(), "r".repeat(201))));

        assertThrows(InvalidReservationMessage.class, () -> reader.readCommand(payload, ReservationMessages.RELEASE));
    }

    @Test
    void rejectsConfirmCommandWithoutPaymentId() {
        byte[] payload = json.writeValueAsBytes(new ConfirmCommand(
            UUID.randomUUID(), ReservationMessages.CONFIRM, UUID.randomUUID(),
            Instant.now(), new ConfirmData(UUID.randomUUID(), null)));

        assertThrows(InvalidReservationMessage.class, () -> reader.readCommand(payload, ReservationMessages.CONFIRM));
    }

    @Test
    void rejectsCommandWhenRoutingKeyDoesNotMatchBodyType() {
        byte[] consumeBody = json.writeValueAsBytes(new ConsumeCommand(
            UUID.randomUUID(), ReservationMessages.CONSUME, UUID.randomUUID(),
            Instant.now(), new ConsumeData(UUID.randomUUID())));

        assertThrows(InvalidReservationMessage.class,
            () -> reader.readCommand(consumeBody, ReservationMessages.CONFIRM));
    }

    @Test
    void rejectsUnknownCommandRoutingKey() {
        byte[] consumeBody = json.writeValueAsBytes(new ConsumeCommand(
            UUID.randomUUID(), ReservationMessages.CONSUME, UUID.randomUUID(),
            Instant.now(), new ConsumeData(UUID.randomUUID())));

        assertThrows(InvalidReservationMessage.class,
            () -> reader.readCommand(consumeBody, "cmd.catalog.unknown.v1"));
    }

    @Test
    void rejectsMalformedJsonPayload() {
        byte[] payload = "not-json".getBytes(StandardCharsets.UTF_8);

        assertThrows(InvalidReservationMessage.class, () -> reader.readCommand(payload, ReservationMessages.RESERVE));
    }

    private byte[] reserveJson(String type, String occurredAt, int quantity, long price) {
        return """
            {
              "messageId":"AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA",
              "type":"%s",
              "orderId":"00000000-0000-4000-8000-000000000001",
              "occurredAt":"%s",
              "data":{
                "quoteValidUntil":"2026-11-25T18:05:00Z",
                "lines":[{
                  "variantId":"00000000-0000-4000-8000-000000000004",
                  "quantity":%d,
                  "expectedBasePriceCents":%d
                }]
              }
            }
            """.formatted(type, occurredAt, quantity, price).getBytes(StandardCharsets.UTF_8);
    }
}
