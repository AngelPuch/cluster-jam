export const PAYMENT_SUCCEEDED = 'payments.payment.succeeded.v1';
export const REFUND_SUCCEEDED = 'payments.refund.succeeded.v1';
export const REPORTS_CONSUMER = 'reports.payments.v1';

export interface FinancialEvent {
    messageId: string;
    type: typeof PAYMENT_SUCCEEDED | typeof REFUND_SUCCEEDED;
    orderId: string;
    occurredAt: string;
    data: { paymentId: string; amountCents: number; currency: 'MXN'; reservationId?: string };
}

export abstract class FinancialEventStore {
    abstract apply(event: FinancialEvent): Promise<void>;
}

export class ProjectionConflict extends Error {
    constructor() {
        super('REPORT_PROJECTION_CONFLICT');
    }
}
