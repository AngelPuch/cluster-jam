import { readFileSync } from 'node:fs';
import type { HttpsOptions } from '@nestjs/common/interfaces/external/https-options.interface';
import { NestFactory } from '@nestjs/core';
import { JsonLogger } from './infrastructure/observability/json-logger.service';
import { configureHttpApplication } from './interfaces/http/http.setup';

function loadHttpsOptions(): HttpsOptions | undefined {
    const certFile = process.env.TLS_CERT_FILE;
    const keyFile = process.env.TLS_KEY_FILE;
    const caFile = process.env.TLS_CA_FILE;
    if (!certFile && !keyFile && !caFile) return undefined;
    if (!certFile || !keyFile || !caFile) {
        throw new Error('Incomplete mTLS configuration: set TLS_CERT_FILE, TLS_KEY_FILE, and TLS_CA_FILE together.');
    }
    return {
        cert: readFileSync(certFile),
        key: readFileSync(keyFile),
        ca: readFileSync(caFile),
        requestCert: true,
        rejectUnauthorized: true,
    };
}

async function bootstrap(): Promise<void> {
    const logger = new JsonLogger();
    const { AppModule } = await import('./app.module.js');
    const httpsOptions = loadHttpsOptions();
    const app = await NestFactory.create(AppModule, {
        logger,
        rawBody: true,
        abortOnError: false,
        ...(httpsOptions ? { httpsOptions } : {}),
    });
    configureHttpApplication(app);
    app.enableShutdownHooks();
    await app.listen(Number(process.env.HTTP_PORT ?? 8085));
    logger.log({ event: 'service.started' });
}

void bootstrap().catch(() => {
    new JsonLogger().error({ event: 'service.failed' });
    process.exitCode = 1;
});
