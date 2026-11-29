\set ON_ERROR_STOP on
\getenv application_password PROFILE_DB_PASSWORD
\getenv migration_password PROFILE_MIGRATION_PASSWORD

-- Roles de infraestructura; las tablas de dominio las aplican las migraciones TypeORM.
BEGIN;

CREATE ROLE migrator_profile LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE
    NOREPLICATION NOBYPASSRLS PASSWORD :'migration_password';
CREATE ROLE app_profile LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE
    NOREPLICATION NOBYPASSRLS PASSWORD :'application_password';

ALTER DATABASE profile_db OWNER TO migrator_profile;
REVOKE ALL ON DATABASE profile_db FROM PUBLIC;
GRANT CONNECT ON DATABASE profile_db TO migrator_profile, app_profile;
REVOKE ALL ON DATABASE postgres FROM PUBLIC;
REVOKE ALL ON DATABASE template1 FROM PUBLIC;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO app_profile;

COMMIT;
