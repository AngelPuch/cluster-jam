import { Injectable, type OnModuleInit, type BeforeApplicationShutdown } from '@nestjs/common';
import { ConfigService } from '@nestjs/config';
import { readFileSync } from 'node:fs';
import { setTimeout as pause } from 'node:timers/promises';
import { connect, type Channel, type ChannelModel, type ConsumeMessage } from 'amqplib';
import { FinancialEventStore, ProjectionConflict, REPORTS_CONSUMER } from '../../application/financial-event';
import { InvalidFinancialEvent, parseFinancialEvent } from '../../interfaces/messaging/financial-event.dto';
import { DatabaseReadiness } from '../database/database-readiness.service';
import { JsonLogger } from '../observability/json-logger.service';

@Injectable()
export class ReportsConsumer implements OnModuleInit, BeforeApplicationShutdown {
    private connection?: ChannelModel;
    private channel?: Channel;
    private opening?: Promise<void>;
    private timer?: ReturnType<typeof setInterval>;
    private readonly pending = new Set<Promise<void>>();
    private stopping = false;

    constructor(
        private readonly config: ConfigService,
        private readonly database: DatabaseReadiness,
        private readonly store: FinancialEventStore,
        private readonly logger: JsonLogger,
    ) {}

    async onModuleInit(): Promise<void> {
        if (!this.config.get<boolean>('RABBITMQ_ENABLED')) return;
        this.timer = setInterval(() => void this.open(), 5000);
        this.timer.unref();
        await this.open();
    }

    private async open(): Promise<void> {
        if (this.stopping || this.channel) return;
        this.opening ??= this.connect()
            .catch(() => {
                this.logger.warn({ event: 'reports.broker.unavailable' });
            })
            .finally(() => {
                this.opening = undefined;
            });
        await this.opening;
    }

    private async connect(): Promise<void> {
        if (!(await this.database.check()) || this.stopping) return;
        const uri = new URL(this.config.getOrThrow<string>('RABBITMQ_URI'));
        uri.searchParams.set('heartbeat', '10');
        const caPath = this.config.get<string>('RABBITMQ_CA_PATH');
        const connection = await connect(uri.toString(), {
            timeout: 3000,
            rejectUnauthorized: true,
            ...(uri.protocol === 'amqps:'
                ? {
                      servername: uri.hostname,
                      ...(caPath ? { ca: readFileSync(caPath) } : {}),
                  }
                : {}),
        });
        this.connection = connection;
        const lost = () => void this.disconnect(connection);
        connection.on('error', lost);
        connection.on('close', lost);
        try {
            const channel = await connection.createChannel();
            channel.on('error', lost);
            channel.on('close', lost);
            await channel.checkQueue(REPORTS_CONSUMER);
            await channel.prefetch(1);
            if (this.stopping || this.connection !== connection) throw new Error('Connection closed');
            this.channel = channel;
            await channel.consume(
                REPORTS_CONSUMER,
                (message) => {
                    if (!message) {
                        lost();
                        return;
                    }
                    const task = this.handle(channel, message);
                    this.pending.add(task);
                    void task.finally(() => this.pending.delete(task));
                },
                { noAck: false },
            );
            this.logger.log({ event: 'reports.broker.connected' });
        } catch {
            await this.disconnect(connection);
            throw new Error('Reports broker unavailable');
        }
    }

    private async handle(channel: Channel, message: ConsumeMessage): Promise<void> {
        try {
            if (message.content.length > 65536 || message.properties.contentType !== 'application/json')
                throw new InvalidFinancialEvent();
            let body: unknown;
            try {
                body = JSON.parse(message.content.toString('utf8')) as unknown;
            } catch {
                throw new InvalidFinancialEvent();
            }
            const event = parseFinancialEvent(body);
            if (
                message.properties.messageId !== event.messageId ||
                message.properties.correlationId !== event.orderId ||
                message.properties.type !== event.type ||
                message.fields.routingKey !== event.type ||
                message.fields.exchange !== 'payments.events'
            )
                throw new InvalidFinancialEvent();
            for (let attempt = 0; ; attempt++) {
                try {
                    await this.store.apply(event);
                    break;
                } catch (error) {
                    if (error instanceof ProjectionConflict || attempt === 2) throw error;
                    await pause(100 * (attempt + 1));
                }
            }
            channel.ack(message);
            this.logger.log({ event: 'reports.event.committed' });
        } catch {
            try {
                channel.nack(message, false, false);
                this.logger.warn({ event: 'reports.event.rejected' });
            } catch {
                if (this.connection) await this.disconnect(this.connection);
            }
        }
    }

    private async disconnect(connection: ChannelModel): Promise<void> {
        if (this.connection !== connection) return;
        this.connection = undefined;
        this.channel = undefined;
        await connection.close().catch(() => undefined);
    }

    async beforeApplicationShutdown(): Promise<void> {
        this.stopping = true;
        if (this.timer) clearInterval(this.timer);
        await this.opening;
        await Promise.allSettled(this.pending);
        if (this.connection) await this.disconnect(this.connection);
    }
}
