# Gateway design

Gateway exposes the public REST API and Swagger UI. It validates HTTP input,
verifies Keycloak access tokens with Spring Security, and forwards requests
to Product and Cart over gRPC. Each service owns its business rules and data.
Gateway has no database. [Project foundation](../development/project-foundation-and-local-development.md) · [Keycloak authentication](keycloak-authentication.md)

## Request flow and authorization

```mermaid
sequenceDiagram
    participant C as Client
    participant G as Gateway
    participant S as Product or Cart
    C->>G: Protected REST request with bearer access token
    G->>G: Validate JWT and map identity
    alt Missing or invalid token
        G-->>C: 401 Unauthorized
    else Role does not allow the operation
        G-->>C: 403 Forbidden
    else Authorized
        G->>S: Validated request with authenticated user ID when needed
        S-->>G: Result or gRPC status
        G-->>C: HTTP status and JSON
    end
```

Configure Spring Security OAuth2 Resource Server with the realm issuer and
`ecommerce-gateway` audience. Verify the signature using Keycloak's public
keys and validate the issuer, audience, time claims, and required application
identity. Keycloak's keys are discovered and cached by the resource server.
Require the access-token claims defined in the [Keycloak authentication design](keycloak-authentication.md#access-token-contract).

Map `USER` and `ADMIN` from the Gateway client's roles to Spring Security
authorities. Require either role for authenticated routes and `ADMIN` for
admin actions. If both are present, report `ADMIN` as the effective role in
the principal response and in calls that take one role. A missing or invalid
token or identity produces `401`. A valid identity without the required role
produces `403`. Apply these checks before gRPC forwarding.
[Spring Security JWT resource server](https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html)

Cart RPCs receive `user_id` from the principal and Cart enforces ownership
for both roles. Product receives the principal's ID as `created_by` on
flash-sale creation and the principal's role as `user_role` on product
search and flash-sale detail. Product creation's `sellerId` is a catalog
input supplied by the admin. Derive user IDs and roles from the validated
token.
[Cart Service design](cart-service-design.md)

Bind internal gRPC listeners to loopback or a private network. Gateway's REST
routes are the public boundary for business operations. This is a local
trusted-network boundary. Defer mTLS, service-to-service OAuth, service mesh,
and automated certificate management.

## Public REST contract

`USER` and `ADMIN` both meet the authenticated access requirement.

| REST route | Access | gRPC call and success status |
| --- | --- | --- |
| `GET /api/auth/validate` | Authenticated | Gateway principal response · `200` with `{ userId, role }` |
| `GET /api/categories` | Authenticated | Product `ListCategories` · `200` |
| `POST /api/categories` | `ADMIN` | Product `CreateCategory` · `201` |
| `GET /api/products` | Authenticated | Product `SearchProducts` · `200` |
| `POST /api/products` | `ADMIN` | Product `CreateProduct` · `201` |
| `PUT /api/products/:productId` | `ADMIN` | Product `UpdateProduct` · `200` |
| `DELETE /api/products/:productId` | `ADMIN` | Product `DeleteProduct` · `200` with the product response |
| `GET /api/flash-sales?status=active\|upcoming` | Authenticated | Product `ListFlashSales` · `200` |
| `GET /api/flash-sales/:flashSaleId` | Authenticated | Product `GetFlashSale` · `200` when visible to the requester |
| `POST /api/flash-sales` | `ADMIN` | Product `CreateFlashSale` · `201` |
| `PUT /api/flash-sales/:flashSaleId` | `ADMIN` | Product `UpdateFlashSale` · `200` |
| `POST /api/flash-sales/:flashSaleId/cancel` | `ADMIN` | Product `CancelFlashSale` · `201` |
| `POST /api/flash-sales/:flashSaleId/schedule` | `ADMIN` | Product `ScheduleFlashSale` · `201` |
| `GET /api/carts/me` | Authenticated | Cart `GetActiveCart` · `200` |
| `POST /api/cart-items` | Authenticated | Cart `AddCartItem` · `201` |
| `PUT /api/cart-items/:cartItemId` | Authenticated | Cart `UpdateCartItem` · `200` |
| `DELETE /api/cart-items/:cartItemId` | Authenticated | Cart `DeleteCartItem` · `200` with the updated cart |
| `POST /api/carts/:cartId/checkout` | Authenticated | Cart `CheckoutCart` · `200` completed or `202` pending |
| `GET /api/checkouts/:checkoutId` | Authenticated | Cart `GetCheckoutStatus` · `200` for the owner, `404` when absent or owned by another user |

`GET /api/products` accepts `name`, `categoryId`, `status`, `page`, and
`limit` and returns `{ items, page, limit, total }`. The default status is
`ACTIVE`. Return `403` when a `USER` requests `INACTIVE` and `400` for an
unsupported filter value. Apply the [Product search bounds](product-service-design.md#search).

In Phase 5, expose `GET /health` and the local OpenAPI UI at
`/docs` before sign-in, including its specification, assets, and OAuth callback.
Define the `/health` JSON fields `service` (`gateway`), `status` (`ok`), and
`timestamp` (UTC ISO timestamp). Use typed DTOs and camelCase JSON keys.
Validate request, path, and filter values using the
[shared boundary types](../architecture/service-architecture.md#shared-boundary-types).
Forward recognized fields only. Preserve nulls in responses and Protobuf
presence, including omitted versus zero quantities and nullable descriptions.

## Checkout, deadlines, and errors

Require a UUID v4 `Idempotency-Key`. Forward it unchanged with the cart ID
and authenticated user ID in one checkout RPC per POST. Return `200` with
`checkoutId`, `status`, `orderId`, and `cart` for a completed result.
Return `202` only for a durable pending result, with `checkoutId` and Cart's
`RECONCILIATION_REQUIRED` or `INVESTIGATION_REQUIRED` status. A deadline
returns `504` with an unknown outcome. The client retries with the original
key. Validate the checkout UUID v4 before forwarding status reads and return
the stored sanitized error to the owner. Pending Order aborts use the same
durable `202` response. After confirmed compensation, a same-key checkout
replays the original business error. Order abort is an internal Cart-to-Order
RPC. [Checkout workflow](../workflows/checkout-architecture.md#compensation-safety)

Configure reusable gRPC clients with `PRODUCT_GRPC_URL` (`localhost:9001`) and `CART_GRPC_URL`
(`localhost:9002` by default). Apply `GRPC_REQUEST_TIMEOUT_MS` (default
`5000`) to ordinary calls. Use `GATEWAY_CHECKOUT_TIMEOUT_MS` (default
`30000`) for the Cart checkout RPC and require it to exceed the ordinary
deadline. Close clients on shutdown. Log the method, route, status, and
duration without credentials, tokens, or bodies.

| gRPC or Gateway result | HTTP |
| --- | --- |
| `INVALID_ARGUMENT` or invalid HTTP input | `400 Bad Request` |
| `UNAUTHENTICATED` or missing or invalid bearer token | `401 Unauthorized` |
| `PERMISSION_DENIED` or authenticated role fails the route restriction | `403 Forbidden` |
| `NOT_FOUND` | `404 Not Found` |
| `ALREADY_EXISTS` or `FAILED_PRECONDITION` | `409 Conflict` |
| `INTERNAL` or unexpected local exception | `500 Internal Server Error` with generic message |
| Other gRPC failures or invalid downstream response shape | `502 Bad Gateway` |
| `UNAVAILABLE` | `503 Service Unavailable` |
| `DEADLINE_EXCEEDED` | `504 Gateway Timeout` |

Return `statusCode`, `message`, `error`, and an optional business `code`.
Use a string message for service errors and an array for field validation
errors. Decode public gRPC error details and use generic messages for
unexpected service errors.

```json
{
  "statusCode": 409,
  "code": "FLASH_SALE_SOLD_OUT",
  "message": "The flash-sale item is sold out.",
  "error": "Conflict"
}
```

## Swagger sign-in

In Gateway's OpenAPI definition, add an OAuth2 authorization-code security
scheme for protected operations. Use these endpoints relative to the issuer.

| OpenAPI field | Endpoint suffix |
| --- | --- |
| `authorizationUrl` | `/protocol/openid-connect/auth` |
| `tokenUrl` | `/protocol/openid-connect/token` |

Request the `openid` scope and configure local Swagger UI in Gateway.

```yaml
springdoc:
  swagger-ui:
    path: /docs
    oauth2RedirectUrl: http://localhost:4000/swagger-ui/oauth2-redirect.html
    oauth:
      clientId: ecommerce-swagger
      usePkceWithAuthorizationCodeGrant: true
```

Allow the callback to load without a bearer token. Open
`http://localhost:4000/docs`, click
**Authorize**, and sign in on the Keycloak login page. Swagger UI sends the
access token on protected requests.
[Swagger OAuth configuration](https://swagger.io/docs/open-source-tools/swagger-ui/usage/oauth2/) · [Springdoc properties](https://springdoc.org/properties.html)

## Phase 5 verification

Start Gateway with the Keycloak issuer and the local Product and Cart
addresses. Sign in as both roles from Swagger UI to test the API on port
`4000`. [Keycloak verification](keycloak-authentication.md#phase-5-verification)

| Check | Expected evidence |
| --- | --- |
| Authentication and authorization | A missing or invalid token, including one issued for another audience, returns `401`. Both roles browse categories and active products. Only `ADMIN` can query inactive products or mutate categories, products, or sales. Both roles receive `404` for another user's checkout status. |
| REST boundaries | Round-trip the entity ID `"9007199254740993"` and amount `"19.90"`. Reject malformed and out-of-range IDs, JSON numeric money, and timestamps finer than milliseconds. |
| Pending and timeout | A persisted pending attempt returns `202` with Cart's reconciliation or investigation status. A Gateway deadline returns `504`. A same-key retry returns the original attempt or order. Check status directly through the API during the end-to-end test. |
| Downstream failure | An unavailable gRPC dependency returns `503`. An unauthorized request leaves Product and Cart uncalled. A valid token with no allowed role returns `403`. A pricing conflict preserves its public error code. |

## Phase 6 verification

Set `VITE_GATEWAY_PROXY_TARGET` to the running Gateway. Sign in through
Keycloak and restore a valid session after reloading the storefront. Browse
products, update the cart, and complete checkout through Gateway. Interrupt a
checkout, then verify [client recovery](../workflows/checkout-architecture.md#http-outcome-and-client-behavior).
[Keycloak storefront verification](keycloak-authentication.md#phase-6-verification)
