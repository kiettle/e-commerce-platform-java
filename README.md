# E-commerce platform

A Java 21 and Spring Boot 4 backend for catalog management, flash sales,
shopping carts, and checkout. Gateway exposes REST, Keycloak handles sign-in,
and services use gRPC and Kafka.

The repository contains the Phase 0 application scaffolds, Protobuf
contracts, local infrastructure, and smoke tests. The linked designs cover
the planned business services for a fresh Flyway-managed PostgreSQL setup.
Phase 1 starts with Product.

## Getting started

- [Local setup and foundation smoke test](docs/development/project-foundation-and-local-development.md)
- [Development roadmap and primary designs by phase](docs/development/development-roadmap.md)
- [System boundaries and data ownership](docs/architecture/high-level-design.md)
- [Testing strategy](docs/development/testing-strategy.md)

## Repository layout

| Path | Responsibility |
| --- | --- |
| `services/` | Gateway, Product, Inventory, Cart, and Order applications |
| `contracts/` | gRPC and event Protobuf source modules |
| `infrastructure/` | PostgreSQL provisioning, Kafka broker settings, and the local Keycloak realm |
| `tests/e2e/` | Reactor-wide architectural checks and running-stack tests |
| `scripts/` | Local application startup and smoke checks |
| `docs/` | Architecture, service and workflow designs, contracts, schema, development, and decisions |

Requirements and implementation rules are in [AGENTS.md](AGENTS.md).
