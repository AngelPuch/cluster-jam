"""Validate process configuration and load its database secret."""

import os
import re
from pathlib import Path
from typing import Literal, Self

from pydantic import (
    AnyHttpUrl,
    Field,
    PrivateAttr,
    SecretStr,
    field_validator,
    model_validator,
)
from pydantic_settings import BaseSettings, SettingsConfigDict
from sqlalchemy import URL

from personalization.application.images.image_policy import (
    MAX_IMAGE_PIXELS,
    MAX_IMAGE_SIDE_PX,
    ImageValidationPolicy,
)


class Settings(BaseSettings):
    """Read configuration without exposing a database password."""

    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        case_sensitive=True,
        extra="forbid",
        frozen=True,
        hide_input_in_errors=True,
    )

    app_env: Literal["development", "test", "production"] = Field(
        validation_alias="APP_ENV"
    )
    http_host: Literal["127.0.0.1", "0.0.0.0"] = Field(
        default="127.0.0.1", validation_alias="HTTP_HOST"
    )
    http_port: int = Field(
        default=8080, gt=0, le=65535, validation_alias="HTTP_PORT"
    )
    http_workers: int = Field(
        default=1, ge=1, le=4, validation_alias="HTTP_WORKERS"
    )
    grpc_port: int = Field(
        default=50051, gt=0, le=65535, validation_alias="GRPC_PORT"
    )
    grpc_host: Literal["127.0.0.1", "0.0.0.0"] = Field(
        default="127.0.0.1", validation_alias="GRPC_HOST"
    )
    grpc_tls_certificate_file: Path | None = Field(
        default=None, validation_alias="GRPC_TLS_CERTIFICATE_FILE"
    )
    grpc_tls_key_file: Path | None = Field(
        default=None, validation_alias="GRPC_TLS_KEY_FILE"
    )
    grpc_tls_ca_file: Path | None = Field(
        default=None, validation_alias="GRPC_TLS_CA_FILE"
    )
    tls_cert_file: Path | None = Field(
        default=None, validation_alias="TLS_CERT_FILE"
    )
    tls_key_file: Path | None = Field(
        default=None, validation_alias="TLS_KEY_FILE"
    )
    tls_ca_file: Path | None = Field(
        default=None, validation_alias="TLS_CA_FILE"
    )
    log_level: Literal["DEBUG", "INFO", "WARN", "ERROR"] = Field(
        default="INFO", validation_alias="LOG_LEVEL"
    )
    db_host: str = Field(
        default="db-personalizacion",
        min_length=1,
        validation_alias="DB_HOST",
    )
    db_port: int = Field(
        default=5432, gt=0, le=65535, validation_alias="DB_PORT"
    )
    db_name: Literal["personalizacion_db"] = Field(
        default="personalizacion_db", validation_alias="DB_NAME"
    )
    db_user: Literal["app_personalizacion"] = Field(
        default="app_personalizacion", validation_alias="DB_USER"
    )
    db_schema: Literal["app"] = Field(
        default="app", validation_alias="DB_SCHEMA"
    )
    db_connect_timeout_seconds: int = Field(
        default=5,
        ge=1,
        le=30,
        validation_alias="DB_CONNECT_TIMEOUT_SECONDS",
    )
    db_password_file: Path | None = Field(
        default=None, validation_alias="DB_PASSWORD_FILE"
    )
    db_password_value: SecretStr | None = Field(
        default=None, validation_alias="DB_PASSWORD"
    )
    supabase_issuer: AnyHttpUrl = Field(validation_alias="SUPABASE_ISSUER")
    supabase_jwks_url: AnyHttpUrl = Field(validation_alias="SUPABASE_JWKS_URL")
    image_max_width_px: int = Field(
        default=MAX_IMAGE_SIDE_PX,
        ge=1,
        le=MAX_IMAGE_SIDE_PX,
        validation_alias="IMAGE_MAX_WIDTH_PX",
    )
    image_max_height_px: int = Field(
        default=MAX_IMAGE_SIDE_PX,
        ge=1,
        le=MAX_IMAGE_SIDE_PX,
        validation_alias="IMAGE_MAX_HEIGHT_PX",
    )
    image_max_pixels: int = Field(
        default=MAX_IMAGE_PIXELS,
        ge=1,
        le=MAX_IMAGE_PIXELS,
        validation_alias="IMAGE_MAX_PIXELS",
    )
    storage_enabled: bool = Field(
        default=False, validation_alias="STORAGE_ENABLED"
    )
    storage_bucket: str = Field(
        default="personalization-originals",
        min_length=3,
        max_length=63,
        pattern=r"^[a-z0-9][a-z0-9-]*[a-z0-9]$",
        validation_alias="SUPABASE_STORAGE_BUCKET",
    )
    storage_key_file: Path | None = Field(
        default=None, validation_alias="SUPABASE_STORAGE_KEY_FILE"
    )
    storage_key_value: SecretStr | None = Field(
        default=None, validation_alias="SUPABASE_STORAGE_KEY"
    )
    download_url_ttl_seconds: int = Field(
        default=60, ge=1, le=300, validation_alias="DOWNLOAD_URL_TTL_SECONDS"
    )
    worker_batch_size: int = Field(
        default=10, ge=1, le=100, validation_alias="WORKER_BATCH_SIZE"
    )
    worker_poll_seconds: int = Field(
        default=10, ge=1, le=300, validation_alias="WORKER_POLL_SECONDS"
    )
    worker_heartbeat_file: Path = Field(
        default_factory=lambda: (
            Path(os.environ.get("TMPDIR") or os.environ.get("TEMP") or "/tmp")
            / "personalization-images-health.json"
        ),
        validation_alias="WORKER_HEARTBEAT_FILE",
    )
    worker_heartbeat_max_age_seconds: int = Field(
        default=180,
        ge=30,
        le=3600,
        validation_alias="WORKER_HEARTBEAT_MAX_AGE_SECONDS",
    )
    min_print_dpi: int | None = Field(
        default=None, ge=1, le=2400, validation_alias="MIN_PRINT_DPI"
    )
    _storage_key: SecretStr | None = PrivateAttr(default=None)
    _database_password: SecretStr = PrivateAttr()

    @field_validator("min_print_dpi", mode="before")
    @classmethod
    def optional_dpi(cls, value: object) -> object:
        if value == "":
            return None
        if isinstance(value, bool):
            raise ValueError("DPI must be a positive integer or unset")
        return value

    @property
    def storage_project_url(self) -> str:
        """Derive the Storage origin from the trusted issuer."""
        return str(self.supabase_issuer).removesuffix("/auth/v1")

    @property
    def storage_key(self) -> SecretStr:
        """Return the configured backend key for private Storage."""
        if self._storage_key is None:
            raise ValueError("Storage is not configured")
        return self._storage_key

    @model_validator(mode="after")
    def load_storage_key(self) -> Self:
        """Load Storage secret only when Storage is enabled."""
        if not self.storage_enabled:
            return self
        if (
            self.storage_key_value is not None
            and self.storage_key_value.get_secret_value().strip()
        ):
            value = self.storage_key_value.get_secret_value().rstrip("\r\n")
        elif self.storage_key_file is None:
            raise ValueError("SUPABASE_STORAGE_KEY_FILE is required")
        else:
            try:
                raw = self.storage_key_file.read_text(encoding="utf-8")
                value = raw.rstrip("\r\n")
            except OSError, UnicodeError:
                raise ValueError(
                    "Storage key file must be readable UTF-8"
                ) from None
        if re.fullmatch(r"sb_secret_[A-Za-z0-9_-]{20,200}", value) is None:
            raise ValueError("A Supabase backend secret key is required")
        self._storage_key = SecretStr(value)
        return self

    @property
    def image_policy(self) -> ImageValidationPolicy:
        """Provide validated limits to adapters and use cases."""
        return ImageValidationPolicy(
            max_width_px=self.image_max_width_px,
            max_height_px=self.image_max_height_px,
            max_pixels=self.image_max_pixels,
        )

    @model_validator(mode="after")
    def validate_identity_provider(self) -> Self:
        """Require trusted HTTPS URLs for the same Supabase origin."""
        issuer = self.supabase_issuer
        keys = self.supabase_jwks_url
        for url in (issuer, keys):
            if (
                url.scheme != "https"
                or url.username
                or url.password
                or url.query
                or url.fragment
            ):
                raise ValueError("Supabase URLs must be clean HTTPS URLs")
        if (issuer.host, issuer.port) != (keys.host, keys.port):
            raise ValueError("Supabase URLs must use the same origin")
        if issuer.path != "/auth/v1" or keys.path != (
            "/auth/v1/.well-known/jwks.json"
        ):
            raise ValueError("Supabase issuer or JWKS path is invalid")
        return self

    @model_validator(mode="after")
    def validate_http_tls(self) -> Self:
        """Require all HTTP mTLS paths together when any is set."""
        tls_files = (self.tls_cert_file, self.tls_key_file, self.tls_ca_file)
        if any(tls_files) and not all(tls_files):
            raise ValueError(
                "TLS_CERT_FILE, TLS_KEY_FILE and TLS_CA_FILE must be set "
                "together"
            )
        return self

    @model_validator(mode="after")
    def load_database_password(self) -> Self:
        """Load a database secret without echoing invalid contents."""
        if self.db_password_value is not None:
            password = self.db_password_value.get_secret_value().rstrip("\r\n")
            if not password or password.isspace():
                raise ValueError("DB_PASSWORD must not be empty")
            self._database_password = SecretStr(password)
            return self
        if self.db_password_file is None:
            raise ValueError("DB_PASSWORD_FILE is required")
        try:
            password = self.db_password_file.read_text(
                encoding="utf-8"
            ).rstrip("\r\n")
        except OSError, UnicodeError:
            raise ValueError(
                "DB_PASSWORD_FILE must be a readable UTF-8 file"
            ) from None
        if not password or password.isspace():
            raise ValueError("DB_PASSWORD_FILE must not be empty")
        self._database_password = SecretStr(password)
        return self

    @property
    def database_url(self) -> URL:
        """Build an escaped URL whose default string hides secrets."""
        return URL.create(
            "postgresql+psycopg",
            username=self.db_user,
            password=self._database_password.get_secret_value(),
            host=self.db_host,
            port=self.db_port,
            database=self.db_name,
        )
