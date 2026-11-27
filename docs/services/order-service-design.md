# Spring Boot Order Service design

Order owns checkout-only creation, immutable item snapshots, totals, and the
decision to create or abort for each checkout. Cart coordinates recovery and
Inventory owns stock. Checkout completes when the order exists and Inventory
has committed stock. Payment, shipping, cancellation, refunds, and delivery
tracking are deferred.

## gRPC contract

Generate Java stubs from [order.proto](../../contracts/grpc-contracts/src/main/proto/order.proto).
`CreateOrder` and `AbortOrderCreation` take the checkout identity: a canonical
lowercase UUID v4 checkout ID, positive `int64` cart and user IDs, a
64-character lowercase hexadecimal request hash, and explicit hash version
`1`. Create also takes the frozen items. `GetOrderByCheckoutId` takes the
checkout ID. Abort is an internal decision that permanently prevents
creation if it wins.

Each successful RPC returns the complete checkout identity and a present,
non-`UNSPECIFIED` outcome. Validate the stored order against the decision
before returning it. Rejection details appear only with `REJECTED`.

| Outcome | Response |
| --- | --- |
| `CREATED` | The committed decision has a matching order. Return its positive order ID and status `CREATED`. |
| `ABORTED` | The committed decision prevents creation for this checkout. Order ID and status are absent. |
| `REJECTED` | Create only. Return the verified request identity, stable business code, and sanitized message for a definitive item or total validation rejection, classified as `INVALID_ARGUMENT` for terminal replay. Order ID and status are absent. This outcome commits no decision and does not authorize stock release. |

| Failure | gRPC status |
| --- | --- |
| Malformed input, absent fields required to verify identity or fingerprint, unsupported version, or hash mismatch | `INVALID_ARGUMENT` |
| Existing checkout decision with a different identity | `ALREADY_EXISTS` |
| Lookup finds no decision for a valid checkout ID | `NOT_FOUND` |
| Stored decision or order identity is incomplete or inconsistent | `FAILED_PRECONDITION` |
| Uncertain transaction result or transport failure | `UNAVAILABLE` or `DEADLINE_EXCEEDED` |

