import { Injectable } from '@nestjs/common';
import { DataSource } from 'typeorm';
import {
    FinancialEventStore,
    PAYMENT_SUCCEEDED,
    REPORTS_CONSUMER,
    ProjectionConflict,
    type FinancialEvent,
} from '../../application/financial-event';

interface ExistingFact {
    payment_id: string;
    order_id: string;
    amount_cents: string;
    currency: string;
}

@Injectable()
export class TypeormFinancialEventStore extends FinancialEventStore {
    constructor(private readonly database: DataSource) {
        super();
    }

    async apply(event: FinancialEvent): Promise<void> {
        await this.database.transaction(async (manager) => {
            await manager.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [event.orderId.toLowerCase()]);
            const inserted = await manager.query<Array<{ message_id: string }>>(
                `INSERT INTO app.reports_inbox(consumer, message_id) VALUES ($1, $2)
                 ON CONFLICT DO NOTHING RETURNING message_id`,
                [REPORTS_CONSUMER, event.messageId],
            );
            if (!inserted.length) return;
            const existing = await manager.query<ExistingFact[]>(
                `SELECT payment_id, order_id, amount_cents, currency FROM app.payment_facts
                 WHERE payment_id = $1 OR order_id = $2
                 UNION ALL
                 SELECT payment_id, order_id, amount_cents, currency FROM app.refund_facts
                 WHERE payment_id = $1 OR order_id = $2`,
                [event.data.paymentId, event.orderId],
            );
            for (const fact of existing) {
                if (
                    fact.payment_id !== event.data.paymentId.toLowerCase() ||
                    fact.order_id !== event.orderId.toLowerCase() ||
                    Number(fact.amount_cents) !== event.data.amountCents ||
                    fact.currency !== event.data.currency
                )
                    throw new ProjectionConflict();
            }
            const table = event.type === PAYMENT_SUCCEEDED ? 'payment_facts' : 'refund_facts';
            await manager.query(
                `INSERT INTO app.${table}
                 (payment_id, order_id, amount_cents, currency, confirmed_at, source_message_id)
                 VALUES ($1, $2, $3, $4, $5, $6) ON CONFLICT (payment_id) DO NOTHING`,
                [
                    event.data.paymentId,
                    event.orderId,
                    event.data.amountCents,
                    event.data.currency,
                    new Date(event.occurredAt),
                    event.messageId,
                ],
            );
        });
    }
}
