# Inventory Service design

Inventory owns base SKU stock, flash-sale allocations, reservations, and stock
history in `inventory_db`. Cart calls `ReserveStock` before creating an order,
`CommitStock` after verifying that Order committed, and `ReleaseStock` after
verifying a durable Order abort. Each stock operation uses one local
Inventory transaction. [Checkout architecture](../workflows/checkout-architecture.md)

## Stock and reservation model

| Table | Role |
| --- | --- |
| `inventory_stocks` | One row per SKU. Tracks available and reserved base units. `ProductCreated` initializes it. |
| `flash_sale_stocks` | One row per sale item. Tracks its time window, quantity limit, per-user limit, reserved units, and sold units. `FlashSaleScheduled` initializes it. |
| `stock_reservation_checkouts` | Binds one cart to one checkout ID, user, complete normalized item set, and durable reserve outcome. Keep the binding for terminal replay. |
| `stock_reservations` | One row per `(cart_id, product_sku_id)`. Stores required checkout and user identity, quantity, optional sale context, and reservation status. |
| `stock_transactions` | Records actual `INITIALIZE`, `RESERVE`, `COMMIT`, and `RELEASE` movements by SKU and, for checkout operations, cart. |

A sale allocation is a cap on purchases from shared base stock. A sale
reservation consumes availability in both rows. A regular reservation uses
base stock alone. One cart can contain both types of item. Product owns prices
and catalog eligibility.
[Planned schema](../database/database-design.dbml) ·
[Checkout workflow](../workflows/checkout-architecture.md)

## Stock projections

Apply each event and its processed marker in one transaction. Follow the
[event contract](../contracts/event-contracts-and-delivery.md) for validation,
fingerprints, conflicting deliveries, retries, and offsets.

| Event | Projection |
| --- | --- |
| `ProductCreated` | Create one active stock row and one `INITIALIZE` movement per SKU. Set available units from the event and reserved units to zero. Product retains ownership of catalog status. |
| `FlashSaleScheduled` | Create one allocation per sale item with its SKU, window, quantity limit, and per-user cap. Start with zero reserved and sold units. |

Any failed row or history write rolls back the entire projection and marker.
Base and sale projections can arrive independently. Checkout needs both for
a sale reservation. Process base stock rows in SKU ID order and sale rows in
sale-item ID order. Each projection writes one stock family, and only stock
RPCs acquire cart advisory locks. See the [product creation](../workflows/product-creation-and-stock-initialization.md)
and [flash-sale](../workflows/flash-sale-lifecycle.md) workflows.

## gRPC contract and request identity

Define the three RPCs in `inventory.InventoryService`. All three receive
`cart_id`, a checkout UUID v4, `user_id`, and a list of SKU quantities. Each
sale item supplies both `flash_sale_id` and `flash_sale_item_id`. Cart builds
the request from its frozen checkout attempt and reuses it for retries.

