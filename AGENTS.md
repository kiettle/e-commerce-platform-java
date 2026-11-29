# Engineering Rules

Write correct, readable, maintainable, and reliable software.
Prefer simple solutions with explicit guarantees over clever abstractions.

## Project Context

- Use Java 21, Spring Boot 4, and the Maven Wrapper.
- Read the relevant designs under `docs/`, implementation, and tests before changing code.
- Respect service contracts and business invariants. Surface conflicts between docs, code, and tests.
- Do not invent requirements or silently change existing behavior.
- Follow the [development roadmap](docs/development/development-roadmap.md) for milestone scope.

## Clean Code and Java

- Apply SOLID, KISS, DRY, and YAGNI pragmatically. Match established conventions.
- Use consistent domain terminology, intention-revealing names, and focused methods.
- Prefer guard clauses and readable control flow.
- Avoid hidden side effects, magic values, long parameter lists, and boolean flag arguments.
- Use composition, constructor injection, immutable data, and explicit domain transitions.
- Prefer existing dependencies and standard libraries. Add abstractions for current needs.
- Avoid premature abstractions, unnecessary interfaces, factories, wrappers, and layers.
- Keep singleton Spring components stateless and use typed configuration properties.
- Use `Optional` for absent lookups and empty collections for no matches.
- Use `BigDecimal` for money and the documented rounding rules.
- Use `java.time` and a testable `Clock` when logic depends on time.
- Keep comments for non-obvious decisions. Remove obsolete code.

## Architecture and Boundaries

- Follow [service architecture](docs/architecture/service-architecture.md).
- Use pragmatic DDD and Hexagonal Architecture. Package by feature, then layer.
- Keep domain code independent of Spring, transport types, and persistence.
- Place workflows in application use cases and business invariants in the domain.
- Spring may manage use cases and local transaction boundaries.
- Use adapters for transport, persistence, and messaging.
- Add ports for meaningful dependencies. Keep simple features simple.
- Gateway stays thin and derives identity from the authenticated principal.
- Respect data ownership and access other services only through their contracts.
- Validate input at boundaries and preserve error codes and exception causes.

## Persistence and Concurrency

- Use Flyway for schema changes. Leave applied migrations intact.
- Use JPA for routine persistence and `JdbcClient` for explicit locks and complex SQL.
- Keep writes for the same invariant atomic in the owning service.
- Complete local transactions before remote calls and respect Spring proxy and rollback semantics.
- Protect shared invariants with database constraints, locks, or atomic updates,
  not application checks or in-memory synchronization alone.
- Acquire locks in a consistent order and keep transactions short.
- Bound queries, avoid N+1 reads and unnecessary eager loading, and index actual access patterns.

## Distributed Systems

- Assume network failures and duplicate delivery.
- Use deadlines and bounded retries for transient, retry-safe operations.
- Distinguish confirmed rejection from an unknown operation outcome.
- Preserve idempotency keys, checkout IDs, event IDs, frozen snapshots, and recovery state.
- Preserve the transactional outbox and atomic consumer deduplication guarantees.
- Keep stock reserved while the order outcome is unknown.
- Make compensation and reconciliation safe to retry after a restart.
- Preserve REST, gRPC, and Protobuf compatibility.
- Treat caches as optimizations. Use the owning database for authoritative state.

## Security and Observability

- Externalize environment-specific configuration. Keep credentials, tokens, and sensitive bodies out of Git and logs.
- Enforce authentication, authorization, resource ownership, and least privilege.
- Never weaken security controls to simplify implementation or testing.
- Use parameterized SQL and established security libraries.
- Use structured logs and propagate correlation and tracing context.
- Make important failures, state transitions, and recovery actions diagnosable.
- Avoid excessive logging and high-cardinality metric labels.

## Testing

- Follow the [testing strategy](docs/development/testing-strategy.md).
- Use Test-Driven Development (TDD) for behavior changes and bug fixes.
- Follow Red–Green–Refactor. Write the test first and verify it fails for the
  expected reason. Implement the minimum change that makes it pass, then
  refactor while keeping tests green.
- Choose the lowest test level that can prove the behavior. Mirror production packages in module tests.
- Verify configuration changes with build, startup, and smoke checks as applicable.
- Use Arrange–Act–Assert and name tests by scenario and expected behavior.
- Check success, failure, boundary, and regression cases with deterministic fixtures.
- Use real PostgreSQL and Kafka for relevant integration tests.
- Verify concurrency, idempotency, rollback, timeouts, and recovery where applicable.
- Mock meaningful dependencies. Use ArchUnit for architectural boundaries.
- Keep service and Protobuf compatibility covered at relevant boundaries.
- Investigate failing tests and fix their root cause.
- Never weaken, disable, or modify tests merely to make the build pass.

## Development Workflow

- Use relevant Superpowers skills for planning, implementation (including TDD), review, and debugging.
- Follow the roadmap's [incremental development workflow](docs/development/development-roadmap.md#incremental-development-workflow).
  Obtain explicit approval for each feature-level subphase before implementing it.
  Approval covers its tasks. Phase approval grants planning scope only.
- Reuse existing designs; brainstorm only unresolved requirements and decisions.
- Save feature-specific specs and plans under `docs/superpowers/`.
- Obtain approval for non-trivial designs before implementation.
- Use subagent-driven development selectively for complex implementations.
- Use systematic debugging to identify root causes before applying fixes.
- Verify unfamiliar library APIs and review changes for correctness and scope.
- Preserve unrelated workspace changes and update affected documentation.
- Consult `codex/reference-product-phase-1` only on explicit request or with approval
  for a difficult decision. Follow the approved designs and current plan.
  Preserve the reference branch and rebuild features independently.
- Commit only with explicit authorization. Push, merge, or perform destructive Git
  operations only when requested.
- Use short, descriptive, single-line commit messages following repository conventions.

## Definition of Done

Code that compiles and passes tests is not necessarily finished.

- Verify affected modules with `./mvnw -pl <module> -am verify`.
- Run `./mvnw verify` for reactor-wide or shared-contract changes.
- Start affected applications using the [local setup](docs/development/project-foundation-and-local-development.md).
- Verify required infrastructure, migrations, and service integrations.
- Smoke-test changed behavior and affected critical workflows.
- Verify cross-service workflows through Gateway when applicable.
- Check runtime logs and fix build, test, startup, and runtime issues introduced by the change.
- Scale verification to the scope and risk of the change.
- Never claim full completion when required verification remains unperformed.

## Handoff

- End each subphase with the [developer walkthrough](docs/development/verification-and-demo-guide.md#developer-walkthrough).
  Stop for manual review and completion approval. Obtain explicit approval for
  the next subphase before starting it.
- Explain what changed, why, and what you actually verified.
- Report material decisions, trade-offs, assumptions, and blocked checks.
- For concurrency-sensitive changes, state the invariant, race, and enforcement mechanism.
- Keep explanations proportional to the change.
