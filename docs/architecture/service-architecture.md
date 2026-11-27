# Service architecture

Use pragmatic DDD and Hexagonal Architecture inside each Spring Boot service.
Organize packages by feature first and architectural role second. Use the
service's existing terms for features. For example, Cart's checkout feature
can grow into the following structure as it gains behavior.

```text
com.ecommerce.platform.cart
├── CartServiceApplication
├── config/
└── checkout/
    ├── domain/
    ├── application/
    │   └── port/out/
    └── adapter/
        ├── in/grpc/
        └── out/
            ├── persistence/
            └── grpc/
```

| Package | Responsibility |
| --- | --- |
| `domain` | Business invariants, value objects, and explicit state transitions. Use Java types and domain terms. Keep framework annotations, transport classes, and infrastructure out of domain code. |
| `application` | Use cases, queries, and workflow coordination. Spring-managed use cases and local transaction boundaries are allowed. Input adapters can call a concrete use case directly. |
| `application.port.out` | Interfaces for dependencies such as repositories, remote services, or a message publisher when the application needs to isolate their implementation. |
| `adapter.in` | HTTP and gRPC handlers and Kafka listeners. Validate and map inputs, extract identity where applicable, and delegate. |
| `adapter.out` | JPA and SQL implementations, gRPC clients, and Kafka publishers. Translate persistence and wire types at this boundary. |
| `config` | Spring configuration, integration wiring, and typed configuration shared within one service. |

Application code calls the domain and outbound ports. Adapters implement
ports or invoke use cases. Add packages and interfaces as needed. Cart
checkout can separate local persistence and remote calls to preserve its
transaction and recovery boundaries.

Applications share wire libraries and call other services through their
contracts. Follow [AGENTS.md](../../AGENTS.md) for persistence, concurrency,
and security rules. The [reactor architecture tests](../../tests/e2e/src/test/java/com/ecommerce/platform/ArchitectureTest.java)
enforce layer and service boundaries.

## Shared boundary types

| Value | Java and PostgreSQL | gRPC and REST |
| --- | --- | --- |
| USD money | `BigDecimal` at scale two and `NUMERIC(10,2)` | `int64` cents and decimal JSON strings such as `"19.90"`. |
| Entity IDs | Positive `long` and `BIGINT` | Positive `int64` and decimal strings in public requests and responses. Quantities and pagination stay numeric. |
| Time | `Instant` and `TIMESTAMPTZ(3)` | `google.protobuf.Timestamp` and ISO 8601 UTC strings. |

Validate inputs before conversion or persistence. Accept prices as plain
decimal values with at most two fractional digits. Normalize to scale two
and convert exactly. Unit prices and nonempty subtotals and totals must be
positive and at most `99,999,999.99` USD (`9,999,999,999` cents). A sale
price must be below its regular price. Enforce persisted bounds and price
relationships with database constraints. Use checked integer arithmetic.
Currency conversion is outside the initial scope.

Validate entity IDs against the positive signed 64-bit range. Use canonical
decimal strings for public IDs and canonical UUID v4 strings for checkout
IDs, event IDs, and idempotency keys. Reject business timestamps finer than
milliseconds and normalize generated timestamps to milliseconds. Inject
`Clock` for application time. Fingerprints use two fractional digits for
money and UTC timestamps with exactly three fractional digits.

## Errors and logs

Owning services define gRPC statuses. Gateway maps them to the
[public HTTP error contract](../services/gateway-design.md#checkout-deadlines-and-errors).
Keep causes for diagnosis and expose generic messages for unexpected errors.

Write structured logs to stdout with service name and relevant correlation,
event, or checkout IDs. Keep health responses minimal. See
[local development](../development/project-foundation-and-local-development.md)
for ports and checks.

Use Actuator and Micrometer for basic operational visibility. Record request
duration, checkout outcomes and pending or exhausted attempts, reconciliation
retries, pending and failed outbox events, and consumer failures. Use bounded
labels such as route, outcome, and consumer group. Keep identifiers in logs.
Distributed tracing infrastructure, Prometheus, and Grafana are deferred.
