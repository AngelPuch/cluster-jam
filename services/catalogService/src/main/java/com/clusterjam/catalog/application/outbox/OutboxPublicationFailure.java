package com.clusterjam.catalog.application.outbox;

import java.util.UUID;

public final class OutboxPublicationFailure extends RuntimeException {

    public static final String CODE_OUTBOX_WRITE_FAILED = "OUTBOX_WRITE_FAILED";
    public static final String CODE_BROKER_NACK = "BROKER_NACK";
    public static final String CODE_EVENT_UNROUTABLE = "EVENT_UNROUTABLE";
    public static final String CODE_PUBLICATION_INTERRUPTED = "PUBLICATION_INTERRUPTED";
    public static final String CODE_CONFIRM_UNAVAILABLE = "CONFIRM_UNAVAILABLE";
    public static final String CODE_BROKER_UNAVAILABLE = "BROKER_UNAVAILABLE";

    private final UUID messageId;

    public OutboxPublicationFailure(UUID messageId, String code) {
        super(code);
        this.messageId = messageId;
    }

    public UUID messageId() {
        return messageId;
    }
}
