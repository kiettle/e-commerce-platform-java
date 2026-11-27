# 0001. Establish the project foundation

Phase 0 creates runnable application modules for Gateway, Product, Inventory,
Cart, and Order. The local stack includes PostgreSQL, Kafka, and Keycloak from
the beginning so each subsequent service can use the same development setup.

The reactor generates Java from the supplied Order and catalog-event Protobuf
definitions in two libraries. New wire definitions belong to the corresponding
business milestones. Keeping events and gRPC separate lets event consumers
depend only on Protobuf message classes.

Phase 0 uses the Order scaffold to verify that Flyway can create a test table
in a fresh database and start again against that schema. The business service
scaffolds use the standard gRPC health protocol. Business DDL and RPC handlers
arrive together in their service milestones, starting with Product in Phase 1.

[Development roadmap](../development/development-roadmap.md) ·
[Phase 0 smoke checks](../development/project-foundation-and-local-development.md#phase-0-smoke-test)
