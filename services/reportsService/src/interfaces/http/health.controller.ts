import { Controller, Get, ServiceUnavailableException } from '@nestjs/common';
import { ApiOperation, ApiResponse, ApiTags } from '@nestjs/swagger';
import { DatabaseReadiness } from '../../infrastructure/database/database-readiness.service';

@ApiTags('Health')
@Controller('health')
export class HealthController {
    constructor(private readonly database: DatabaseReadiness) {}

    @Get('live')
    @ApiOperation({ summary: 'Check the HTTP process without querying dependencies' })
    @ApiResponse({ status: 200, description: 'HTTP process is responding.' })
    live(): { status: string } {
        return { status: 'ok' };
    }

    @Get('ready')
    @ApiOperation({ summary: 'Check PostgreSQL and report schema; event ingestion freshness is not checked yet' })
    @ApiResponse({ status: 200, description: 'Database and required migration are ready.' })
    @ApiResponse({ status: 503, description: 'Database or required migration is unavailable.' })
    async ready(): Promise<{ status: string }> {
        if (!(await this.database.check())) throw new ServiceUnavailableException();
        return { status: 'ok' };
    }
}
