import { Injectable, type LoggerService } from '@nestjs/common';
import { randomUUID } from 'node:crypto';

const EVENTS: Record<string, string> = {
    'reports.migrations.applied': 'Reports migrations applied.',
    'reports.migrations.failed': 'Reports migrations could not be applied.',
    'reports.broker.connected': 'Reports consumer connected.',
    'reports.broker.unavailable': 'Reports consumer will retry its connection.',
    'reports.event.committed': 'Report event committed before acknowledgement.',
    'reports.event.rejected': 'Report event sent to the broker dead-letter queue.',
    'service.started': 'Reports service started.',
    'service.failed': 'Reports service could not start.',
    'http.request.completed': 'HTTP request completed.',
    'framework.error': 'Framework operation failed.',
    'framework.warning': 'Framework warning.',
    'framework.message': 'Framework diagnostic event.',
};
const LEVELS = { DEBUG: 10, INFO: 20, WARN: 30, ERROR: 40 };
const INSTANCE_ID = randomUUID();

@Injectable()
export class JsonLogger implements LoggerService {
    log(value: unknown): void {
        this.write('INFO', value);
    }

    warn(value: unknown): void {
        this.write('WARN', value);
    }

    error(value: unknown): void {
        this.write('ERROR', value);
    }

    debug(value: unknown): void {
        this.write('DEBUG', value);
    }

    verbose(value: unknown): void {
        this.write('DEBUG', value);
    }

    private write(level: keyof typeof LEVELS, value: unknown): void {
        const input = typeof value === 'object' && value !== null ? (value as Record<string, unknown>) : {};
        const known = typeof input.event === 'string' && Object.hasOwn(EVENTS, input.event);
        const event = known
            ? String(input.event)
            : level === 'ERROR'
              ? 'framework.error'
              : level === 'WARN'
                ? 'framework.warning'
                : 'framework.message';
        const effective = known || level === 'ERROR' || level === 'WARN' ? level : 'DEBUG';
        const configured = process.env.LOG_LEVEL ?? 'INFO';
        const threshold = LEVELS[configured as keyof typeof LEVELS] ?? LEVELS.INFO;
        if (LEVELS[effective] < threshold) return;
        const metadata: Record<string, number | string> = {};
        if (Number.isInteger(input.status_code) && Number(input.status_code) >= 100 && Number(input.status_code) <= 599)
            metadata.status_code = Number(input.status_code);
        if (Number.isSafeInteger(input.duration_ms) && Number(input.duration_ms) >= 0)
            metadata.duration_ms = Number(input.duration_ms);
        const traceId =
            typeof input.trace_id === 'string' && /^[0-9a-f]{32}$/.test(input.trace_id) ? input.trace_id : null;
        const output = effective === 'ERROR' ? process.stderr : process.stdout;
        if (output.writableLength > 65536) return;
        output.write(
            JSON.stringify({
                timestamp: new Date().toISOString(),
                level: effective,
                service_name: 'reports-service',
                service_version: '0.0.1',
                environment: process.env.APP_ENV ?? 'development',
                instance_id: INSTANCE_ID,
                event,
                message: EVENTS[event],
                trace_id: traceId,
                span_id: null,
                ...metadata,
            }) + '\n',
        );
    }
}
