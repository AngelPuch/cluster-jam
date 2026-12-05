import { Column, CreateDateColumn, Entity, PrimaryColumn } from 'typeorm';
import { centsTransformer } from './cents.transformer';

@Entity({ schema: 'app', name: 'payment_facts' })
export class PaymentFactEntity {
    @PrimaryColumn({ name: 'payment_id', type: 'uuid' }) paymentId!: string;
    @Column({ name: 'order_id', type: 'uuid', unique: true }) orderId!: string;
    @Column({ name: 'amount_cents', type: 'bigint', transformer: centsTransformer }) amountCents!: number;
    @Column({ type: 'varchar', length: 3 }) currency!: 'MXN';
    @Column({ name: 'confirmed_at', type: 'timestamptz' }) confirmedAt!: Date;
    @Column({ name: 'source_message_id', type: 'uuid', unique: true }) sourceMessageId!: string;
    @CreateDateColumn({ name: 'processed_at', type: 'timestamptz' }) processedAt!: Date;
}
