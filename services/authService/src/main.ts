import { readFileSync } from 'node:fs';
import type { INestApplication } from '@nestjs/common';
import type { HttpsOptions } from '@nestjs/common/interfaces/external/https-options.interface';
import { ConfigService } from '@nestjs/config';
import { NestFactory } from '@nestjs/core';

import { AppModule } from './app.module';
import { JsonLogger } from './infrastructure/observability/json-logger.service';
import { configureHttpApplication } from './interfaces/http/http.setup';

function loadHttpsOptions(): HttpsOptions | undefined {
  const certFile = process.env.TLS_CERT_FILE;
  const keyFile = process.env.TLS_KEY_FILE;
  const caFile = process.env.TLS_CA_FILE;
  if (!certFile && !keyFile && !caFile) return undefined;
  if (!certFile || !keyFile || !caFile) {
    throw new Error(
      'Incomplete mTLS configuration: set TLS_CERT_FILE, TLS_KEY_FILE, and TLS_CA_FILE together.',
    );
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
  const bootstrapLogger = new JsonLogger();
  let app: INestApplication | undefined;
  try {
    const httpsOptions = loadHttpsOptions();
    app = await NestFactory.create(AppModule, {
      logger: false,
      abortOnError: false,
      ...(httpsOptions ? { httpsOptions } : {}),
    });
    const logger = app.get(JsonLogger);
    configureHttpApplication(app);
    app.enableShutdownHooks();
    const port = app.get(ConfigService).getOrThrow<number>('HTTP_PORT');
    await app.listen(port);
    app.useLogger(logger);
    logger.serviceStarted();
  } catch {
    bootstrapLogger.error({ event: 'service.start.failed' });
    await app?.close().catch(() => {
      process.exitCode = 1;
    });
    process.exitCode = 1;
  }
}

void bootstrap();
