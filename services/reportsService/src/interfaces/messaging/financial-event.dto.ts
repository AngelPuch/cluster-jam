import { plainToInstance } from 'class-transformer';
import { Equals, IsIn, IsInt, IsISO8601, IsObject, IsUUID, Max, Min, validateSync } from 'class-validator';
import { PAYMENT_SUCCEEDED, REFUND_SUCCEEDED, type FinancialEvent } from '../../application/financial-event';

class SuccessData {
    @IsUUID() paymentId!: string;
    @IsInt() @Min(1) @Max(Number.MAX_SAFE_INTEGER) amountCents!: number;
    @Equals('MXN') currency!: 'MXN';
}

class PaymentData extends SuccessData {
    @IsUUID() reservationId!: string;
}

class EventEnvelope {
    @IsUUID() messageId!: string;
    @IsIn([PAYMENT_SUCCEEDED, REFUND_SUCCEEDED]) type!: FinancialEvent['type'];
    @IsUUID() orderId!: string;
    @IsISO8601({ strict: true, strictSeparator: true }) occurredAt!: string;
    @IsObject() data!: object;
}

export class InvalidFinancialEvent extends Error {
    constructor() {
        super('INVALID_FINANCIAL_EVENT');
    }
}

const OPTIONS = {
    whitelist: true,
    forbidNonWhitelisted: true,
    forbidUnknownValues: true,
    validationError: { target: false, value: false },
};

export function parseFinancialEvent(input: unknown): FinancialEvent {
    if (!input || typeof input !== 'object' || Array.isArray(input)) throw new InvalidFinancialEvent();
    const envelope = plainToInstance(EventEnvelope, input);
    if (validateSync(envelope, OPTIONS).length) throw new InvalidFinancialEvent();
    const data =
        envelope.type === PAYMENT_SUCCEEDED
            ? plainToInstance(PaymentData, envelope.data)
            : plainToInstance(SuccessData, envelope.data);
    if (
        validateSync(data, OPTIONS).length ||
        !/(?:Z|[+-]\d{2}:?\d{2})$/.test(envelope.occurredAt) ||
        !Number.isFinite(Date.parse(envelope.occurredAt))
    )
        throw new InvalidFinancialEvent();
    return { ...envelope, data };
}
