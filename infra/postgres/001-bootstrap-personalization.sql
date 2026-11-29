\set ON_ERROR_STOP on
\getenv application_password PERSONALIZATION_DB_PASSWORD

-- Rol y esquema inicial; las tablas de dominio las aplican las migraciones Alembic.
BEGIN;

CREATE ROLE app_personalizacion LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE
    NOREPLICATION NOBYPASSRLS PASSWORD :'application_password';

REVOKE ALL ON DATABASE personalizacion_db FROM PUBLIC;
GRANT CONNECT ON DATABASE personalizacion_db TO app_personalizacion;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
CREATE SCHEMA app AUTHORIZATION app_personalizacion;
ALTER ROLE app_personalizacion IN DATABASE personalizacion_db
    SET search_path TO app, pg_catalog;

COMMIT;
