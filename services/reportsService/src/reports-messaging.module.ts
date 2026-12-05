import { Module } from '@nestjs/common';
import { FinancialEventStore } from './application/financial-event';
import { DatabaseModule } from './infrastructure/database/database.module';
import { TypeormFinancialEventStore } from './infrastructure/database/typeorm-financial-event.store';
import { ReportsConsumer } from './infrastructure/messaging/reports-consumer';
import { JsonLogger } from './infrastructure/observability/json-logger.service';

@Module({
    imports: [DatabaseModule],
    providers: [JsonLogger, ReportsConsumer, { provide: FinancialEventStore, useClass: TypeormFinancialEventStore }],
})
export class ReportsMessagingModule {}
