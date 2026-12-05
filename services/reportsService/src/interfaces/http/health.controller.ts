import { Controller, Get } from '@nestjs/common';
import { ApiOperation, ApiResponse, ApiTags } from '@nestjs/swagger';

@ApiTags('Health')
@Controller('health')
export class HealthController {
    @Get('live')
    @ApiOperation({ summary: 'Check the HTTP process without querying dependencies' })
    @ApiResponse({ status: 200, description: 'HTTP process is responding; not a report projection readiness check.' })
    live(): { status: string } {
        return { status: 'ok' };
    }
}
