# Keycloak authentication design

Keycloak owns accounts, credentials, login sessions, and token issuance.
[Gateway authorization](gateway-design.md#request-flow-and-authorization) ·
[Local setup](../development/project-foundation-and-local-development.md)

## Realm and clients

Use realm `ecommerce` and issuer `http://localhost:8080/realms/ecommerce`
for host-based local development. The hostname in the issuer must match what
the browser uses. Configure the browser clients separately.

| Keycloak client | Purpose | Valid redirect URI | Web origin |
| --- | --- | --- | --- |
| `ecommerce-swagger` | Swagger UI at Gateway | `http://localhost:4000/swagger-ui/oauth2-redirect.html` | `http://localhost:4000` |
| `ecommerce-storefront` | React storefront | `http://localhost:5173/` | `http://localhost:5173` |
| `ecommerce-gateway` | API audience and client roles | No browser redirect | No browser origin |

For the browser clients, disable client authentication, enable Standard Flow,
require PKCE `S256`, and disable Direct Access Grants and Implicit Flow. Set the
storefront SDK's login callback to its registered root URI. The API client is a
role and audience identifier. It does not initiate browser login.
[Keycloak OIDC flows and redirects](https://www.keycloak.org/securing-apps/oidc-layers) · [Keycloak client settings](https://www.keycloak.org/docs/latest/server_admin/#_oidc_clients)

## Access-token contract

| Claim | Gateway requirement |
| --- | --- |
| `iss` | The configured realm issuer. |
| `aud` | Includes `ecommerce-gateway`. Attach an audience mapper to both browser clients for access tokens. |
| `sub` | A nonblank Keycloak subject. |
| `exp` | Required. Gateway rejects expired tokens and checks `nbf` when present. |
| `app_user_id` | The stable application ID as a positive signed-64-bit decimal string. Parse it to a Java `long` for the principal, forward it as gRPC `int64`, and serialize it as a REST string. [Shared ID rules](../architecture/service-architecture.md#shared-boundary-types) |
| `resource_access.ecommerce-gateway.roles` | Recognized client roles are `USER` and `ADMIN`. Scope both browser clients to receive these roles. Ignore roles for other clients. |

Configure Keycloak to include `app_user_id` and the Gateway audience only
in access tokens. Map `app_user_id` from a managed, single-valued user
attribute writable by administrators only. Disable self-registration for the
local demo. Provision seeded users with unique IDs and never recycle an
assigned ID. Verify uniqueness when provisioning or generating the fixtures,
since the user attribute is a mapping maintained by the project. The external
Keycloak account uses `sub`. Its application ID stays the same in Swagger and
React after an email or username change. Cart and Order use that application
ID for ownership.
[Keycloak protocol mappers](https://www.keycloak.org/admin-api/protocol-mappers) · [User profile permissions and token audiences](https://www.keycloak.org/docs/latest/server_admin/)

## Browser clients

[Gateway configures Swagger sign-in](gateway-design.md#swagger-sign-in).
The storefront uses its own authorization-code client with PKCE and the
hosted Keycloak form. It sends the access token as
`Authorization: Bearer <token>` and reads the application user ID and
effective role through `GET /api/auth/validate`.
[Keycloak JavaScript adapter](https://www.keycloak.org/securing-apps/javascript-adapter)

## Phase 5 verification

- Sign in from Swagger UI as a seeded `USER` and then in a separate browser
  session as an `ADMIN`. Call `GET /api/auth/validate` in both sessions.
- Verify missing, expired, wrongly signed, wrong-issuer, and wrong-audience
  tokens return `401`. Check that an ID token and a token with a missing or
  invalid `app_user_id` also return `401`. Verify the claim `"9007199254740993"`
  round-trips as a string in `GET /api/auth/validate`.
- Exercise [role and ownership checks through Gateway](gateway-design.md#phase-5-verification).
- Verify end-user profile changes cannot modify `app_user_id`.

## Phase 6 verification

Sign in to the storefront and verify that reloading restores a valid session.
Confirm Swagger and React report the same application user ID for the same
seeded account. [Storefront checkout verification](gateway-design.md#phase-6-verification)
