"""Run the REST server with validated configuration."""

import logging
import os
import ssl

import uvicorn
from pydantic import ValidationError

from personalization.infrastructure.config.settings import Settings
from personalization.infrastructure.observability.logging_config import (
    configure_logging,
)


def main() -> None:
    """Run Uvicorn with signal handling and JSON logging."""
    try:
        settings = Settings()
    except ValidationError:
        environment = os.environ.get("APP_ENV", "unknown")
        if environment not in {"development", "test", "production"}:
            environment = "unknown"
        configure_logging(environment=environment, log_level="INFO")
        logging.getLogger("personalization.lifecycle").error(
            "Service configuration is invalid",
            extra={
                "event": "service.configuration.invalid",
                "code": "CONFIGURATION_INVALID",
            },
        )
        raise SystemExit(2) from None
    configure_logging(
        environment=settings.app_env, log_level=settings.log_level
    )
    if (
        settings.tls_cert_file is not None
        and settings.tls_key_file is not None
        and settings.tls_ca_file is not None
    ):
        ssl_certfile: str | None = str(settings.tls_cert_file)
        ssl_keyfile: str | None = str(settings.tls_key_file)
        ssl_ca_certs: str | None = str(settings.tls_ca_file)
        ssl_cert_reqs = ssl.CERT_REQUIRED
    else:
        ssl_certfile = None
        ssl_keyfile = None
        ssl_ca_certs = None
        ssl_cert_reqs = ssl.CERT_NONE
    uvicorn.run(
        "personalization.bootstrap:create_app",
        factory=True,
        host=settings.http_host,
        port=settings.http_port,
        workers=settings.http_workers,
        timeout_graceful_shutdown=15,
        log_config=None,
        access_log=False,
        server_header=False,
        proxy_headers=False,
        ssl_certfile=ssl_certfile,
        ssl_keyfile=ssl_keyfile,
        ssl_ca_certs=ssl_ca_certs,
        ssl_cert_reqs=ssl_cert_reqs,
    )


if __name__ == "__main__":
    main()