Cart starts compensation on a matching typed `REJECTED`. An empty lookup
means this read saw no committed decision. See the
[checkout workflow](../workflows/checkout-architecture.md#order-identity-conflicts)
for recovery and stock actions.

## Creation and persistence

The `order_checkout_decisions` primary key is the checkout ID. It stores the
full checkout identity, terminal `CREATED` or `ABORTED` decision, and the
order ID for `CREATED`. Retain both decisions for the initial scope. Each
decision is immutable. Absence means creation or abort can still win.

Require at least one item, positive product IDs, unique positive SKU IDs,
and positive quantities. Validate the frozen product names and SKU codes
against [Product's text rules](product-service-design.md#names-and-sku-codes)
before persisting. Preserve the supplied snapshot strings when computing the
fingerprint. Both prices are required. A `REGULAR` item has equal applied and
regular prices and all sale fields absent.
A `FLASH_SALE` item has quantity one, a lower applied price, positive sale
and sale-item IDs, and a valid millisecond-precision Protobuf `Timestamp` for
the sale end.
Order persists the frozen snapshot. Inventory applies the sale-window rule
during reservation.

Convert cents exactly with `BigDecimal.valueOf(minorUnits, 2)`. Multiply the
applied price by quantity and sum the subtotals with `BigDecimal`. Validate
unit prices, subtotals, and the order total before persisting. Follow the
[shared money rules](../architecture/service-architecture.md#shared-boundary-types).

### Create and abort transaction protocol

Use local PostgreSQL `READ COMMITTED` transactions. After validating the
identity and recomputing the create fingerprint, resolve any existing decision
with a locked read and compare its full identity. If no decision exists and
the create has a definitive business validation rejection, return
`REJECTED`. Otherwise, stage an uncommitted order header using
`INSERT ... ON CONFLICT (checkout_id) DO NOTHING RETURNING id`. If another
create won the header key, read the committed decision in a fresh statement
with `FOR UPDATE`. An order header without a matching decision is an
integrity failure.

Create claims the decision by inserting `CREATED` with the staged order ID.
Abort validates the supplied identity and tries to insert `ABORTED`.
Both use `INSERT ... ON CONFLICT (checkout_id) DO NOTHING` on the decision
table. The unique key coordinates transactions even when the row starts
absent. After a conflict, use a fresh `SELECT ... FOR UPDATE` to read the
winner and verify identity. A losing create rolls back its staged header
before returning the outcome or conflict. Abort acquires no order-header
lock. It reads the committed immutable order when the winner is `CREATED`.

When create claims the decision, insert the verified item snapshots and
commit the header, decision, and items together. A failed write rolls back
all of them. Return a new decision only after commit. Matching retries
return the same decision and conflicting identities leave it intact. Lookup
reads the committed decision and associated order together.
[Planned database schema](../database/database-design.dbml)

## Checkout request hash

Cart and Order share this version `1` projection. Hash the UTF-8 bytes of
[RFC 8785 canonical JSON](https://www.rfc-editor.org/rfc/rfc8785.html) with
SHA-256 and encode the digest in lowercase hexadecimal. The request must
explicitly carry version `1`, which is included in the projection. The checkout
ID also serves as the database idempotency key.

| Scope | Properties |
| --- | --- |
| Request | `cartId`, `checkoutId`, `items`, `userId`, `version` |
| Item | `flashSaleId`, `flashSaleItemId`, `imageUrl`, `price`, `priceSource`, `productId`, `productName`, `productSkuId`, `quantity`, `regularPrice`, `saleEndsAt`, `skuCode` |

Reject duplicate SKU IDs before fingerprinting. Sort items by ascending numeric
SKU ID, then let JCS sort object properties and preserve array order. Write
entity IDs as decimal strings without leading zeros, checkout ID as the
canonical UUID string, prices as decimal strings with exactly two fractional
digits, and quantity and version as integers. Preserve the exact validated
snapshot strings. Represent omitted `imageUrl` and inapplicable sale fields as
JSON `null` and use UTC with exactly three fractional digits and `Z` for
`saleEndsAt`. The supplied hash, derived totals, and database-generated fields
are outside the projection.

### Test vectors

Hash each block without a trailing newline.

```json
{"cartId":"20","checkoutId":"3b41f472-6bcc-4f6d-8936-4072a849a94f","items":[{"flashSaleId":null,"flashSaleItemId":null,"imageUrl":null,"price":"19.90","priceSource":"REGULAR","productId":"200","productName":"Example","productSkuId":"100","quantity":2,"regularPrice":"19.90","saleEndsAt":null,"skuCode":"SKU-100"}],"userId":"10","version":1}
```

SHA-256 `5d15b1f358301967f1e3b56c5b84e1c1d476fda49e3807ba30f140d89b5f3889`

```json
{"cartId":"20","checkoutId":"380d30f1-f710-47f1-9319-7eb1a15365d8","items":[{"flashSaleId":null,"flashSaleItemId":null,"imageUrl":"https://example.test/hub.png","price":"19.90","priceSource":"REGULAR","productId":"102","productName":"USB-C \"Hub\"","productSkuId":"2","quantity":2,"regularPrice":"19.90","saleEndsAt":null,"skuCode":"HUB-2"},{"flashSaleId":"10","flashSaleItemId":"501","imageUrl":null,"price":"19.90","priceSource":"FLASH_SALE","productId":"1101","productName":"Wireless Keyboard","productSkuId":"1001","quantity":1,"regularPrice":"39.90","saleEndsAt":"2026-09-20T04:00:00.000Z","skuCode":"KB-BLACK"}],"userId":"9007199254740993","version":1}
```

SHA-256 `98f82ae30bbdad86c87fe9dca4f2b9a47ddbc1229b047bcce1d4708ceda55e5c`

## Acceptance checks

| Level | Pass condition |
| --- | --- |
| Unit | Match both golden vectors in Cart and Order. Reordering items preserves the digest. Vary every projected business field with valid fixtures and check coverage. Reject duplicate SKUs before hashing. Verify exact cent conversion and price, subtotal, and total bounds. |
| gRPC contract | Verify full identity and outcome on all three RPCs. Check missing fields, oversized item names or codes, invalid money and sale context, flash-sale quantity greater than one, sub-millisecond timestamps, unsupported versions, and bad fingerprints. Distinguish business `REJECTED`, identity conflict, and stored integrity failure. |
| Create and abort | Test create first, abort first, and concurrent create/abort. Assert one terminal decision. `CREATED` always returns the matching order and `ABORTED` leaves no order and prevents later create. Retrying a matching abort or losing its reply returns the durable outcome. |
| Atomicity and replay | Concurrent matching creates return one order and item set. A failed item insert leaves no order, items, or `CREATED` decision. A conflicting create or abort leaves the winner intact. Lookup finds the committed identity after a lost create reply. |

[Cross-service lost-reply and replay checks](../development/verification-and-demo-guide.md#inject-failures-and-verify-recovery)
