\set ON_ERROR_STOP on
\getenv application_password DB_PASSWORD
\getenv migration_password REPORTS_MIGRATION_PASSWORD

BEGIN;
SELECT current_database() AS reports_database \gset
CREATE ROLE migrator_reports LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE
    NOREPLICATION NOBYPASSRLS PASSWORD :'migration_password';
CREATE ROLE app_reports LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE
    NOREPLICATION NOBYPASSRLS PASSWORD :'application_password';
REVOKE ALL ON DATABASE :"reports_database" FROM PUBLIC;
GRANT CONNECT ON DATABASE :"reports_database" TO migrator_reports, app_reports;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
CREATE SCHEMA app AUTHORIZATION migrator_reports;
GRANT USAGE ON SCHEMA app TO app_reports;
ALTER ROLE app_reports IN DATABASE :"reports_database" SET statement_timeout = '3s';
COMMIT;
