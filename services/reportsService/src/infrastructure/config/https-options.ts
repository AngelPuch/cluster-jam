import { readFileSync } from 'node:fs';
import type { HttpsOptions } from '@nestjs/common/interfaces/external/https-options.interface';

export function loadHttpsOptions(): HttpsOptions | undefined {
    const cert = process.env.TLS_CERT_FILE;
    const key = process.env.TLS_KEY_FILE;
    const ca = process.env.TLS_CA_FILE;
    const required = ['staging', 'production'].includes(process.env.APP_ENV ?? 'development');
    if (!cert && !key && !ca && !required) return undefined;
    if (!cert || !key || !ca) {
        throw new Error('Invalid configuration: TLS_CERT_FILE, TLS_KEY_FILE and TLS_CA_FILE are required together');
    }
    return {
        cert: readFileSync(cert),
        key: readFileSync(key),
        ca: readFileSync(ca),
        requestCert: true,
        rejectUnauthorized: true,
    };
}
