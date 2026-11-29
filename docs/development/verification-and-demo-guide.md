# Verification and demo guide

Run these checks as each Spring Boot service becomes available. Use the
final walkthrough to verify the public API and rehearse the demo.
[Development roadmap](development-roadmap.md) · [Project foundation](project-foundation-and-local-development.md)

## Verify each phase

Run the [Phase 0 smoke test](project-foundation-and-local-development.md#phase-0-smoke-test)
for startup and infrastructure. Run the affected modules through Maven
`verify` and use generated gRPC clients for direct service checks. Start REST
checks in Phase 5 and storefront checks in Phase 6. Follow the
[testing strategy](testing-strategy.md) for Maven entry points.

| Phase | Stack | Checks |
| --- | --- | --- |
| 0. Project foundation | Five app scaffolds and Compose dependencies | [Foundation smoke](project-foundation-and-local-development.md#phase-0-smoke-test) |
| 1. Product Service | Product, PostgreSQL, Kafka with a test consumer | [Catalog validation, effective prices, and outbox](../services/product-service-design.md#phase-1-verification) |
| 2. Inventory Service | Product, Inventory, PostgreSQL, Kafka | [Projections, reservations, and durable rejections](../services/inventory-service-design.md#phase-2-verification) |
| 3. Order Service | Order and PostgreSQL | [Create, lookup, and abort](../services/order-service-design.md#acceptance-checks) |
| 4. Cart Service | Cart, Product, Inventory, Order, and their dependencies | [Cart gRPC, races, and recovery](../services/cart-service-design.md#phase-4-verification) |
| 5. Keycloak clients and Gateway API | Business services, Gateway, Keycloak, Swagger UI | [Public API and authorization](../services/gateway-design.md#phase-5-verification) |
| 6. Storefront integration | Phase 5 stack and storefront | [Browser sign-in and checkout](../services/gateway-design.md#phase-6-verification) |
| 7. Full-stack verification | Clean local stack | [Demo](#run-the-local-demo), [recovery](#inject-failures-and-verify-recovery), and [concurrency](#concurrency-smoke-and-completion-evidence) |

During a subphase, start with the dependencies that its behavior needs and
smoke-test its normal entry points. At service closeout, check the complete
service and its applicable recovery and concurrency scenarios. See the
[Product closeout](../superpowers/plans/2026-11-28-phase-1-product-service.md#phase-111--product-service-final-verification)
for the Phase 1 stack and evidence.

## Developer walkthrough

After code review and verification, give the developer a handoff for manual
review of the subphase.

- **Feature summary.** Describe the behavior, requirements satisfied, and
  work deferred to later subphases.
- **Code reading guide.** List the important files and classes in reading
  order. Explain their responsibilities, relationships, and non-obvious code.
- **Execution flow.** Trace the request through the gRPC or HTTP adapter,
  use case, domain, persistence adapter, and database transaction. Include
  event creation, external calls, or worker execution where applicable. Use
  a diagram when it clarifies the flow.
- **Technical explanations.** Explain the concepts, why the implementation
  fits, and any meaningful alternatives. Relate them to Node.js or NestJS
  where that helps. For concurrency, state the invariant, race, and enforcement.
- **Testing.** Explain the important cases, guarantees, and choice of test
  level. Give focused rerun commands, actual verification results, and blocked checks.
- **Understanding and review.** Give three to five focused questions, record
  issues, limitations, and deviations, and suggest a single-line commit message.

Stop for questions, revisions, and manual approval before proceeding.

## Run the local demo

Use an isolated local stack with one seeded Keycloak `ADMIN` account and at
least two `USER` accounts. Assign each a distinct `app_user_id`.
Prepare unique SKUs for regular, sale, and recovery scenarios. Record the
starting quantities and use a fresh cart per checkout intent. Separate fixture
data makes it possible to verify each stock change by ID.

Follow the foundation guide to start PostgreSQL, Kafka, Keycloak, and the services.
Confirm Gateway answers `GET /health` and Inventory is subscribed to both
topics. Open Gateway's Swagger UI at `/docs`, click **Authorize**, and sign
in through Keycloak. Call `GET /api/auth/validate` to confirm the user ID and
role. Use separate browser profiles for admin and customer sessions.
[Swagger sign-in setup](../services/gateway-design.md#swagger-sign-in)

For the full-stack demo, run the Phase 6 Vite dev server from `frontend/`.
Set its proxy target to your running Gateway address.

```bash
npm ci
VITE_GATEWAY_PROXY_TARGET=http://localhost:4000 npm run dev
```

### Walkthrough

1. **Create and project stock.** Sign in as the admin. Create a product with
   one regular SKU and one sale SKU using the storefront or `POST /api/products`.
   Supply prices as USD strings such as `"19.90"`. Record the returned string
   IDs. Wait for the Inventory rows and their
   `INITIALIZE` movements before attempting checkout.
2. **Complete a regular checkout.** Sign in as a customer in a separate
   browser session. Add the regular SKU and check out. Expect `200`,
   `COMPLETED`, and an order receipt. Replay the exact checkout POST with the
   same cart ID and `Idempotency-Key`. Confirm the same checkout and order IDs
   and one stock commit per SKU.
3. **Complete a flash-sale checkout.** Create a draft and schedule it via the
   Gateway's sale endpoints in Swagger or an API client. Use a positive sale
   price below the regular price, `maxQuantityPerUser: 1`, and a stock limit
   within the available base quantity for the fixture. Set `startsAt` more
   than five minutes ahead to allow for scheduling time. Confirm the Inventory
   allocation exists, wait until the sale is active, then add the sale SKU to
   a fresh cart. Trace the captured Cart price to the order item and verify one
   sold unit and a committed reservation.
4. **Show recovery.** With the lost-order-reply fault below, show `202` and the
   storefront's pending state. Retry with the same key and confirm the
   original order ID. Use `GET /api/checkouts/:checkoutId` to show progress
   from the API. Reload the same tab and verify the storefront preserves
   the key for an explicit retry.

For an API-only replay, resend `POST /api/carts/:cartId/checkout` with the
same bearer token and original `Idempotency-Key`. Read
`GET /api/checkouts/:checkoutId` with that token to confirm the durable status.
[Flash-sale setup](../services/product-service-design.md#flash-sales)

## Inject failures and verify recovery

Use one-shot test faults tied to the scenario's checkout or event ID.
Capture the durable state at the fault boundary before releasing the fault
or resuming the stack. To observe `202` before worker recovery, delay the
worker's first retry until the assertion has run. Add faults through the test
harness and keep the demo fixtures isolated.

| Injected failure | Expected evidence |
| --- | --- |
| Product rejects or times out during eligibility validation | A definite rejection is persisted and replayed with the same business error. A timeout leaves `VALIDATE_CATALOG` pending. Neither case reserves stock. Once `RESERVE_STOCK` is durable, a catalog change leaves the accepted attempt and captured prices intact. |
| Reserve reply is lost, then stock becomes available | Start with insufficient stock and let Inventory commit a rejection. Lose its reply and change available stock before retry. Cart replays the saved rejection. Inventory writes neither a reservation nor a stock movement for that checkout. |
| Order commits, then the create reply is lost | Gateway returns `202` after Cart persists `CHECK_ORDER`. The order exists and stock remains reserved at the fault boundary. Retry the same POST. Cart verifies the full identity from lookup, commits the hold once, and returns `200`. |
| Order create times out and lookup returns `NOT_FOUND` | Cart stays on `CHECK_ORDER` and retries the same create identity with stock held. No abort or release is authorized. |
| A definite Order rejection triggers compensation | Cart saves the rejection and `ABORT_ORDER`. A lost abort reply leaves stock held until replay reports the durable result. `ABORTED` leads to one release and the original error on same-key replay. If an in-flight create wins, `CREATED` leads to one commit instead. |
| Create, lookup, or abort returns a conflicting or incomplete identity | Cart durably reports `INVESTIGATION_REQUIRED` with stock held. Neither a worker nor a same-key retry commits or releases stock. See [compensation safety](../workflows/checkout-architecture.md#compensation-safety). |
| Inventory commits, then loses its reply | Cart retains the order ID and `COMMIT_STOCK`. After recovery, all reservations are `COMMITTED`, with one `COMMIT` movement per SKU. |
| Product publish is acknowledged before the outbox update, or Inventory commits before the offset advances | Resume the affected process. Redelivery keeps the same event ID, projection, and stock movements. Once caught up, the outbox is `PUBLISHED` and the consumer position has advanced. |
| Gateway's checkout deadline expires while Cart is in flight | The caller sees `504`. Retry with the same key and check that Cart converges on one attempt and at most one order. Confirm that the final status agrees with persisted state. |

### Prove restart recovery without a checkout retry

1. Pause the test Order response after its database commit. Start checkout
   and wait for the committed order row, the Cart attempt's durable
   `CHECK_ORDER` action, and Inventory's `RESERVED` rows.
2. Force-stop Cart while the reply is still held. Run a single Cart instance
   for this scenario. Keep its database, Order, and Inventory running. Record
   the checkout ID from the attempt row and clear the reply fault before
   restarting Cart with the same database.
3. Use only the owner's status GET during recovery. Allow for the configured
   retry schedule and any outstanding lease. The worker reaches `COMPLETED`
   with the same order ID. The cart is `CHECKED_OUT` and Inventory committed
   each reservation once. The original request may have lost its response
   when Cart stopped.

[Checkout state and retry rules](../workflows/checkout-architecture.md#durable-progress-and-recovery)

Repeat with a definite create rejection and pause the abort reply after Order
commits `ABORTED`. Confirm Cart persisted `ABORT_ORDER` and stock is still
reserved. Restart Cart. Using only status reads, verify the worker retries
abort, releases once, and reaches `FAILED` with the original sanitized error.
Then repeat the original POST and verify the same terminal business response.

## Concurrency smoke and completion evidence

Run against fresh fixtures and capture every response. Keep each buyer's
login and cart setup outside the measured checkout burst.

| Race | Pass criteria |
| --- | --- |
| Concurrent same-key checkout for one cart | Replies converge on the same checkout and order IDs. Count one attempt, one order, and one committed reservation and commit movement per SKU. Resolve pending responses before counting. |
| Worker and same-key request race while a lease expires | A stale create or abort result cannot overwrite the current action or authorize a contradictory stock movement. Observe one commit or one release per SKU, according to the durable Order decision. |
| Different keys for one cart, or one user's key reused for another cart | HTTP `409` for the conflicting requests. Rejected requests create no extra order or stock movement. |
| Two customers for a one-unit sale allocation | Seed base stock of at least two, so the sale cap decides the outcome. One checkout completes and the other returns `409` with `FLASH_SALE_SOLD_OUT`. The allocation ends with one sold unit and zero reserved units. |
| Same customer buys the same sale item from two successive carts | Use an active allocation with room for both purchases and enough base stock. The first checkout completes. The second returns `409` with `FLASH_SALE_LIMIT_REACHED`. |

Add a small buyer burst with isolated fixtures before running larger load
trials. Verify stock conservation, sale caps, and completed order and
reservation counts alongside the HTTP results. Record the stack, deadlines,
fixture size, and hardware with each run.

For each phase, retain the Git revision, stack composition,
commands, fixture IDs, expected and observed HTTP or gRPC results, and
read-only database observations keyed by event or checkout ID. Include logs
and elapsed recovery time for failed or delayed runs. Keep credentials and
bearer tokens out of the report. Phase 7 is complete when a clean local run
reproduces the walkthrough, the process-restart proof, and the stock and
order invariants.
