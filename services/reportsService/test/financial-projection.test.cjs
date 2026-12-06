const { test, before, after } = require('node:test');
const assert = require('node:assert/strict');
const { randomUUID } = require('node:crypto');
const enabled = process.env.REPORTS_TEST_POSTGRES === 'true';
if (!enabled) {
    test('Financial projection integration (opt in with REPORTS_TEST_POSTGRES=true)', { skip: true }, () => {});
} else {
    assert.equal(process.env.APP_ENV, 'test');
    assert(['127.0.0.1', 'localhost', '::1'].includes(process.env.DB_HOST));
    assert(/^reports_test_[a-z0-9_]+$/.test(process.env.DB_NAME));
    require('reflect-metadata');
    const { DataSource } = require('typeorm');
    const { createDatabaseOptions } = require('../dist/infrastructure/database/typeorm.options');
    const { TypeormFinancialEventStore } = require('../dist/infrastructure/database/typeorm-financial-event.store');
    const { PAYMENT_SUCCEEDED, REFUND_SUCCEEDED, ProjectionConflict } = require('../dist/application/financial-event');
    const database = new DataSource(createDatabaseOptions());
    const store = new TypeormFinancialEventStore(database);
    before(async () => {
        await database.initialize();
    });
    after(async () => {
        if (database.isInitialized) await database.destroy();
    });
    const event = () => ({
        messageId: randomUUID(),
        type: PAYMENT_SUCCEEDED,
        orderId: randomUUID(),
        occurredAt: '2026-12-05T06:00:00.000Z',
        data: { paymentId: randomUUID(), reservationId: randomUUID(), amountCents: 15000, currency: 'MXN' },
    });
    test('Concurrent redelivery and business duplicates credit a payment once', async () => {
        const e = event();
        await Promise.all([store.apply(e), store.apply(e)]);
        await store.apply({ ...e, messageId: randomUUID(), occurredAt: '2026-12-06T06:00:00.000Z' });
        const rows = await database.query(
            'SELECT count(*)::int AS n, min(confirmed_at) AS at FROM app.payment_facts WHERE payment_id=$1',
            [e.data.paymentId],
        );
        assert.equal(rows[0].n, 1);
        assert.equal(rows[0].at.toISOString(), e.occurredAt);
    });
    test('Refund before payment is retained and inconsistent amounts roll back inbox', async () => {
        const payment = event();
        const refund = { ...payment, messageId: randomUUID(), type: REFUND_SUCCEEDED, data: { ...payment.data } };
        delete refund.data.reservationId;
        await store.apply(refund);
        await store.apply(payment);
        const bad = { ...payment, messageId: randomUUID(), data: { ...payment.data, amountCents: 14999 } };
        await assert.rejects(store.apply(bad), ProjectionConflict);
        const rows = await database.query('SELECT count(*)::int AS n FROM app.reports_inbox WHERE message_id=$1', [
            bad.messageId,
        ]);
        assert.equal(rows[0].n, 0);
        assert.equal(
            (
                await database.query('SELECT amount_cents FROM app.refund_facts WHERE payment_id=$1', [
                    payment.data.paymentId,
                ])
            )[0].amount_cents,
            '15000',
        );
    });
}
