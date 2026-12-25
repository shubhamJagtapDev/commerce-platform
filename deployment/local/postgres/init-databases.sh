#!/usr/bin/env bash
set -euo pipefail

psql --username postgres --dbname postgres \
  --set=identity_password="$IDENTITY_DB_PASSWORD" \
  --set=catalog_password="$CATALOG_DB_PASSWORD" \
  --set=keycloak_password="$KEYCLOAK_DB_PASSWORD" \
  --set=order_password="$ORDER_DB_PASSWORD" \
  --set=stripe_mock_password="$STRIPE_MOCK_DB_PASSWORD" <<'SQL'
SELECT format('CREATE ROLE identity_access_app LOGIN PASSWORD %L', :'identity_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'identity_access_app') \gexec

SELECT format('CREATE ROLE catalog_app LOGIN PASSWORD %L', :'catalog_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'catalog_app') \gexec

SELECT format('CREATE ROLE keycloak_app LOGIN PASSWORD %L', :'keycloak_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'keycloak_app') \gexec

SELECT format('CREATE ROLE order_processing_app LOGIN PASSWORD %L', :'order_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'order_processing_app') \gexec

SELECT format('CREATE ROLE stripe_mock_app LOGIN PASSWORD %L', :'stripe_mock_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'stripe_mock_app') \gexec

SELECT 'CREATE DATABASE identity_access OWNER identity_access_app'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'identity_access') \gexec

SELECT 'CREATE DATABASE catalog OWNER catalog_app'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'catalog') \gexec

SELECT 'CREATE DATABASE keycloak OWNER keycloak_app'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'keycloak') \gexec

SELECT 'CREATE DATABASE order_processing OWNER order_processing_app'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'order_processing') \gexec

SELECT 'CREATE DATABASE stripe_mock OWNER stripe_mock_app'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'stripe_mock') \gexec

REVOKE CONNECT ON DATABASE identity_access FROM PUBLIC;
REVOKE CONNECT ON DATABASE catalog FROM PUBLIC;
REVOKE CONNECT ON DATABASE keycloak FROM PUBLIC;
REVOKE CONNECT ON DATABASE order_processing FROM PUBLIC;
REVOKE CONNECT ON DATABASE stripe_mock FROM PUBLIC;
GRANT CONNECT ON DATABASE identity_access TO identity_access_app;
GRANT CONNECT ON DATABASE catalog TO catalog_app;
GRANT CONNECT ON DATABASE keycloak TO keycloak_app;
GRANT CONNECT ON DATABASE order_processing TO order_processing_app;
GRANT CONNECT ON DATABASE stripe_mock TO stripe_mock_app;
SQL
