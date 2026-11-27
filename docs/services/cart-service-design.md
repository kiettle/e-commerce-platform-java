# Cart Service design

Cart owns active carts, item pricing snapshots, checkout attempts, and the
reconciliation worker in `cart_db`. Product supplies effective SKU prices.
Product also validates catalog eligibility. Inventory decides whether stock
can be reserved, and Order creates the final
order. [Project foundation](../development/project-foundation-and-local-development.md) · [Checkout architecture](../workflows/checkout-architecture.md)

## API contract

Gateway forwards the authenticated user ID. Cart enforces ownership for
item mutations, checkout starts, and status reads. Define these RPCs on
`cart.CartService`. [Public REST mapping](gateway-design.md#public-rest-contract)

| RPC | Behavior |
| --- | --- |
| `GetActiveCart` | Return the user's active cart, creating an empty one when needed. |
| `AddCartItem` | Add the requested SKU and positive quantity or increment a matching item. Return the updated cart. |
| `UpdateCartItem` | Set the absolute quantity. An explicit `0` removes the item. Return the updated cart. |
| `DeleteCartItem` | Remove the owned item and return the cart. |
| `CheckoutCart` | Accept the cart ID and a UUID v4 idempotency key. Return the `completed` or `pending` result through a Protobuf `oneof`. |
| `GetCheckoutStatus` | Return the owned attempt's status, cart ID, nullable order ID, sanitized error, and timestamps. Keep lease, retry, hash, and internal error data private. The read leaves state unchanged. |

Follow the [shared boundary types](../architecture/service-architecture.md#shared-boundary-types).
Check presence for both optional quantity fields. An omitted quantity is
invalid, and zero is valid only for update.

| Outcome | gRPC status |
| --- | --- |
| Invalid quantity, total outside the supported range, or mutation on a frozen or terminal cart | `INVALID_ARGUMENT` |
| Unknown SKU or missing or non-owned cart, item, or checkout attempt | `NOT_FOUND` |
| Add under a different pricing context | `FAILED_PRECONDITION` with `CART_ITEM_PRICING_CHANGED` |
| Quantity exceeds the stored flash-sale limit | `FAILED_PRECONDITION` with `FLASH_SALE_QUANTITY_EXCEEDED` |
| Ineligible catalog item on add or new checkout | `FAILED_PRECONDITION` with `CATALOG_ITEM_INELIGIBLE` |
| Product snapshot dependency unavailable | `UNAVAILABLE` |

## Persistence and cart lifecycle

| Table | Cart-owned data and constraints |
| --- | --- |
| `carts` | User ID, state, and timestamps. The partial unique index on `user_id` for `ACTIVE` rows allows one active cart per user. |
| `cart_items` | SKU and price snapshots, sale context, and quantity. A unique `(cart_id, product_sku_id)` key allows one line per SKU. |
| `checkout_attempts` | One attempt per cart. Stores a user-scoped idempotency key, frozen JSON snapshot, request hash and version, progress, and recovery metadata. |

`ACTIVE` carts support edits until a checkout attempt is created. When
checkout succeeds, Cart stores `CHECKED_OUT`. A definitive checkout failure
ends in `ABANDONED`. Both terminal states are retained as history and allow
the next active cart to be created. Product, user, and order IDs are references
to other services. [Database design](../database/database-design.dbml)

For active-cart acquisition, first load the user's active row and insert when
absent. The unique index protects concurrent inserts. Handle a conflict on that specific index by reading the winner after rollback.
If it has already become terminal, repeat the acquisition. This gives two
concurrent callers the same active cart when they race to create it.

## Add an item or increment its quantity

```mermaid
sequenceDiagram
    participant C as Customer
    participant G as Gateway
    participant Cart as Cart
    participant P as Product
    participant D as Cart database

    C->>G: POST /api/cart-items with SKU and quantity
    G->>Cart: AddCartItem with authenticated user ID
    Cart->>P: GetProductSkuSnapshot
    P-->>Cart: Eligible SKU with effective price and sale context
    Cart->>D: Load or create active cart
    Cart->>D: Lock cart, check mutability, and write item
    D-->>Cart: Commit and return updated cart
    Cart-->>G: Cart with stored snapshot and totals
    G-->>C: 201 Created
```

1. Validate the user, SKU, and quantity. Call Product before opening the cart
   mutation transaction. The customer sends the SKU and quantity. Product
   checks catalog eligibility and selects the effective unit price and sale
   context. A definitive rejection leaves the cart unchanged.
2. Load or create the active cart. In a local transaction, lock the cart row,
   confirm it is active, and check for an existing checkout attempt.
3. For a new line, store the item and price fields from the
   [Product snapshot](product-service-design.md#effective-price-snapshot) and
   the requested quantity. Product retains ownership of lifecycle statuses.
   For an existing line, compare price source, effective and regular price,
   sale and sale-item IDs, sale end time, and the per-user cap. If they match,
   increment quantity using the existing snapshot. If they differ, return
   the pricing conflict. The customer can remove and re-add to accept the
   current price while the cart is editable.
4. Enforce the sale cap on the requested and resulting quantities. Validate
   the resulting subtotal and total under the same cart lock before writing
   the mutation, then return the updated cart. Each successful add applies its increment, so sending the
   same add again can increment twice. The checkout key belongs to checkout.

Compute each subtotal from the captured price and quantity and sum with
exact `BigDecimal` arithmetic. Reject amount or quantity overflow before
persisting an add or quantity update. Return lines in item ID order.
An empty cart has total `"0.00"` in REST.

## Update, remove, and freeze

- For update and removal, find the item scoped to the authenticated user and
  acquire the parent cart lock. Read the current row under that lock before
  mutating it so a concurrent deletion resolves as `404`. Require an active,
  unfrozen cart. An absolute quantity update uses the stored snapshot and
  checks the sale limit and resulting cart total. Delete and update-to-zero
  both remove the line.
- Cart reads and edits use the stored price. A sale item can still display its
  captured price after `saleEndsAt`. Inventory validates current availability,
  the sale window, and the per-user claim when checkout reserves stock.
  [Flash-sale lifecycle](../workflows/flash-sale-lifecycle.md) · [Inventory design](inventory-service-design.md)
- Checkout acquisition uses the same cart row lock as item mutation. A mutation
  that commits first is included in the checkout snapshot. If checkout freezes
  the cart first, the subsequent mutation is rejected. The attempt row is the
  freeze marker even while the cart still has status `ACTIVE`.

## Checkout attempt and worker

Look up an existing attempt by `(user_id, idempotency_key)` before validating
the cart's current state. Enforce a unique key per user and a unique attempt
per cart. Reusing the key for another cart, or sending a different key for a
cart with an attempt, returns HTTP `409` through Gateway.

For a new attempt, lock the owned, active cart. Require nonempty items and
validate the frozen snapshot and totals before any reservation. In one
transaction, generate the checkout UUID, freeze the items, and persist the
[version 1 fingerprint](order-service-design.md#checkout-request-hash),
`STARTED`, and `VALIDATE_CATALOG`. Every resume uses the stored identity and
snapshot. Retain terminal attempts for same-key replay.

Commit local state before each RPC. Finish the cart and attempt in one
transaction as `CHECKED_OUT`/`COMPLETED` or `ABANDONED`/`FAILED`.
Store `failure_code`, sanitized `failure_message`, and the canonical gRPC
`failure_status` for terminal replay. On the [compensation path](../workflows/checkout-architecture.md#compensation-safety),
save the original rejection with `ABORT_ORDER` and retain it through release.
Clear it if creation wins or the attempt is parked for investigation. Expose
the terminal error only after confirmed release. Same-key replay returns the
original result or error. Status reads expose only sanitized information.

### Retry and worker leases

- Workers claim bounded batches of due attempts with `FOR UPDATE SKIP LOCKED`.
  Save a fresh lease token and expiry and commit before making RPCs. Same-key
  callers claim eligible attempts conditionally and use the same handler.
- Advance the revision at claim and on each state write. Accept results only
  for the expected revision, action, and current unexpired lease. An RPC can
  outlive its lease, so retries keep the same downstream identities. Only
  the winning conditional transition can authorize `ABORT_ORDER`,
  `COMMIT_STOCK`, or `RELEASE_STOCK`.
- After automatic retries are exhausted, keep the action pending. A same-key
  request may try one due action under the same backoff without resetting the
  worker budget. Parked integrity conflicts require investigation before either
  retry path can resume.

| Setting | Initial configurable default |
| --- | --- |
| Automatic reconciliation attempts | 10 per pending action |
| Backoff | 1 second initial, multiplier 2, maximum 60 seconds, jitter enabled |
| Worker polling and maximum batch | 1 second, 20 attempts |
| Downstream RPC deadline and claim lease | 5 seconds per RPC, 60 seconds per claim |

Claim only work that fits within the lease, including Order lookup and create.
Reclaim expired leases and reset the retry budget on durable action progress.
[Checkout recovery actions](../workflows/checkout-architecture.md#durable-progress-and-recovery)

## Phase 4 verification

Exercise Cart gRPC against Product, Inventory, and Order. Seed each test
with matching Product, Inventory, Cart, and Order state. Inventory reservations
use cart IDs, so reset correlated fixture data together.
Repeat the public API checks through [Gateway in Phase 5](gateway-design.md#phase-5-verification).

| Check | Expected evidence |
| --- | --- |
| gRPC contract | Verify the six RPCs directly. Check missing quantity, explicit zero on update, owner scoping, and both checkout response variants. |
| Price snapshot and quantities | Reject ineligible adds, invalid amounts, and over-limit subtotals or totals without a cart write. Verify exact totals, increments, the sale cap, pricing conflicts, and removal via zero or delete. |
| Concurrent mutation | Concurrent initial reads return one active cart. Race mutation against checkout and verify a complete frozen snapshot or a rejected mutation. |
| Catalog validation | Reject a new attempt containing an ineligible SKU before reservation. Retry uncertain validation. Change status after acceptance and verify recovery uses the frozen price without revalidating catalog. |
| Concurrent recovery | Race a worker and a same-key request. A stale result cannot change progress or cause a contradictory stock action. Verify retry exhaustion and parked conflicts remain distinguishable. |
| Reserve outcome | Delay a reserve reply across a timeout or worker handoff. Only a durable matching rejection ends checkout before Order, and later retries cannot reserve for that attempt. |
| Order outcomes and replay | A timeout or empty lookup retains the hold. A definite create rejection records `ABORT_ORDER`. Confirmed abort permits release, and a matching created order permits commit. An ambiguous abort response retains the hold and retries the same action. Park identity conflicts. Replay terminal errors with the same code, classification, and message. |
| Restart during compensation | Restart Cart during `ABORT_ORDER` and after recording `RELEASE_STOCK`. Resume the saved action and verify one release with the original terminal business error. A stale result cannot authorize a second or opposite stock action. |
| Checkout replay and restart | Race same-key and different-key requests. A same-key retry returns the original checkout and order IDs. Restart Cart during a recoverable checkout and verify through gRPC status reads that the worker finishes without a checkout retry. |
