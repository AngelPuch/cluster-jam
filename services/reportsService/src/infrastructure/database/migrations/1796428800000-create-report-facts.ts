import type { MigrationInterface, QueryRunner } from 'typeorm';

export const REPORTS_SCHEMA_VERSION = 1796428800000;
export const REPORTS_MIGRATION_NAME = 'CreateReportFacts1796428800000';

export class CreateReportFacts1796428800000 implements MigrationInterface {
    name = REPORTS_MIGRATION_NAME;

    async up(queryRunner: QueryRunner): Promise<void> {
        await queryRunner.query(`
            CREATE TABLE app.payment_facts (
                payment_id uuid PRIMARY KEY,
                order_id uuid NOT NULL UNIQUE,
                amount_cents bigint NOT NULL CHECK (amount_cents BETWEEN 1 AND 9007199254740991),
                currency varchar(3) NOT NULL CHECK (currency = 'MXN'),
                confirmed_at timestamptz NOT NULL CHECK (isfinite(confirmed_at)),
                source_message_id uuid NOT NULL UNIQUE,
                processed_at timestamptz NOT NULL DEFAULT now()
            );
            CREATE INDEX payment_facts_by_confirmation ON app.payment_facts(confirmed_at, payment_id);
            CREATE TABLE app.refund_facts (
                payment_id uuid PRIMARY KEY,
                order_id uuid NOT NULL UNIQUE,
                amount_cents bigint NOT NULL CHECK (amount_cents BETWEEN 1 AND 9007199254740991),
                currency varchar(3) NOT NULL CHECK (currency = 'MXN'),
                confirmed_at timestamptz NOT NULL CHECK (isfinite(confirmed_at)),
                source_message_id uuid NOT NULL UNIQUE,
                processed_at timestamptz NOT NULL DEFAULT now()
            );
            CREATE INDEX refund_facts_by_confirmation ON app.refund_facts(confirmed_at, payment_id);
            CREATE TABLE app.reports_inbox (
                consumer varchar(160) NOT NULL CHECK (btrim(consumer) <> ''),
                message_id uuid NOT NULL,
                processed_at timestamptz NOT NULL DEFAULT now(),
                PRIMARY KEY (consumer, message_id)
            );
            GRANT SELECT, INSERT ON app.payment_facts, app.refund_facts, app.reports_inbox TO app_reports;
            GRANT SELECT ON app.reports_migrations TO app_reports;
        `);
    }

    async down(queryRunner: QueryRunner): Promise<void> {
        await queryRunner.query(`
            DROP TABLE app.reports_inbox;
            DROP TABLE app.refund_facts;
            DROP TABLE app.payment_facts;
        `);
    }
}
