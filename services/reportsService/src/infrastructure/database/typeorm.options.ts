import { readFileSync } from 'node:fs';
import type { DataSourceOptions } from 'typeorm';
import { validateEnvironment } from '../config/environment.validation';
import { PaymentFactEntity } from './entities/payment-fact.entity';
import { RefundFactEntity } from './entities/refund-fact.entity';
import { InboxEntity } from './entities/inbox.entity';
import { CreateReportFacts1796428800000 } from './migrations/1796428800000-create-report-facts';

export function createDatabaseOptions(input: Record<string, unknown> = process.env): DataSourceOptions {
    const config = validateEnvironment(input);
    const caPath = typeof config.DB_CA_PATH === 'string' ? config.DB_CA_PATH : undefined;
    return {
        type: 'postgres',
        host: String(config.DB_HOST),
        port: Number(config.DB_PORT),
        database: String(config.DB_NAME),
        username: String(config.DB_USER),
        password: String(config.DB_PASSWORD),
        ssl: config.DB_SSL
            ? { rejectUnauthorized: true, ...(caPath ? { ca: readFileSync(caPath, 'utf8') } : {}) }
            : false,
        schema: 'app',
        entities: [PaymentFactEntity, RefundFactEntity, InboxEntity],
        migrations: [CreateReportFacts1796428800000],
        migrationsTableName: 'reports_migrations',
        migrationsTransactionMode: 'all',
        synchronize: false,
        migrationsRun: false,
        installExtensions: false,
        logging: false,
        poolSize: 5,
        extra: { connectionTimeoutMillis: 3000, statement_timeout: 3000 },
    };
}
