import 'reflect-metadata';
import { NestFactory } from '@nestjs/core';
import { ConfigService } from '@nestjs/config';
import { loadHttpsOptions } from './infrastructure/config/https-options';
import { JsonLogger } from './infrastructure/observability/json-logger.service';
import { configureHttpApplication } from './interfaces/http/http.setup';

async function bootstrap(): Promise<void> {
    const logger = new JsonLogger();
    const { AppModule } = await import('./app.module.js');
    const app = await NestFactory.create(AppModule, {
        logger,
        abortOnError: false,
        bodyParser: false,
        httpsOptions: loadHttpsOptions(),
    });
    configureHttpApplication(app);
    app.enableShutdownHooks();
    await app.listen(app.get(ConfigService).getOrThrow<number>('HTTP_PORT'), '0.0.0.0');
    logger.log({ event: 'service.started' });
}

void bootstrap().catch(() => {
    new JsonLogger().error({ event: 'service.failed' });
    process.exitCode = 1;
});
