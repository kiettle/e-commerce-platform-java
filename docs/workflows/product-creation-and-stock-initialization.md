# Product creation and stock initialization

[Product design](../services/product-service-design.md#catalog-operations) ·
[Inventory projections](../services/inventory-service-design.md#stock-projections) ·
[Event delivery](../contracts/event-contracts-and-delivery.md)

## Creation and delivery sequence

```mermaid
sequenceDiagram
    participant A as Admin
    participant G as Gateway
    participant P as Product
    participant K as Kafka
    participant I as Inventory

    A->>G: POST /api/products with SKU prices and quantities
    G->>P: CreateProduct after ADMIN authorization
    P->>P: Commit product, SKUs, and outbox event
    P-->>G: Return product and SKU IDs
    G-->>A: 201 Created
    P->>P: Claim the pending outbox row
    P->>K: Publish ProductCreated keyed by product ID
    par Record publication
        K-->>P: Acknowledge publish
        P->>P: Mark outbox row PUBLISHED
    and Initialize Inventory
        K-->>I: Deliver ProductCreated
        I->>I: Commit processed event, stock, and history
        I-->>K: Allow consumer offset to advance
    end
```

The create response confirms the Product transaction and returns product and
SKU IDs as strings. Kafka acknowledgement confirms publication. The Inventory
marker and stock rows confirm projection. Inventory can catch up after the
product is saved, including after broker recovery. Catalog edits preserve the
stock projection. Initial stock quantity is set only on creation.

## Purchase readiness

Cart can capture an eligible SKU's price while projection is pending.
Starting checkout revalidates the entire frozen SKU set before the first
reservation. Inventory then checks stock. Missing stock ends checkout before
order creation. A completed projection can still represent zero or
insufficient stock even for an eligible SKU.

In Phase 4, exercise checkout before stock exists. After projection, use
a fresh cart and checkout key to verify an in-stock SKU can be reserved.
[Checkout flow](checkout-architecture.md#successful-checkout)
