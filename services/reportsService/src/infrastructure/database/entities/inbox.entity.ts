import { CreateDateColumn, Entity, PrimaryColumn } from 'typeorm';

@Entity({ schema: 'app', name: 'reports_inbox' })
export class InboxEntity {
    @PrimaryColumn({ type: 'varchar', length: 160 }) consumer!: string;
    @PrimaryColumn({ name: 'message_id', type: 'uuid' }) messageId!: string;
    @CreateDateColumn({ name: 'processed_at', type: 'timestamptz' }) processedAt!: Date;
}
