#!/bin/sh
set -eu

provision_database() {
    DB_NAME="$1" DB_ROLE="$2" DB_PASSWORD="$3" \
        psql --no-psqlrc --set=ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres <<'SQL'
\getenv db_name DB_NAME
\getenv db_role DB_ROLE
\getenv db_password DB_PASSWORD
CREATE ROLE :"db_role" LOGIN PASSWORD :'db_password';
CREATE DATABASE :"db_name" OWNER :"db_role";
REVOKE CONNECT, TEMPORARY ON DATABASE :"db_name" FROM PUBLIC;
SQL
}

provision_database product_db product_app "$PRODUCT_DB_PASSWORD"
provision_database inventory_db inventory_app "$INVENTORY_DB_PASSWORD"
provision_database cart_db cart_app "$CART_DB_PASSWORD"
provision_database order_db order_app "$ORDER_DB_PASSWORD"
provision_database keycloak_db keycloak_app "$KEYCLOAK_DB_PASSWORD"
