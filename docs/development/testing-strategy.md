# Testing strategy

| Level | Where it runs | What it verifies |
| --- | --- | --- |
| Unit | `*Test` in the owning module, via Surefire | Domain behavior, use-case decisions, validation, and mapping. Use JUnit Jupiter and AssertJ. Use Mockito at meaningful dependencies where isolation helps. |
| Integration | `*IT` in the owning module, via Failsafe in `verify` | Real PostgreSQL and Kafka when behavior depends on their semantics. Use Testcontainers to isolate dependencies. Use the Order Flyway test as the Phase 0 fixture example. |
| End to end | `tests/e2e`, via Failsafe with `-Pe2e` | The running application stack and infrastructure. Use the Compose-backed smoke procedure for Phase 0 and run later cross-service flows through Gateway. |

The reactor-level ArchUnit tests run with Surefire in `tests/e2e` on every
default build. They enforce domain isolation, keep application code from
depending on adapters or generated transport types, and check that services
do not import each other's implementation. The Phase 0 layer checks allow
empty selections until business code exists.

Verify wire behavior with generated clients and real adapters. Recompute
the shared checkout and event golden vectors and check determinism. After
release, check compatibility against the released contract and reserve
retired Protobuf numbers and names. Dedicated contract-testing frameworks
are deferred. See [AGENTS.md](../../AGENTS.md) for test design and delivery rules.

For each subphase, verify the affected module and its changed entry points.
Verify rollback from a separate database transaction and exercise races
with independent PostgreSQL transactions. Use an injected clock for time
boundaries and a real Kafka broker when publication is in scope. Run the
full reactor when shared contracts or architecture checks change and at the
service closeout specified in the plan.
Record the commands and outcomes in the
[developer walkthrough](verification-and-demo-guide.md#developer-walkthrough).

```bash
./mvnw test
./mvnw -pl services/order-service -am verify
./mvnw clean verify
```

`test` runs unit and architecture tests without infrastructure. Both
`verify` commands above run Testcontainers integration tests and require a
working Docker engine. Follow the [local startup guide](project-foundation-and-local-development.md#phase-0-smoke-test)
to run the Compose-backed smoke tests. The [verification and demo guide](verification-and-demo-guide.md)
covers the business-phase checks.
