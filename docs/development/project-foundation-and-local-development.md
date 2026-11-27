# Project foundation and local development

Phase 0 establishes the Maven reactor, executable Spring Boot scaffolds,
wire generation, and local dependencies. See the
[foundation decision](../adr/0001-phase-zero-scope.md) and
[development roadmap](development-roadmap.md) for the scope of each milestone.

## Toolchain

- Java 21, Spring Boot 4.2.0, and the Maven Wrapper pinned to Maven 3.9.16.
- Docker Engine with Compose v2 for PostgreSQL 18, Apache Kafka, and Keycloak.
- Spring Boot manages Spring gRPC, Java Protobuf tooling, Flyway, the PostgreSQL
  driver, and the core test dependencies. The reactor manages ArchUnit and its
  own contract library versions.
- Use `bash` and `curl` for the local smoke script. The Maven Wrapper also
  provides `mvnw.cmd` for Windows builds.

## Build and start the infrastructure

From the repository root, create `.env` from `.env.example` once and fill
in the local-only passwords. Use the letters, digits, underscores, and
hyphens supported by the template so it can be read by both Compose and
the shell.

```bash
cp .env.example .env
# Fill in the passwords in .env before continuing.
set -a
. ./.env
set +a

./mvnw --version
docker compose up -d --wait
./mvnw clean verify
```

| Process or service | Local endpoint | Database owner |
| --- | --- | --- |
| Gateway | HTTP `127.0.0.1:4000` | None |
| Product | HTTP `127.0.0.1:4001`, gRPC `127.0.0.1:9001` | `product_app` owns `product_db` |
| Cart | HTTP `127.0.0.1:4002`, gRPC `127.0.0.1:9002` | `cart_app` owns `cart_db` |
| Inventory | HTTP `127.0.0.1:4003`, gRPC `127.0.0.1:9003` | `inventory_app` owns `inventory_db` |
| Order | HTTP `127.0.0.1:4004`, gRPC `127.0.0.1:9004` | `order_app` owns `order_db` |
| PostgreSQL | `127.0.0.1:55432` | Bootstrap role `postgres` |
| Kafka | `127.0.0.1:9094` from the host and `kafka:9092` within Compose | None |
| Keycloak | `http://localhost:8080/realms/ecommerce` | `keycloak_app` owns `keycloak_db` |

PostgreSQL creates the five databases and their login roles on the first
startup of a fresh volume. Changing `.env` later does not rotate those
credentials. Each application uses its own datasource environment and stores
Flyway SQL in `src/main/resources/db/migration`. Hibernate validates mapped
schemas. Keycloak manages its schema, imports the local realm on first startup,
and skips the import for an existing realm. Keycloak browser clients and
users are part of the [authentication milestone](../services/keycloak-authentication.md).

The local Kafka broker runs in single-node KRaft mode without broker-level
high availability. The Phase 0 smoke suite creates and removes a temporary
topic. Broker auto-creation is disabled.
From Phase 1, provision the
[business topics](../contracts/event-contracts-and-delivery.md#topics-and-groups)
before running Product publishing checks. This command uses one partition
and one replica for local development.

```bash
for topic in product-events flash-sale-events; do
  docker compose exec -T kafka /opt/kafka/bin/kafka-topics.sh \
    --bootstrap-server kafka:9092 --create --if-not-exists \
    --topic "$topic" --partitions 1 --replication-factor 1
done
```

Inventory subscribes in Phase 2.

## Start one application

With the environment exported and the infrastructure running, use the
service module name. Every service exposes HTTP `/actuator/health`. The
four business scaffolds explicitly import and enable Spring Boot's standard
gRPC health service. This registers a service before Boot decides whether
to start the private listener.
Gateway's public `/health` endpoint is part of Phase 5.

```bash
scripts/run-local.sh order-service
# From a second terminal
curl --fail http://127.0.0.1:4004/actuator/health
```

Standard Spring Boot environment overrides include `SERVER_PORT`,
`SPRING_GRPC_SERVER_PORT`, and `SPRING_DATASOURCE_URL`. Gateway reads
`KEYCLOAK_ISSUER_URI`. The issuer hostname must match the browser's
`localhost` issuer. Product and Inventory read `KAFKA_BOOTSTRAP_SERVERS`.

## Phase 0 smoke test

After the build completes, run the smoke script in the same shell as the
exported environment. It starts and stops its own five host-run applications
and retains their logs under `target/phase0-smoke.*`. Keep the default ports
free for this check. It verifies all HTTP and gRPC health endpoints, database
credentials and ownership boundaries, a Kafka message round trip, and Keycloak
discovery and public signing keys.

```bash
scripts/smoke-local.sh
docker compose ps
docker compose down
```

`docker compose down` leaves PostgreSQL and Kafka data volumes in place.
Review the service startup logs and Failsafe reports under each module's
`target/failsafe-reports/`. See the [testing strategy](testing-strategy.md)
for the unit and integration entry points.
