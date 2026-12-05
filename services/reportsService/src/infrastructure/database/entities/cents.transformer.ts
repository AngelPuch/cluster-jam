import type { ValueTransformer } from 'typeorm';

function positiveCents(value: unknown): number {
    if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < 1) {
        throw new Error('Invalid positive MXN amount');
    }
    return value;
}

export const centsTransformer: ValueTransformer = {
    to: (value: unknown): number => positiveCents(value),
    from: (value: unknown): number => positiveCents(typeof value === 'string' ? Number(value) : value),
};