Validate positive `int64` cart, user, and SKU IDs, a UUID v4 checkout ID, and a
nonempty item list with positive integer quantities. Sale IDs are either both
absent or both positive. Combine repeated SKU lines by summing the quantity
when their sale context matches. Reject conflicting sale context for the same
SKU and sort the normalized items by numeric SKU ID. Use checked quantity
arithmetic in Java when aggregating duplicate lines.
[Shared boundary types](../architecture/service-architecture.md#shared-boundary-types)

Return `success: false` with a stable `error_code` and sanitized `message`
from `ReserveStock` only for a committed rejection matching this request.
Use `INVALID_ARGUMENT` for malformed input, `ALREADY_EXISTS` for identity
conflicts, and `FAILED_PRECONDITION` for a disallowed transition or inconsistent
stored state. Treat transport timeout and infrastructure failure as RPC errors.

Store the normalized item set as a JSON array of
`[productSkuId, quantity, flashSaleId, flashSaleItemId]` tuples in ascending
SKU ID order. Encode IDs as decimal strings, quantities as integers, and
absent sale IDs as `null`. Compare the full array as well as the checkout,
cart, and user IDs on every retry.

## Transaction protocol

Use PostgreSQL `READ COMMITTED` for reserve, commit, and release. In each
operation, acquire locks in this order.

1. As the first database statement in the transaction, call
   `pg_advisory_xact_lock(-cart_id)` using the single-`bigint` overload.
   The negative single-key space in `inventory_db` is reserved for these
   cart stock operations. Positive cart IDs map to distinct negative keys.
   PostgreSQL releases the lock at transaction end.
2. In a separate statement, read the binding by cart ID so the read sees
   commits made while acquiring the advisory lock. Verify the full identity
   before using the outcome. When a successful binding requires reservation
   state, lock its rows by ascending `product_sku_id`, including terminal
   rows, and verify that they match the binding.
3. For transitions that move stock, lock all affected base stock rows by
   ascending `product_sku_id`, then all affected sale allocations by
   ascending `flash_sale_item_id`. Use the same order for all three
   operations. A replay of a committed rejection needs only the cart lock
   and binding read.

Use Spring Data JPA and Hibernate for routine persistence and `JdbcClient`
for explicit locks and guarded updates. Keep the locks, counter updates,
reservation writes, and stock history in the same Spring transaction.

## Reserve stock

1. If a matching binding exists, replay the recorded rejection or consult
   the reservation state below. A first reserve proceeds only when no
   binding exists for the cart.
2. Lock the affected stock rows and then sample `clock_timestamp()` once for
   all sale items. Validate the complete set before touching any counters.
   Require active base stock with enough available units. For sale items,
   also require a matching allocation, a time within `[startsAt, endsAt)`,
   enough remaining allocation, quantity one, and no existing claim for
   the user. Read the user's claim in a fresh statement after locking the
   allocation.
   [PostgreSQL time functions](https://www.postgresql.org/docs/18/functions-datetime.html#FUNCTIONS-DATETIME-CURRENT)
3. Insert the binding with outcome `RESERVED` or `REJECTED` and the
   sanitized rejection details when applicable. Use `ON CONFLICT
   (checkout_id) DO NOTHING` so another cart cannot reuse the checkout ID
   even with disjoint items. A conflict ends the transaction without stock
   writes.
4. Commit a rejection with the binding alone. For success, apply
   conditional counter updates and insert reservation rows and `RESERVE`
   history in the same transaction as the binding. Reply only after commit.

Base updates require `available_quantity >= q`. Sale updates require
`reserved_quantity + sold_quantity + q <= quantity_limit` for the matching
sale item. If the update also checks the sale window, use the timestamp
sampled after acquiring the locks. Widen counter sums to `bigint` for guard
arithmetic.
Check that each guarded update affected its expected row. On a database
failure or unexpected update count, roll back the transaction before any
reread or retry. Unexpected SQL failures never become terminal rejections.
If the result is uncertain, retry the same request. The next transaction
reads any binding that committed and otherwise reevaluates stock.

## Commit and release

Both operations require a successful binding with a matching reservation
set. Validate the requested transition on every row. Apply counter
movements, reservation statuses, and history in one transaction. The
original reserve outcome stays immutable.

| Operation | Base available | Base reserved | Sale reserved | Sale sold |
| --- | ---: | ---: | ---: | ---: |
| Reserve quantity `q` | `−q` | `+q` | `+q` | `0` |
| Commit quantity `q` | `0` | `−q` | `−q` | `+q` |
| Release quantity `q` | `+q` | `−q` | `−q` | `0` |

The sale columns apply only to sale items. Commit requires sufficient
reserved units, changes `RESERVED` to `COMMITTED`, and records `COMMIT`.
Release restores the available base units, changes `RESERVED` to `RELEASED`,
sets `released_at`, and records `RELEASE`. A released reservation frees the
per-user sale claim. A committed reservation keeps that claim. Guard base
and sale decrements with `reserved_quantity >= q`, preserve the sale cap, and
roll back the entire operation when a guarded write fails.

The sale window governs admission for new reservations. A reservation accepted
during the sale can commit or release afterward. Keep a reservation
`RESERVED` while Cart is reconciling an unknown order outcome. Cart owns the
decision to commit or release. Operators can query unresolved reservations by
status and age and use checkout IDs to correlate them with Cart recovery logs
and checkout status.

## Replay and conflicting requests

Check the binding identity before using this table. Any changed item or
identity conflicts and leaves the binding and stock unchanged. A rejected
checkout cannot succeed on a matching retry after stock or sale
availability changes. A new purchase intent requires a new checkout ID
and cart.

| Stored binding or reservation state | Reserve | Commit | Release |
| --- | --- | --- | --- |
| No binding | Evaluate and commit the first reserve outcome. | Reject missing reservation. | Reject missing reservation. |
| `REJECTED` binding | Replay the stored rejection. | Reject missing reservation. | Reject missing reservation. |
| `RESERVED` | Return success for the existing hold. | Move to `COMMITTED`. | Move to `RELEASED`. |
| `COMMITTED` | Return success for the existing checkout. | Return success for the completed commit. | Reject the transition. |
| `RELEASED` | Reject reuse of the reservation. | Reject the transition. | Return success for the completed release. |

A replay that returns success without a state transition adds no history or
counter movement. A matching reserve replay can succeed after the sale ends.
The sale-claim unique index still protects the invariant if an insert fails.
Roll back that transaction before reconsidering the claim under the same
locks. Persist a business rejection only when the checks establish it.

## Concurrency and recovery

```mermaid
sequenceDiagram
    participant A as First reserve request
    participant B as Identical request for the same cart
    participant D as PostgreSQL

    A->>D: Acquire cart advisory lock
    B->>D: Request the same cart advisory lock
    Note over B,D: Second transaction waits
    A->>D: Read binding and lock stock rows
    A->>D: Commit reserve outcome and any stock movements
    D-->>B: Grant lock after commit
    B->>D: Read the committed binding
    D-->>B: Replay success or the stored rejection
```

Different carts take different advisory locks. On shared stock, the later
transaction sees the counters after the earlier one commits. Guarded updates
move only available stock and preserve all-or-nothing behavior for mixed
carts. PostgreSQL enforces nonnegative counters and
`reserved_quantity + sold_quantity <= quantity_limit`. The partial unique
index `stock_reservations_active_user_sale_item_key` protects the one-unit
claim across carts. It indexes `(user_id, flash_sale_item_id)` for sale items
in `RESERVED` or `COMMITTED`. Keep these constraints in Flyway.

| Sale reservation outcome | Error code |
| --- | --- |
| Allocation has yet to arrive | `FLASH_SALE_NOT_READY` |
| Before start or at/after end | `FLASH_SALE_NOT_ACTIVE` or `FLASH_SALE_ENDED` |
| Allocation exhausted | `FLASH_SALE_SOLD_OUT` |
| Quantity exceeds one or the user already has a claim | `FLASH_SALE_QUANTITY_EXCEEDED` or `FLASH_SALE_LIMIT_REACHED` |

Check base stock first. Missing or insufficient base stock may surface
before a sale-specific rejection. See
[checkout recovery](../workflows/checkout-architecture.md#durable-progress-and-recovery)
for how Cart handles definite rejections and uncertain outcomes.

## Phase 2 verification

| Scenario | Evidence |
| --- | --- |
| Projection and replay | Consume both events and check the marker, base rows, allocations, and `INITIALIZE` movements. Include zero initial quantity. Redeliver concurrently and after stock use. Changed content and a failed multi-SKU write preserve prior data and leave no partial projection. Replay after recovery. |
| Readiness | With base stock loaded and the sale allocation pending, return `FLASH_SALE_NOT_READY`. |
| Regular and sale stock | Reserve and commit a mixed cart. Verify base and sale counters, reservation states, and one history entry per real transition. |
| Atomic rejection | Make one item in a mixed cart ineligible. Commit the rejection with no reservation rows, counter changes, or history. Fail a commit or release mid-operation and verify no partial movement. |
| Durable rejection | Race matching requests and lose the first rejection response. Retry after stock becomes available and verify the same code and message, with no stock movement. |
| Database failure | Fail a database write before commit. Verify no binding or movement remains. Retry the original request after recovery. |
| Last-unit and account races | Race identical reservations for the same cart against the last unit. Both succeed with one counter movement. Race different carts against the last base unit and sale capacity. Race the same user through different carts and confirm one claim per sale item. |
| Replay and conflict | Retry reserve, commit, and release after a lost response, including reordered and equivalent duplicate SKU lines. Check exact counters and history. Reject an added or missing SKU, changed user or checkout identity, changed quantity, conflicting sale context, and the opposite terminal transition. |
| Checkout binding race | Race two carts with one checkout ID and disjoint SKU sets. At most one binds the checkout ID. The loser cannot alter the original outcome or move stock. |
| Sale boundaries | Verify start is inclusive and end is exclusive. A new reserve that waits on a lock past the sale end is rejected. A reservation accepted before expiry can still commit. |
| gRPC contract | Call Inventory using generated stubs and check valid replies, definite rejections, and an unavailable dependency. |

[Consumer contract and recovery checks](../contracts/event-contracts-and-delivery.md#phase-2-verification) ·
[Checkout integration checks](cart-service-design.md#phase-4-verification)
