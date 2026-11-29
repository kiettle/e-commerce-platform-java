# Phase 1.1 Category Management Implementation Plan

**Goal** Deliver private Product `CreateCategory` and `ListCategories` RPCs with PostgreSQL persistence.

**Approved scope** [Phase 1.1 acceptance criteria](2026-11-28-phase-1-product-service.md#phase-11--category-management) · [Product Service design](../../services/product-service-design.md#catalog-operations) · [Database design](../../database/database-design.dbml)

Use Java 21, Spring Boot 4, Maven Wrapper, Flyway, Spring Data JPA, and generated gRPC clients. This slice begins with an empty Product database. Gateway, products and SKUs, and event publication are later milestones.

## Architecture and rules

NestJS-style constructor injection wires the gRPC adapter to the concrete Spring service. The service invokes the Java domain and a persistence port. The persistence adapter uses Spring Data JPA, Hibernate sends SQL, and PostgreSQL enforces constraints. Flyway applies the versioned SQL on startup and Hibernate validates its mappings. An external call through the Spring transaction proxy returns after commit. A flush sends SQL while the transaction is still open.

```text
Generated client → gRPC adapter → transactional service → category domain
                                           ↓
                                repository port → JPA adapter → PostgreSQL
```

Preserve the supplied nonblank name and count at most 255 Unicode code points. Reject NUL and unpaired surrogates. Derive the slug from the name when omitted, or normalize the explicit value using `strip()`, `Locale.ROOT`, and one hyphen per run of Java whitespace. Require 1–255 characters matching `[a-z0-9]+(?:-[a-z0-9]+)*`. Invalid input returns `INVALID_ARGUMENT`. PostgreSQL arbitrates normalized-slug uniqueness and a loser receives `ALREADY_EXISTS`. List all categories by ascending ID.

The shared `product.proto` uses proto3, Protobuf and Java package `product`, `java_multiple_files = true`, and `ProductService`. `CreateCategoryRequest` has `string name = 1` and `optional string slug = 2`. `CreateCategory` returns `Category` with `int64 id = 1`, `string name = 2`, and `string slug = 3`. `ListCategories` accepts an empty `ListCategoriesRequest` and returns `ListCategoriesResponse` with `repeated Category categories = 1`.

## Implementation tasks

1. **Domain rules.** Write `CategoryDraftTest` first for original-name preservation, omitted and explicit slugs, Java whitespace, root locale, invalid format, length boundaries, NUL, and unpaired surrogates. Implement `category.domain.CategoryDraft.from(String, Optional<String>)` and `InvalidCategoryException`. Keep the draft valid through its constructor. Verify with `./mvnw -pl services/product-service -am test -Dtest=CategoryDraftTest -Dsurefire.failIfNoSpecifiedTests=false`.
2. **Migration and insert.** Write `CategoryPersistenceIT` using `postgres:18` and the Order fixture as the startup example. Prove migration and restart, generated IDs, exact stored text, millisecond timestamps from a fixed clock, and direct SQL constraint failures. Create Product’s `V1__create_categories.sql` with the documented identity, columns, and checks. Name the slug uniqueness constraint `categories_slug_key` and use `COLLATE "C"` for the slug format. Add `Category`, `CategoryRepository.insert(CategoryDraft)`, the entity and Spring Data repository, `CategoryPersistenceAdapter`, and `ProductClockConfiguration`. Use `saveAndFlush` and read committed results via a separate connection. Reset rows between independent cases. Verify with `./mvnw -pl services/product-service -am verify -Dit.test=CategoryPersistenceIT -Dfailsafe.failIfNoSpecifiedTests=false`.
3. **Create and conflicts.** Generate the create RPC and add Product’s contract dependency. Start `CategoryGrpcIT` on a dynamic loopback port and a container datasource. Observe `UNIMPLEMENTED` before registering the adapter and transactional service. Check slug presence, invalid input with no writes, and a Unicode round trip. Exercise malformed UTF-8 at the parser and generic `INTERNAL` at the adapter. With create working, observe the missing `ALREADY_EXISTS` mapping in the sequential duplicate test. Translate SQLSTATE `23505` only for `categories_slug_key` in the persistence adapter, preserve the cause, and map the unchecked rollback to `ALREADY_EXISTS` at the gRPC boundary. Add one concurrent generated-client case with a bounded shared start signal and assert one success, one conflict, and one committed row. Add `product..` to the ArchUnit rules and redact PostgreSQL error details through Product’s datasource properties.
4. **List.** Add the list RPC and observe the missing handler. Test the empty list, out-of-order seeded IDs, and visibility immediately after a successful create. Implement a read-only application transaction and one query sorted by ID. Reuse the gRPC response mapping. Verify tasks 3 and 4 with `./mvnw -pl services/product-service -am verify -Dit.test=CategoryGrpcIT -Dfailsafe.failIfNoSpecifiedTests=false` and the reactor architecture test.

Run the focused adapter and architecture checks during the create task:

```bash
./mvnw -pl services/product-service -am test \
  -Dtest=CategoryGrpcAdapterTest -Dsurefire.failIfNoSpecifiedTests=false
./mvnw -pl tests/e2e -am test \
  -Dtest=ArchitectureTest -Dsurefire.failIfNoSpecifiedTests=false
```

## Closeout

Run `./mvnw -pl services/product-service -am verify` and `./mvnw clean verify`. Use the [local startup guide](../../development/project-foundation-and-local-development.md#start-one-application) to smoke-test the packaged app with PostgreSQL and a generated client. Check health, create, list, duplicate status, restart durability, Flyway history, and logs. Review the diff and deliver the [developer walkthrough](../../development/verification-and-demo-guide.md#developer-walkthrough). Stop for manual Phase 1.1 completion approval. Phase 1.2 requires separate approval.

Read `product.proto`, the gRPC adapter, the service, the domain, the persistence adapter and entity, the Flyway SQL, and the concurrent test, in that order. Discuss slug presence, the division of rules between Java and PostgreSQL, flush versus commit, and what the concurrent test adds to the sequential test.
