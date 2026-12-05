import { type INestApplication } from '@nestjs/common';
import { DocumentBuilder, SwaggerModule } from '@nestjs/swagger';
import type { NextFunction, Request, Response } from 'express';
import { randomUUID } from 'node:crypto';
import helmet from 'helmet';
import { JsonLogger } from '../../infrastructure/observability/json-logger.service';

export function configureHttpApplication(app: INestApplication): void {
    const logger = app.get(JsonLogger);
    app.use(helmet());
    app.use((request: Request, response: Response, next: NextFunction) => {
        const traceId = randomUUID().replaceAll('-', '');
        response.locals.traceId = traceId;
        response.setHeader('X-Trace-Id', traceId);
        response.setHeader('Cache-Control', 'no-store');
        const started = performance.now();
        response.once('finish', () => {
            if (response.statusCode < 400 && request.path === '/health/live') return;
            const record = {
                event: 'http.request.completed',
                trace_id: traceId,
                status_code: response.statusCode,
                duration_ms: Math.round(performance.now() - started),
            };
            if (response.statusCode >= 500) logger.error(record);
            else logger.log(record);
        });
        next();
    });
    app.setGlobalPrefix('api/v1', { exclude: ['health/live', 'health/ready'] });
    const config = new DocumentBuilder()
        .setTitle('Cluster JAM Reports Service')
        .setDescription(
            'PostgreSQL health and migration readiness. Event ingestion and administrative report queries follow separately.',
        )
        .setVersion('0.0.1')
        .build();
    SwaggerModule.setup('docs', app, SwaggerModule.createDocument(app, config), { jsonDocumentUrl: '/openapi.json' });
}
