# Phase 1 Product Service Implementation Plan

**Status** Proposed for approval. Each learning subphase starts with its own
approved task plan and ends with verification and manual review. Follow the
[incremental development workflow](../../development/development-roadmap.md#incremental-development-workflow).

**Goal** Rebuild Product Service in independently verifiable steps. Exercise
catalog writes and reads, effective pricing, and flash-sale scheduling through
private gRPC. Verify that both committed events reach Kafka after recovery.

**Approved designs** [Product Service](../../services/product-service-design.md) ·
[Database design](../../database/database-design.dbml) ·
[Event contracts and delivery](../../contracts/event-contracts-and-delivery.md) ·
[Service architecture](../../architecture/service-architecture.md) ·
[Product creation](../../workflows/product-creation-and-stock-initialization.md) ·
[Flash-sale lifecycle](../../workflows/flash-sale-lifecycle.md)

## Baseline and scope

The Phase 0 baseline at `6be871b` has the Product Spring Boot scaffold,
Flyway and JPA configuration, HTTP and gRPC health, Kafka configuration,
and generated catalog-event messages. The baseline has no Product business
RPCs, migrations, or tests. The Order Flyway integration test provides a
PostgreSQL startup and restart example.

The completed reference solution is preserved at `8d63c9d` on
`codex/reference-product-phase-1`. Its historical plan records its own test
and smoke results. Learning progress requires verification and manual review
of each subphase on the learning implementation. All subphases below are
pending as of the foundation baseline. Reference access follows
[AGENTS.md](../../../AGENTS.md#development-workflow).

- Product owns catalog, sale definitions, pricing, and the outbox in
  `product_db`. Inventory consumes the events in Phase 2. Cart, Gateway,
  and the storefront integrate in their roadmap phases.
- Use the existing Java 21, Spring Boot 4, and Maven Wrapper foundation.
  Add versioned Flyway changes and Product RPCs with the features that need
  them. Keep applied migrations intact and reuse the existing event contract.
  Verify startup against an empty database and apply each new version against
  the schema from the preceding subphase.
- Use feature-first packages, JPA for routine writes, and `JdbcClient` for
  explicit locks and complex queries. Keep generated transport types in
  adapters and external sends outside business transactions.
- Run `./mvnw -pl services/product-service -am verify` at each subphase.
  Run `./mvnw verify` for shared Protobuf or architecture changes and at
  closeout. Use [local startup](../../development/project-foundation-and-local-development.md#start-one-application)
  and the [testing strategy](../../development/testing-strategy.md) for
  the applicable smoke checks and test levels.

## Phase 1.1 — Category Management

**Status** Complete on 2026-11-29 after manual review and the learning
checkpoint. **Depends on** Phase 0.

**Scope** Add the category migration, domain validation, JPA persistence,
and `CreateCategory` and `ListCategories`. Add the first Product gRPC
definitions, Product's dependency on the generated contract, and coverage
for the generated package in the existing ArchUnit layer rules.

**Learning** Spring dependency injection, feature-first architecture,
Flyway, JPA and Hibernate, gRPC, and TDD.

**Acceptance** Generated clients create and list persisted categories in ID
order, including an empty list. Creation preserves the supplied name and
writes a category row. Cover supplied and name-derived slugs, normalization,
explicit blank and invalid values, and Java whitespace, Unicode code point,
malformed Unicode, and NUL boundaries for stored text.
Concurrent equivalent slugs produce one stored row and one `ALREADY_EXISTS`.
Use unit, PostgreSQL, and gRPC tests. Verify clean migration and restart.

**Verification** `./mvnw -pl services/product-service -am verify` passed
with 21 unit tests and 14 PostgreSQL integration tests. `./mvnw clean verify`
regenerated the shared contracts and passed the reactor build, including
all three ArchUnit checks. Packaged Product passed health, category create,
empty and populated list, and duplicate-slug checks against fresh
PostgreSQL. Restart retained the category and exactly one successful Flyway
`V1` history entry. See the [Phase 1.1 implementation plan](2026-11-29-phase-1-1-category-management.md).

## Phase 1.2 — Product and SKU Creation

**Status** Pending. **Depends on** Phase 1.1.

**Scope** Add Product, SKU, and outbox storage as required by `CreateProduct`.
Model the aggregate, enforce category and SKU constraints, and save the
product, its SKUs, and one immutable `PENDING` `ProductCreated` event in
one transaction. Kafka delivery begins in Phase 1.7.

**Learning** Aggregate modeling, JPA relationships, transaction boundaries,
database constraints, exact money, and the transactional outbox.

**Acceptance** Return persisted IDs after commit. Require at least one SKU
and positive seller and category IDs. Check category existence, initial
states, exact USD cents and `BigDecimal` conversion, and explicit price and
quantity presence. Cover zero quantity and the PostgreSQL integer upper bound,
plus case-sensitive normalized SKU codes.
The event contains the persisted name, IDs and codes, initial states and
quantities, routing, and supplied optional metadata. Verify absence is
preserved, aggregate identity is unique, and a SKU or outbox failure rolls
back the entire write. A successful repeat create allocates a new product ID.

## Phase 1.3 — Product and SKU Updates

**Status** Pending. **Depends on** Phase 1.2.

**Scope** Add `UpdateProduct` and `DeleteProduct`. Apply atomic updates to
existing rows, with SKU locks in ascending ID order before the product lock.
Product-only edits and soft deletion lock the product row. Phase 1.10 adds
the scheduled-sale price guard before any campaign can be scheduled.

**Learning** Domain invariants, entity lifecycle, field presence, persistence
updates, and database locking.

**Acceptance** Cover omission versus explicit clear, category changes,
immutable identities and codes, duplicate SKU IDs, foreign or missing SKUs,
invalid transitions, and rollback when any change fails. Terminal states
stay terminal. Soft deletion retains SKUs and makes their parent ineligible.
Updates and deletion preserve the original creation event.

## Phase 1.4 — Product Search

**Status** Pending. **Depends on** Phases 1.2 and 1.3.

**Scope** Add `SearchProducts` and the documented status and category indexes.
Use bounded PostgreSQL queries for literal case-insensitive name and category
filters. Return matching totals and items ordered by product ID.

**Learning** SQL and query adapters, indexing, stable ordering, and pagination.

**Acceptance** Test literal wildcard characters, combined filters, default
`ACTIVE` visibility, `ADMIN` access to `INACTIVE`, `USER` rejection for
`INACTIVE`, unknown roles, and exclusion of `DELETED`. Verify page and limit
defaults, bounds including offset 10,000, totals before pagination, and empty
pages. Bound related SKU reads with the page size.

## Phase 1.5 — SKU Snapshots and Checkout Eligibility

**Status** Pending. **Depends on** Phases 1.2 and 1.3.

**Scope** Add `GetProductSkuSnapshot` and `ValidateCheckoutEligibility`.
Return a coherent regular-price snapshot from one catalog read. Complete
sale-aware snapshots in Phase 1.9 before scheduling becomes possible.

**Learning** Read projections, generated gRPC clients, and consistent reads.

**Acceptance** Check an `ACTIVE` product and `AVAILABLE` SKU together. An
eligible zero-stock SKU remains eligible. Distinguish an unknown snapshot SKU
from a known ineligible SKU. Bulk validation requires a nonempty set of unique
positive IDs and checks the whole set in one consistent read. Missing or
ineligible entries fail the set with `CATALOG_ITEM_INELIGIBLE`. A dependency
failure remains an RPC failure without an ineligibility decision. Verify
price and lifecycle coherence with PostgreSQL and generated clients.

## Phase 1.6 — Outbox Claims and Recovery State

**Status** Pending. **Depends on** Phase 1.2.

**Scope** Implement the PostgreSQL claim and result transitions, bounded retry
policy, and guarded requeue using the existing outbox rows. Add claim indexes
when needed. Exercise these transitions through PostgreSQL integration tests.
Phase 1.7 connects the worker and Kafka producer.

**Learning** Short transactions, `FOR UPDATE SKIP LOCKED`, leases, retry
budgets, and concurrent worker ownership.

**Acceptance** Claim bounded batches of due rows, consume an attempt on
claim, reclaim expired leases, and fail exhausted rows. Concurrent claimants
do not own the same current lease. A stale or expired token cannot update
publication state. Verify backoff and guarded requeue of `FAILED` rows by
event ID with a fresh budget, preserving immutable data and routing.

## Phase 1.7 — Kafka Outbox Publication

**Status** Pending. **Depends on** Phases 1.2 and 1.6.

**Scope** Add scheduled polling, the Protobuf envelope and Kafka producer
adapter, and publication diagnostics. Publish the immutable snapshot after
the claim transaction commits. Use the event contract's documented producer
settings, deadlines, and retry defaults.

**Learning** At-least-once delivery, Kafka acknowledgements, retry after
uncertain delivery, and operational recovery.

**Acceptance** With a real broker and test consumer, decode the event from
`CreateProduct` and compare identity, key, topic, metadata, and snapshot with
storage, including explicit zero and lossless large IDs. Verify acknowledgement
before marking `PUBLISHED`, a deadline covering producer handoff and ack,
invalid payload failure, and broker outage and recovery. Verify redelivery
with the same ID after a lost acknowledgement and after an interruption
between acknowledgement and the publication update. Check pending and
failed counts and event-correlated logs. Exercise the real second event in
Phases 1.10 and 1.11.

## Phase 1.8 — Flash-Sale Draft Management

**Status** Pending. **Depends on** Phases 1.2 and 1.3.

**Scope** Add sale and sale-item migrations and `CreateFlashSale`,
`UpdateFlashSale`, and `CancelFlashSale`. Replace the full draft and its
items atomically. Lock the sale row for replacement and cancellation.
Sale detail and list reads arrive in Phase 1.9.

**Learning** Aggregate modeling, nested entities, atomic replacement, and
validation against catalog data.

**Acceptance** Verify positive creator ID, empty drafts, the 100-item bound,
distinct `AVAILABLE` SKUs, captured regular prices, lower positive sale
prices, positive stock limits, cap `1`, ordered millisecond timestamps, and
nullable description handling. A failed replacement leaves the draft and its
items intact. Draft-only mutations preserve cancelled records for admin reads.

## Phase 1.9 — Flash-Sale Effective Pricing and Reads

**Status** Pending. **Depends on** Phases 1.5 and 1.8.

**Scope** Extend SKU snapshots to select the applicable scheduled sale from
one database statement. Complete `GetFlashSale` and `ListFlashSales` with
role visibility and time-derived states. Verify scheduled behavior with real
PostgreSQL test fixtures and an injected clock. Phase 1.10 adds the write
path that creates scheduled rows in the application.

**Learning** Time-dependent rules, query consistency, and integration of
catalog and sale data.

**Acceptance** A single clock sample respects stored millisecond boundaries.
Verify regular pricing before start and at end and sale pricing at start.
Use both prices from the same sale item, including when a clock sample precedes
the end and the query follows a committed post-end regular-price update.
Keep eligibility and price coherent during concurrent catalog changes.
Verify scheduled detail including ended sales, admin-only draft and cancelled
detail, active ordering by end, upcoming ordering by start, and `UNKNOWN`
sale-item availability.

## Phase 1.10 — Flash-Sale Scheduling and Price Protection

**Status** Pending. **Depends on** Phases 1.3 and 1.7–1.9.

**Scope** Deliver `ScheduleFlashSale`, overlap prevention, and the catalog
regular-price guard together. Lock the draft, then SKUs by ascending ID,
then take shared product locks by ascending ID. Sample the injected clock
under those locks. Freeze the schedule and write `FlashSaleScheduled` in
the same transaction. Use the existing publisher for delivery.

**Learning** PostgreSQL lock ordering, race conditions, transaction
visibility, and cross-feature invariants.

**Acceptance** Verify draft state, nonempty item bounds, five-minute minimum
lead time after waiting on locks, 24-hour maximum duration, current catalog
eligibility, and captured price revalidation. Test the time limits at equality
and one millisecond outside them. A changed price leaves the draft editable.
Prove one winner for concurrent scheduling of the same draft or overlapping
campaigns for one SKU, and allow adjacent windows. An outbox failure leaves
the sale in `DRAFT`. Scheduled definitions are immutable. Test both orderings
of the race between scheduling and a price edit through real write paths. A winning
schedule blocks price changes until the exact end. A winning price edit makes
scheduling detect the changed price. Verify the saved allocation and window
event through the Kafka publisher.

## Phase 1.11 — Product Service Final Verification

**Status** Pending. **Depends on** Phases 1.1–1.10.

**Scope** Complete cross-feature tests and demonstrate Product against
PostgreSQL and Kafka with a generated gRPC client and a test consumer.

**Learning** Service-level verification, failure recovery, and tracing durable
state through to messages.

**Acceptance** Run Product module and full-reactor `verify` with architecture
checks. Verify clean startup, Flyway, health, all Product RPCs, and relevant
runtime logs. Close the checks in the
[Product design](../../services/product-service-design.md#phase-1-verification)
and [event contract](../../contracts/event-contracts-and-delivery.md#phase-1-verification).
Use the [local topic setup](../../development/project-foundation-and-local-development.md#build-and-start-the-infrastructure).
With Kafka stopped, create a product and schedule a sale. Confirm the two
business writes and their outbox rows commit, record the event IDs, then
restore Kafka and consume both original events. Compare keys, topics, IDs,
metadata, and payloads with the saved rows and confirm `PUBLISHED` and
publication timestamps. Verify lost-acknowledgement or interrupted-result
recovery and guarded requeue against the same immutable data. Record the
actual results and present the
[developer walkthrough](../../development/verification-and-demo-guide.md#developer-walkthrough)
for manual completion approval.
