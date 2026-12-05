import { Catch, HttpException, type ArgumentsHost, type ExceptionFilter } from '@nestjs/common';
import type { Response } from 'express';
import { STATUS_CODES } from 'node:http';

@Catch()
export class ProblemDetailsFilter implements ExceptionFilter {
    catch(error: unknown, host: ArgumentsHost): void {
        const response = host.switchToHttp().getResponse<Response>();
        const requestedStatus = error instanceof HttpException ? error.getStatus() : 500;
        const status = requestedStatus >= 400 && requestedStatus <= 599 ? requestedStatus : 500;
        response
            .status(status)
            .set('Cache-Control', 'no-store')
            .type('application/problem+json')
            .json({
                type: 'about:blank',
                title: STATUS_CODES[status] ?? 'Request failed',
                status,
                detail:
                    status >= 500
                        ? 'The service could not complete the request.'
                        : 'The request could not be accepted.',
                traceId: response.locals.traceId as string,
            });
    }
}
