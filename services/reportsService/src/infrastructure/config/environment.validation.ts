export function validateEnvironment(input: Record<string, unknown>): Record<string, unknown> {
    const result: Record<string, unknown> = {
        APP_ENV: 'development',
        HTTP_PORT: 8087,
        LOG_LEVEL: 'INFO',
        DB_PORT: 5439,
        DB_SSL: false,
        RABBITMQ_ENABLED: false,
        ...input,
    };
    if (!['development', 'test', 'staging', 'production'].includes(String(result.APP_ENV))) {
        throw new Error('Invalid configuration: APP_ENV');
    }
    if (!['DEBUG', 'INFO', 'WARN', 'ERROR'].includes(String(result.LOG_LEVEL))) {
        throw new Error('Invalid configuration: LOG_LEVEL');
    }
    for (const key of ['HTTP_PORT', 'DB_PORT']) {
        const value = Number(result[key]);
        if (!Number.isInteger(value) || value < 1 || value > 65535) {
            throw new Error(`Invalid configuration: ${key}`);
        }
        result[key] = value;
    }
    for (const key of ['DB_HOST', 'DB_NAME', 'DB_USER', 'DB_PASSWORD']) {
        if (typeof result[key] !== 'string' || !result[key].trim()) {
            throw new Error(`Invalid configuration: ${key}`);
        }
    }
    if (![true, false, 'true', 'false'].includes(result.DB_SSL as boolean | string)) {
        throw new Error('Invalid configuration: DB_SSL');
    }
    result.DB_SSL = result.DB_SSL === true || result.DB_SSL === 'true';
    if (['staging', 'production'].includes(String(result.APP_ENV)) && !result.DB_SSL) {
        throw new Error('Invalid configuration: DB_SSL is required outside local development');
    }
    if (![true, false, 'true', 'false'].includes(result.RABBITMQ_ENABLED as boolean | string))
        throw new Error('Invalid configuration: RABBITMQ_ENABLED');
    result.RABBITMQ_ENABLED = result.RABBITMQ_ENABLED === true || result.RABBITMQ_ENABLED === 'true';
    if (result.RABBITMQ_ENABLED) {
        try {
            if (typeof result.RABBITMQ_URI !== 'string') throw new Error();
            const uri = new URL(result.RABBITMQ_URI);
            if (
                !['amqp:', 'amqps:'].includes(uri.protocol) ||
                !uri.hostname ||
                !uri.username ||
                !uri.password ||
                uri.pathname.length < 2 ||
                uri.hash ||
                (['staging', 'production'].includes(String(result.APP_ENV)) && uri.protocol !== 'amqps:')
            )
                throw new Error();
        } catch {
            throw new Error('Invalid configuration: RABBITMQ_URI');
        }
    }
    return result;
}
