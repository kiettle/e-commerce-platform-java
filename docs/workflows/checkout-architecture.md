# Checkout architecture

Cart coordinates checkout through Product, Inventory, and Order gRPC calls.
Each service commits to its own database. Checkout completes when a verified
order exists and Inventory has committed the stock.

[Cart design](../services/cart-service-design.md) ·
[Inventory design](../services/inventory-service-design.md) ·
[Order design](../services/order-service-design.md) ·
[Gateway REST contract](../services/gateway-design.md#public-rest-contract)

## Entry points and identities

The client keeps its UUID v4 idempotency key after a timeout or pending result.
Cart freezes the item snapshot and saves the checkout UUID and
[version 1 fingerprint](../services/order-service-design.md#checkout-request-hash).
Order create, lookup, and abort share that checkout UUID. For every stock operation,
Cart sends the original checkout, cart, and user IDs and the complete item
set with quantities and applicable sale IDs.

## Successful checkout

```mermaid
sequenceDiagram
    participant C as Client
    participant G as Gateway
    participant Cart as Cart
    participant P as Product
    participant I as Inventory
    participant O as Order

    C->>G: POST checkout with Idempotency-Key
    G->>Cart: CheckoutCart with authenticated user ID, cart ID, and key
    Cart->>Cart: Freeze attempt and save VALIDATE_CATALOG
    Cart->>P: ValidateCheckoutEligibility for the complete SKU set
    P-->>Cart: Eligible
    Cart->>Cart: Save RESERVE_STOCK
    Cart->>I: ReserveStock
    I-->>Cart: Reservation committed
    Cart->>Cart: Save STOCK_RESERVED and CHECK_ORDER
    Cart->>O: CreateOrder with checkout identity and snapshot hash
    O-->>Cart: Return full committed order identity
    Cart->>Cart: Verify identity and save ORDER_CONFIRMED and COMMIT_STOCK
    Cart->>I: CommitStock
    I-->>Cart: Reservation finalized
    Cart->>Cart: Save STOCK_COMMITTED and complete attempt and cart
    Cart-->>G: Checkout ID, order ID, and cart
    G-->>C: 200 OK
```

Cart commits each action before the next RPC. Once Product validates the
frozen item set and Cart durably advances to `RESERVE_STOCK`, later
catalog changes leave that checkout valid. Recovery keeps the captured
price and never repeats catalog validation after this boundary. Inventory
still enforces availability and the sale window when reserving.

## Durable progress and recovery

| Progress | Stored action | Retry or next step |
| --- | --- | --- |
| `STARTED` | `VALIDATE_CATALOG` | Validate the frozen SKU set in one Product RPC. A definite ineligibility result ends checkout before any stock operation. A timeout or unavailable dependency keeps this action pending. |
| `STARTED`, catalog accepted | `RESERVE_STOCK` | Retry the original request after uncertainty. End checkout on Inventory's durable rejection for that request. Recognized sale errors map to HTTP `409`, and a generic reserve rejection maps to `400`. |
| `STOCK_RESERVED` | `CHECK_ORDER` | Create with the frozen snapshot. On recovery, look up by checkout ID. A matching `CREATED` permits commit. `NOT_FOUND` allows another idempotent create. A matching, typed `REJECTED` starts the abort path. |
| `COMPENSATING` | `ABORT_ORDER` | Retry `AbortOrderCreation` with the frozen identity. Verified `CREATED` permits commit. Verified `ABORTED` permits release. Hold stock while abort is uncertain. |
| `ORDER_CONFIRMED` | `COMMIT_STOCK` | Use the saved verified order ID and original reservation. Retry an uncertain commit. |
| `STOCK_COMMITTED` | `COMPLETE_CART` | Retry only the local transaction that completes the cart and attempt. |
| `COMPENSATING` | `RELEASE_STOCK` | Retry the original release until confirmed, then persist terminal failure. |
| `COMPLETED` or `FAILED` | None | Replay the durable result or terminal business error. |

Retryable uncertainty records `RECONCILIATION_REQUIRED` with the saved
action. An Order integrity conflict records `INVESTIGATION_REQUIRED`,
retains `CHECK_ORDER` or `ABORT_ORDER` for context, and stops both retry paths
until resolved. [Cart worker and fencing](../services/cart-service-design.md#retry-and-worker-leases)

### Order identity conflicts

Verify checkout ID, cart ID, user ID, request hash, and hash version against
the frozen attempt for every Order outcome. Require a valid response shape.
`CREATED` includes a positive order ID and `CREATED` order status, while
`ABORTED` carries neither. A mismatched or incomplete
identity, `ALREADY_EXISTS`, or stored-identity `FAILED_PRECONDITION` parks the
attempt with stock held. An unexpected outcome, including `ABORTED` while
checking Order outside the compensation path, also requires investigation.
A bare `INVALID_ARGUMENT` is a protocol error and cannot start compensation.
[Order result semantics](../services/order-service-design.md#grpc-contract)

### Compensation safety

A verified `REJECTED` from create is the definitive business rejection that
starts compensation. Atomically save the original business error and
conditionally advance to `COMPENSATING` with `ABORT_ORDER` before calling
Order. Schedule no further creates after this transition. Order's durable
decision protects the checkout from creates already authorized under
`CHECK_ORDER`. Recheck the current action and claim before authorizing a
create, including after an empty lookup.

- A verified `CREATED` from abort means creation won. Save the order ID,
  clear the saved rejection, and conditionally advance to `COMMIT_STOCK`.
- A verified `ABORTED` from abort excludes in-flight and future creates.
  Conditionally persist `RELEASE_STOCK` before calling Inventory. After
  confirmed release, mark checkout `FAILED` and cart `ABANDONED` atomically.
  Same-key replay returns the saved business error.
- A lost or uncertain abort response keeps `ABORT_ORDER` and stock reserved.
  A conflicting identity parks the attempt for investigation.

Timeouts and unavailability during creation keep `CHECK_ORDER` retryable
with stock held. An empty lookup or an expired lease supplies no authority to
abort or release. A stale worker result cannot change the durable action.

### Lost order response

```mermaid
sequenceDiagram
    participant C as Client
    participant G as Gateway
    participant Cart as Cart
    participant I as Inventory
    participant O as Order

    Note over Cart,I: Stock is reserved and CHECK_ORDER is durable
    Cart->>O: CreateOrder with checkout identity
    O->>O: Commit order and items
    O-->>Cart: Response lost
    Cart->>Cart: Record RECONCILIATION_REQUIRED and keep CHECK_ORDER
    Cart-->>G: Durable pending checkout
    G-->>C: 202 Accepted
    C->>G: Retry POST with the same key
    G->>Cart: Resume existing attempt
    Cart->>O: GetOrderByCheckoutId
    O-->>Cart: Full committed order identity
    Cart->>Cart: Verify identity and save COMMIT_STOCK
    Cart->>I: CommitStock
    I-->>Cart: Reservation finalized
    Cart->>Cart: Complete attempt and cart
    Cart-->>G: Completed with original order ID
    G-->>C: 200 OK
```

## HTTP outcome and client behavior

| Outcome | Client behavior |
| --- | --- |
| POST `200` | Show the completed receipt. |
| POST `202` | Show the durable pending or investigation status. Preserve the key and use the checkout ID for status reads. A parked attempt stays pending on same-key replay. |
| POST `503` or `504` | Preserve the key and retry with it. |
| POST `400` or `409` | Show the business error. A new key cannot replace an existing attempt for that cart. |
| GET `200` for an owned attempt | Display durable status and any sanitized error. The read leaves state unchanged. |

The storefront keeps the key across reloads in the same tab and offers an
explicit retry for pending checkout. See
[Gateway response shapes](../services/gateway-design.md#checkout-deadlines-and-errors).

## Verification

Verify recovery through Cart gRPC in Phase 4. In Phase 7, repeat across the
running stack, including Cart restart with only status reads and a separate
same-key POST retry. See [failure and restart checks](../development/verification-and-demo-guide.md#inject-failures-and-verify-recovery).
