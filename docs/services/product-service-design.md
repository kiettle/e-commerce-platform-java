# Product Service design

Product owns categories, products, SKUs, flash-sale definitions, effective
prices, and the outbox in `product_db`. Inventory owns stock and allocations.
Cart obtains price snapshots from Product and stores them for checkout.
Phase 1 exercises Product gRPC and Kafka with PostgreSQL. Gateway and
Inventory integrate in their own milestones.

[Planned schema](../database/database-design.dbml) ·
[Event contract and outbox policy](../contracts/event-contracts-and-delivery.md) ·
[Public REST and authorization](gateway-design.md#public-rest-contract) ·
[Shared boundary types](../architecture/service-architecture.md#shared-boundary-types)

## Catalog operations

Define Product's RPCs in `contracts/grpc-contracts/src/main/proto/product.proto`
during Phase 1. Gateway requires `ADMIN` for catalog and sale mutations.
Both roles can browse categories and products. Product applies visibility
rules using the authenticated role forwarded by Gateway on private gRPC calls.

| RPC | Behavior |
| --- | --- |
| `CreateCategory` | Accept a name and optional slug. Normalize and validate it before persisting. Return the category ID, name, and stored slug. |
| `ListCategories` | Return categories ordered by ID. |
| `CreateProduct` | Accept the category ID, seller ID supplied by the administrator, product fields, and at least one SKU. Return the product and persisted SKU IDs. |
| `SearchProducts` | Return `items`, `page`, `limit`, and `total` using the search filters and visibility below. |
| `UpdateProduct` | Apply the supplied product fields and SKU changes atomically. Identify each existing SKU by ID. |
| `DeleteProduct` | Mark the product `DELETED` and return it. Keep the product and its SKU rows. |
| `GetProductSkuSnapshot` | Return the effective price snapshot for an eligible SKU. |
| `ValidateCheckoutEligibility` | Validate the complete set of checkout SKU IDs for Cart before its first reservation. |

### Names and SKU codes

Category, product, and flash-sale names must be nonblank and at most 255
Unicode code points. Preserve the supplied name. For SKU codes, use Java
`String.strip()` before checking for blank values, length, and duplicates.
Codes are case-sensitive, unique within a product, and immutable after
creation. Persist and publish the exact normalized code.

Use Java's whitespace rules consistently for stripping and blank checks.
Count Unicode code points on the value to be stored to match
PostgreSQL UTF-8 `varchar(255)`. Reject malformed Unicode and NUL.

### Category slugs

Use the category name as the slug input when the slug is omitted. Strip
leading and trailing whitespace, lowercase using `Locale.ROOT`, and replace
each run of Java whitespace (`\p{javaWhitespace}`) with one hyphen. The
normalized slug must be 1–255 characters and match `[a-z0-9]+(?:-[a-z0-9]+)*`.
An explicit blank or invalid slug returns `INVALID_ARGUMENT`. Enforce global
uniqueness on the normalized value in PostgreSQL. Duplicate slugs return
`ALREADY_EXISTS` (`409` through Gateway) without adding suffixes.

### Creation and lifecycle

Require an existing category, positive category and seller IDs, and at least
one SKU. Each SKU requires a valid code, a regular price under the
[shared money rules](../architecture/service-architecture.md#shared-boundary-types),
and an initial quantity in the range `0` to `2,147,483,647`. Require explicit
price and quantity presence.
Invalid inputs return `INVALID_ARGUMENT`. A missing category returns `NOT_FOUND`.

Category creation writes only its local record. For product creation, enforce
the category foreign key and `(product_id, sku_code)` uniqueness. In one
transaction, insert the product, its SKUs, and a `PENDING` outbox event.
Store initial quantities in the immutable event snapshot. Use aggregate
identity `PRODUCT`, the product ID, and aggregate version `1`. Return
persisted IDs after commit. A failed SKU or outbox write rolls back the entire
creation. Each successful create request allocates a new product ID.

| Entity | Initial states | Transitions |
| --- | --- | --- |
| Product | `ACTIVE` (default), `INACTIVE` | Activate or deactivate between `ACTIVE` and `INACTIVE`. `DeleteProduct` soft-deletes from either to terminal `DELETED`. |
| SKU | `AVAILABLE` (default), `DISABLED` | Enable or disable between `AVAILABLE` and `DISABLED`. Either may transition to terminal `DISCONTINUED`. |

Update only the product name, description, image URL, category, and active
or inactive status, plus the regular price and lifecycle status of its
existing SKUs. Omitted fields keep their values. An explicit clear sets
description or image URL to null. Validate a replacement category when
provided.

Reject duplicate SKU IDs in the same update with `INVALID_ARGUMENT`.
Look up every submitted SKU under the target product. Return `NOT_FOUND`
if any SKU is missing or belongs to another product. Product ID, seller ID,
SKU IDs, and SKU codes are immutable. Apply the entire update atomically.
Reject invalid lifecycle changes with `FAILED_PRECONDITION`. Terminal rows
remain stored and cannot be reactivated. Soft deletion keeps the SKU rows
and makes their parent ineligible for purchase.

Initial quantity is a creation input. Inventory owns actual availability,
and an `AVAILABLE` SKU can have zero stock. Adding SKUs to an existing product
requires a future stock initialization workflow. Stock replenishment belongs
outside Product.
[Stock initialization workflow](../workflows/product-creation-and-stock-initialization.md)

### Search

Search PostgreSQL by literal case-insensitive product-name substring and
optional category ID. Order by ascending product ID. `total` counts all
matches for the chosen filters before pagination. Default to `page = 1` and
`limit = 20`. Require a positive page, a limit of 1–100, and a checked
`(page - 1) * limit` offset of at most 10,000. Pages beyond the results return
an empty `items` list when within that bound. Invalid filter values and
pagination bounds return `INVALID_ARGUMENT`.

Default to `ACTIVE` for both roles. Only `ADMIN` can explicitly request
`INACTIVE`, and searches exclude `DELETED` for both roles. Require a recognized
viewer role and return `PERMISSION_DENIED` for a `USER` requesting `INACTIVE`.
Index `(status, id)` and `(status, category_id, id)` for ordered searches.
Phase 1 uses PostgreSQL alone for search.

### Purchase eligibility

A SKU is eligible only when its product is `ACTIVE` and the SKU is
`AVAILABLE`. Cart's add operation uses `GetProductSkuSnapshot` to check
eligibility and capture the effective price. Product returns `NOT_FOUND`
for an unknown SKU and `FAILED_PRECONDITION` with `CATALOG_ITEM_INELIGIBLE`
for a known but ineligible SKU.

`ValidateCheckoutEligibility` accepts a nonempty set of unique positive
SKU IDs in one request. Return `INVALID_ARGUMENT` for malformed requests.
Validate the whole set with one consistent catalog read. Return success only
when every requested SKU exists and is eligible. Missing or ineligible SKUs
return `FAILED_PRECONDITION` with `CATALOG_ITEM_INELIGIBLE`. A dependency
failure or deadline leaves the outcome uncertain. This RPC checks catalog
status and leaves captured prices intact. The
[checkout workflow](../workflows/checkout-architecture.md#successful-checkout)
defines when Cart durably accepts eligibility and proceeds to reservation.

## Flash sales

| RPC | Behavior |
| --- | --- |
| `CreateFlashSale` | Create a `DRAFT`. Accept an empty item list. Require the positive creator ID forwarded by Gateway from the principal. |
| `UpdateFlashSale` | Replace a draft's name, nullable description, time window, and full item list. |
| `CancelFlashSale` | Cancel a draft and retain its definition and items for admin reads. |
| `ScheduleFlashSale` | Schedule an eligible draft and return the scheduled definition after commit. |
| `ListFlashSales` | List active sales by earliest end or upcoming sales by earliest start. |
| `GetFlashSale` | Return scheduled campaigns, including ended ones, to authenticated callers. Draft and cancelled detail is visible to admins. Gateway forwards the viewer's role. |

A draft accepts up to 100 items. Each item names a distinct SKU, a sale
price, a positive integer stock limit, and `maxQuantityPerUser = 1`. On draft
creation or replacement, resolve each SKU, require `AVAILABLE`, and capture
the regular price. The sale price must be positive and below the captured
regular price. Apply the shared money and timestamp validations. Start must
precede end. A draft replacement supplies the name, time window, and full
item list. Omitted or explicitly cleared description becomes null. Draft
replacement and cancellation lock the sale row and require `DRAFT`.

```mermaid
stateDiagram-v2
    [*] --> DRAFT
    DRAFT --> DRAFT: Replace draft
    DRAFT --> SCHEDULED: Schedule
    DRAFT --> CANCELLED: Cancel draft
```

Scheduling freezes the definition. Changes and cancellation of scheduled
campaigns are deferred. Product uses an injected `Clock` for scheduling,
reads, and pricing. For a stored `SCHEDULED` sale, derive `UPCOMING` before
start, `ACTIVE` in `[startsAt, endsAt)`, and `ENDED` at or after end.

1. In a Product transaction, lock the sale row and require `DRAFT`, 1–100
   items, and a positive duration of at most 24 hours.
2. Lock the selected SKU rows by ascending ID, then take shared locks on
   their product rows by ascending ID. Sample the clock under these locks and
   require at least five minutes of lead time. Require `ACTIVE` products and
   `AVAILABLE` SKUs. Recheck the captured regular prices. A change returns
   `FLASH_SALE_PRICE_CHANGED` and leaves the draft editable.
3. Under those locks, reject a scheduled campaign for the same SKU when
   `existing.startsAt < new.endsAt && existing.endsAt > new.startsAt`.
   Adjacent windows are allowed. SKU locks serialize overlapping schedules for
   different drafts.
4. Update the state to `SCHEDULED` and insert one `FlashSaleScheduled` outbox
   row in the same transaction using aggregate type `FLASH_SALE`, the sale ID,
   and version `1`. An outbox failure leaves the draft unchanged. A repeat or
   concurrent request after success fails the draft-state check.

Catalog updates that write SKU rows take the same SKU locks in ascending ID
order before locking their product rows. Product-only edits lock only the
product. When a regular price changes, check under the SKU lock that no
scheduled campaign for the SKU has `endsAt` later than the current clock
time. A scheduled upcoming or active campaign returns `FAILED_PRECONDITION`
with `FLASH_SALE_PRICE_LOCKED`. Allow the change at or after the end. The shared
lock order ensures scheduling sees a committed price change or the price
update sees a committed schedule.

Gateway maps a missing sale or SKU to `404`, invalid date or time input to
`400`, and a non-draft mutation, overlap, inactive product or SKU, or changed
or locked regular price to `409`. Preserve defined business error codes. The
event carries the sale window and allocation inputs. Prices remain in Product.

## Effective price snapshot

Sample the application clock once per lookup. Read the product, SKU, and
applicable scheduled sale item in one database statement, preferably a join.
Check the two lifecycle statuses and select the sale context from that same
read using `startsAt <= sampledTime < endsAt`.

Return the SKU's regular price when no sale applies. During a sale, use the
applied and captured regular prices from the same sale item. This keeps the
sale price pair coherent if a regular-price update commits after the sale end
between the clock sample and the read. The snapshot includes product and SKU
IDs and lifecycle statuses, name, image URL, SKU code, both prices, price
source, and applicable sale ID, sale-item ID, end time, and per-user cap. Use
`UNKNOWN` for public sale item availability. [Cart snapshot rules](cart-service-design.md#add-an-item-or-increment-its-quantity) ·
[Flash-sale workflow](../workflows/flash-sale-lifecycle.md)

## Phase 1 verification

| Scenario | Evidence |
| --- | --- |
| Category slugs | Verify explicit and name-derived slugs, including `  Home\t Office  ` → `home-office`. Reject a blank or invalid normalized slug. Concurrent creates with the same normalized slug yield one success and one conflict. |
| Names and codes | Reject blank or oversized names and normalized codes. Verify the 255-code-point boundary with supplementary Unicode characters. Padded duplicates fail and case variants remain distinct. Persist and publish identical normalized codes. |
| Catalog and rollback | Create a category and a multi-SKU product with zero initial quantity on an `AVAILABLE` SKU. Check IDs, prices, statuses, and the single outbox snapshot. Fail a SKU or outbox write and verify rollback. Reject omitted quantity and zero, negative, excessive, or over-precision prices. |
| Catalog updates and eligibility | Reject duplicate SKU entries, foreign SKUs, and invalid category references without partial writes. Verify omission versus explicit clear. Exercise lifecycle transitions, terminal-state protection, immutable fields, and single-SKU and bulk eligibility. |
| Search | Check literal case-insensitive names, category, role-based visibility, deterministic page ordering, matching totals, defaults, and page bounds. |
| Draft rules | Verify replacement, cancellation, the item bounds, five-minute lead time, 24-hour duration, and rejection of finer-than-millisecond input. A changed regular price leaves the draft editable. |
| Scheduling race | Concurrent schedules of one draft commit one event. Overlapping campaigns for one SKU allow one winner. Adjacent windows both schedule. An outbox failure leaves the sale in `DRAFT`. |
| Price window and updates | Verify regular pricing before start, sale pricing exactly at start, and regular pricing exactly at end. Race scheduling with a price update. If scheduling wins, the update conflicts until the end. If the update wins, scheduling detects the changed price. |
| Snapshot consistency | Race snapshots with price updates and lifecycle changes. Assert an eligible coherent snapshot or the ineligible outcome. Delay the read across sale end after sampling time and verify an active sale uses one captured price pair. |
| Broker outage | Product creation and scheduling commit during the outage. Restore Kafka and verify publication of the saved events without repeating the business requests. |

[Wire and publisher checks](../contracts/event-contracts-and-delivery.md#phase-1-verification) ·
[Authorization checks in Phase 5](gateway-design.md#phase-5-verification)
