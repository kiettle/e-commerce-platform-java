# E-commerce high-level design

The design covers sign-in, catalog and flash-sale management, carts, and
checkout across five Spring Boot services and Keycloak.

## System architecture

```mermaid
flowchart TD
    Client["Storefront or Swagger UI"] -->|"REST / JSON"| Gateway["API Gateway"]
    Client -->|"OIDC login"| Keycloak["Keycloak"]
    Gateway -.->|"Public signing keys"| Keycloak
    Gateway -->|"gRPC"| Product["Product service"]
    Gateway -->|"gRPC"| Cart["Cart service"]
    Cart -->|"gRPC · SKU snapshot and eligibility"| Product
    Cart -->|"gRPC · reserve, commit, release"| Inventory["Inventory service"]
    Cart -->|"gRPC · create, find, or abort order creation"| Order["Order service"]
    Product -.->|"Kafka events"| Inventory

    Keycloak --> KeycloakDb[("keycloak_db")]
    Product --> ProductDb[("product_db")]
    Cart --> CartDb[("cart_db")]
    Inventory --> InventoryDb[("inventory_db")]
    Order --> OrderDb[("order_db")]
```

Gateway is the public REST entry point and validates Keycloak access tokens
locally. Business APIs use gRPC. Product publishes Protobuf events over Kafka.
PostgreSQL is authoritative. Revisit Redis after the PostgreSQL-backed
implementation and performance measurements. Deployment infrastructure and
a dedicated workflow engine are outside the initial scope.
[Service architecture](service-architecture.md)

## Service and data ownership

| Service | Responsibility | PostgreSQL database |
| --- | --- | --- |
| [API Gateway](../services/gateway-design.md) | Validate, authenticate, and forward public requests | None |
| [Keycloak](../services/keycloak-authentication.md) | Manage identities, credentials, roles, and sessions, and issue access tokens | `keycloak_db` |
| [Product](../services/product-service-design.md) | Own the catalog, SKUs, sale definitions, effective prices, and event outbox | `product_db` |
| [Cart](../services/cart-service-design.md) | Store cart item snapshots and orchestrate checkout and recovery | `cart_db` |
| [Inventory](../services/inventory-service-design.md) | Own normal and sale stock, reservation state, sale limits, and processed-event records | `inventory_db` |
| [Order](../services/order-service-design.md) | Create orders idempotently, store item snapshots, and calculate totals | `order_db` |

Each business service reads and writes its own database and exchanges IDs
and snapshots through its contracts. Keycloak manages its own schema.

## Workflows

- [Product creation and stock initialization](../workflows/product-creation-and-stock-initialization.md)
- [Flash-sale lifecycle](../workflows/flash-sale-lifecycle.md)
- [Checkout and recovery](../workflows/checkout-architecture.md)
