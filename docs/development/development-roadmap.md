# Spring Boot development roadmap

Verify each service before integrating its dependents. The
[verification guide](verification-and-demo-guide.md#verify-each-phase)
lists the test scenarios and the stack needed for each phase.

| Phase | Deliverable | Completion criterion |
| --- | --- | --- |
| 0. [Project foundation](project-foundation-and-local-development.md) | Maven reactor, five service scaffolds, Protobuf modules, and the local PostgreSQL, Kafka, and Keycloak stack. | Both contracts generate, all five apps start, Flyway applies the test fixture, and infrastructure smoke checks pass. |
| 1. [Product Service](../services/product-service-design.md) | Catalog, SKU eligibility, USD pricing, flash-sale scheduling, and outbox publishing. | Product validates catalog writes and returns consistent price snapshots. Product creation and scheduling each commit with their outbox row, and both events publish after broker recovery. |
| 2. [Inventory Service](../services/inventory-service-design.md) | Project both catalog events and reserve, commit, or release the complete item set through Inventory gRPC. | Events project once. Matching reserve retries converge on one reservation or durable rejection, and competing carts respect stock and sale limits. |
| 3. [Order Service](../services/order-service-design.md) | Internal create, lookup, and abort through Order gRPC. | Order, items, and decision commit together. Concurrent create and abort produce one terminal outcome, which matching retries return after a lost reply. |
| 4. [Cart Service](../services/cart-service-design.md) | Cart operations, eligibility, checkout, status reads, and recovery through Product, Inventory, and Order. | Restart resumes pending work. A verified order permits commit, a confirmed abort permits release, and uncertainty leaves stock reserved. |
| 5. [Keycloak clients and Gateway API](../services/gateway-design.md) | [Keycloak clients, test accounts, and claims](../services/keycloak-authentication.md), Swagger, and the public REST API. | Both roles sign in through Swagger. API checks cover roles, ownership, and public ID and money formats. |
| 6. [Storefront integration](../services/gateway-design.md#phase-6-verification) | Add the React storefront and connect it to Gateway and Keycloak. | Users can sign in, browse products, manage carts, and complete checkout. Reload restores the session. An interrupted checkout resumes with the original key. |
| 7. [Full-stack verification](verification-and-demo-guide.md#run-the-local-demo) | Run the local demo and capture compatibility, recovery, and concurrency results. | From a clean setup, demonstrate regular and flash-sale checkout, restart recovery, and concurrent checkout without overselling. |

## Incremental development workflow

- **Phase.** A service-level or major system milestone. Maintain an overview
  of ordered subphases with their scope, dependencies, learning objectives,
  acceptance criteria, and status. Plan each service when its phase begins.
- **Subphase.** A cohesive, independently verifiable feature or technical
  capability whose important code and tests fit one focused learning and
  review session. Size it by dependencies, correctness guarantees, and what
  the developer needs to learn. Keep changes that enforce one invariant
  together.
- **Task.** A small implementation step inside a subphase. Use Superpowers
  and Red → Green → Refactor for behavior changes. The subphase approval
  authorizes its tasks together.

1. **Prepare.** Read the relevant designs, current code, and tests. Explain
   the requirements and the Java, Spring Boot, database, and architectural
   concepts behind the feature. Draft the current subphase's detailed plan
   under `docs/superpowers/`, with the expected data flow. Reuse the phase
   overview for shared context. Obtain explicit approval before implementing.
2. **Implement.** Work within the approved subphase, keep verified behavior
   working, and surface significant design decisions. Introduce real schema
   and contract changes with the features that need them. Keep each completed
   subphase buildable and document the capabilities that depend on later work.
3. **Review.** Review the code, resolve in-scope correctness issues, run the
   applicable checks, and deliver the
   [developer walkthrough](verification-and-demo-guide.md#developer-walkthrough).
   Stop for manual review and completion approval. Obtain approval for the
   next subphase separately and commit only with explicit authorization.

[Phase 1 Product Service implementation plan](../superpowers/plans/2026-11-28-phase-1-product-service.md)
