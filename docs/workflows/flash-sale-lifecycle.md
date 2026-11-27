# Flash-sale lifecycle

[Product sale rules](../services/product-service-design.md#flash-sales) ·
[Inventory sale rules](../services/inventory-service-design.md#reserve-stock) ·
[Event delivery](../contracts/event-contracts-and-delivery.md)

## Publish and initialize the sale allocation

```mermaid
sequenceDiagram
    participant A as Admin
    participant G as Gateway
    participant P as Product
    participant K as Kafka
    participant I as Inventory

    A->>G: POST /api/flash-sales/:flashSaleId/schedule
    G->>P: ScheduleFlashSale after ADMIN authorization
    P->>P: Commit schedule and outbox event
    P-->>G: Return scheduled definition
    G-->>A: 201 Created
    P->>K: Publish FlashSaleScheduled keyed by sale ID
    par Record publication
        K-->>P: Acknowledge publish
        P->>P: Mark event PUBLISHED
    and Project allocation
        K-->>I: Deliver FlashSaleScheduled
        I->>I: Commit marker and all sale-stock rows
        I-->>K: Allow consumer offset to advance
    end
```

Product acknowledges scheduling once the frozen definition and outbox event
commit. The event supplies allocation data. Product keeps the captured prices
and blocks changes to participating regular prices until the sale ends. Base
stock and sale allocations arrive independently. A sale reservation requires
both.

## Pricing and checkout

Product selects an effective price when Cart requests an eligible SKU's
snapshot. At checkout, Cart validates catalog eligibility and uses the
captured price and sale context. A regular-price line keeps that price when a
sale starts. Cart's
[price-context rules](../services/cart-service-design.md#add-an-item-or-increment-its-quantity)
govern adding the same SKU at a different price.

Product uses its application clock for pricing. Inventory samples PostgreSQL
`clock_timestamp()` after acquiring all required locks for a new reservation.
Both use `[startsAt, endsAt)`. Inventory rejects an expired sale snapshot at
reservation, and Cart preserves its captured price. An accepted reservation
can finish after the window closes. See [checkout recovery](checkout-architecture.md#durable-progress-and-recovery)
for uncertain outcomes.

In Phase 4, verify through Cart gRPC that checkout reports
`FLASH_SALE_NOT_READY` when the base stock exists and the sale allocation
is pending. With both projections in place, complete a sale checkout.
