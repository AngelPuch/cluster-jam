export function validateEnvironment(input: Record<string, unknown>): Record<string, unknown> {
    const result = { APP_ENV: 'development', HTTP_PORT: 8087, LOG_LEVEL: 'INFO', ...input };
    if (!['development', 'test', 'staging', 'production'].includes(String(result.APP_ENV))) {
        throw new Error('Invalid configuration: APP_ENV');
    }
    if (!['DEBUG', 'INFO', 'WARN', 'ERROR'].includes(String(result.LOG_LEVEL))) {
        throw new Error('Invalid configuration: LOG_LEVEL');
    }
    const port = Number(result.HTTP_PORT);
    if (!Number.isInteger(port) || port < 1 || port > 65535) {
        throw new Error('Invalid configuration: HTTP_PORT');
    }
    return { ...result, HTTP_PORT: port };
}
