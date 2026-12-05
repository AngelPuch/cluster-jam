import { ReportsMessagingModule } from './reports-messaging.module';
import { Module } from '@nestjs/common';
import { ConfigModule } from '@nestjs/config';
import { APP_FILTER } from '@nestjs/core';
import { validateEnvironment } from './infrastructure/config/environment.validation';
import { DatabaseModule } from './infrastructure/database/database.module';
import { JsonLogger } from './infrastructure/observability/json-logger.service';
import { ProblemDetailsFilter } from './interfaces/http/problem-details.filter';
import { HealthController } from './interfaces/http/health.controller';

@Module({
    imports: [
        ConfigModule.forRoot({ isGlobal: true, validate: validateEnvironment }),
        DatabaseModule,
        ReportsMessagingModule,
    ],
    controllers: [HealthController],
    providers: [JsonLogger, { provide: APP_FILTER, useClass: ProblemDetailsFilter }],
})
export class AppModule {}
