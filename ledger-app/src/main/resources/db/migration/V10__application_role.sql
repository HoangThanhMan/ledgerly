-- The role the application's connections run as (each connection of the pool starts with SET ROLE ledgerly_app).
-- It owns nothing and does not bypass row-level security, so the policies on merchant tables apply to every query
-- the application makes. Migrations keep running as the owner of the tables, on a connection of their own.
--
-- Roles belong to the whole PostgreSQL cluster, not to one database, so it may exist already.
DO $$
BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'ledgerly_app') THEN
        CREATE ROLE ledgerly_app NOLOGIN;
    END IF;
END
$$;

-- The user that connects may switch to the role. A superuser may anyway; any other user needs this.
GRANT ledgerly_app TO CURRENT_USER;

GRANT USAGE ON SCHEMA public TO ledgerly_app;
GRANT SELECT, INSERT, UPDATE, DELETE, TRUNCATE ON ALL TABLES IN SCHEMA public TO ledgerly_app;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO ledgerly_app;
-- The same for the tables and sequences that later migrations create.
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE, TRUNCATE ON TABLES TO ledgerly_app;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO ledgerly_app;

-- Which migrations have run is not the application's business.
REVOKE ALL ON flyway_schema_history FROM ledgerly_app;
