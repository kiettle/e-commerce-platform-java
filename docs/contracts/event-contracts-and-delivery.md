# Event contracts and delivery

Product publishes `ProductCreated` and `FlashSaleScheduled`. Inventory uses
them to initialize base stock and sale allocations. Both types use a shared
Protobuf envelope. [Project foundation](../development/project-foundation-and-local-development.md) · [Product creation](../workflows/product-creation-and-stock-initialization.md) · [Flash-sale lifecycle](../workflows/flash-sale-lifecycle.md)

## Topics and groups

| Event | Kafka topic | Inventory consumer group | Kafka key |
| --- | --- | --- | --- |
| `ProductCreated` | `product-events` | `inventory-service` | Product ID as a decimal UTF-8 string |
| `FlashSaleScheduled` | `flash-sale-events` | `inventory-flash-sale-service` | Flash-sale ID as a decimal UTF-8 string |

The topic identifies the expected payload. The envelope's `schema_version`
identifies the payload contract for its event type and starts at `1`.
Provision both topics explicitly with one partition and replication factor
one on the local KRaft broker. Delivery is at least once. Inventory
deduplicates business updates in PostgreSQL. Git manages the Protobuf contracts.
Broker-level high availability and a schema registry are outside the initial
scope.

## Wire contract

Generate Java from [catalog_events.proto](../../contracts/event-contracts/src/main/proto/ecommerce/events/v1/catalog_events.proto).
The `oneof` tag identifies the payload type.

| Field or event | Validation |
| --- | --- |
| Envelope | Require a canonical lowercase UUID v4, valid millisecond-precision `occurred_at`, `producer_service = product-service`, supported `schema_version`, and a payload matching the topic. Preserve optional correlation and causation metadata. |
| `ProductCreated` | Require positive IDs, a valid product name, at least one SKU, distinct SKU IDs and normalized case-sensitive codes, and the initial SKU status `AVAILABLE` or `DISABLED`. Quantity is present and between zero and the PostgreSQL integer maximum. An `AVAILABLE` SKU can have zero initial stock. |
| `FlashSaleScheduled` | Require positive IDs, a valid window with `starts_at < ends_at`, at least one item, distinct item and SKU IDs, positive stock limits, and `max_quantity_per_user = 1`. The window uses millisecond precision. |

Validate product names and SKU codes using [Product's text rules](../services/product-service-design.md#names-and-sku-codes).
Inventory requires each incoming SKU code to already equal its stripped
form and compares codes case-sensitively for duplicates. The event contains
the exact persisted name and normalized codes.

After release, add fields with new tags, reserve retired tags and names, and
keep existing tag meanings stable. Changed business semantics need an
explicit version handler. Use a new contract and topic when existing consumers
cannot safely interpret the change. [Protobuf evolution rules](https://protobuf.dev/programming-guides/proto3/#updating)

## Fingerprint and replay rules

Hash the UTF-8 bytes of an RFC 8785 canonical JSON
business projection with SHA-256, then store the lowercase hex digest. Include
the stable event type and every business field in the payload. Event ID selects
the stored marker. Schema version selects the decoder. Occurrence time and
tracing metadata serve transport and diagnostics. [RFC 8785](https://www.rfc-editor.org/rfc/rfc8785.html)

| Event | Canonical business projection |
| --- | --- |
| `PRODUCT_CREATED` | `eventType`, `productId`, `name`, `skus[]`. Each SKU carries `productSkuId`, `skuCode`, `status`, and `quantity`. Sort `skus` by numeric SKU ID. |
| `FLASH_SALE_SCHEDULED` | `eventType`, `flashSaleId`, `startsAt`, `endsAt`, `items[]`. Each item carries `flashSaleItemId`, `productSkuId`, `stockLimit`, and `maxQuantityPerUser`. Sort `items` by numeric sale-item ID. |

Convert all IDs to decimal strings. Keep quantities as integers. Map the
initial catalog status to `AVAILABLE` or `DISABLED`. Preserve
the exact validated name and SKU code. Format sale timestamps in UTC with
three fractional digits and `Z`. Reject sale window timestamps with
finer precision before normalization. Sort the arrays before applying JCS,
which sorts object properties and preserves array order.

### Sample fingerprint vectors

Each block is the exact canonical JSON input on one line. Hash the text
without the trailing newline.

```json
{"eventType":"PRODUCT_CREATED","name":"Keyboard","productId":"9007199254740993","skus":[{"productSkuId":"2","quantity":4,"skuCode":"KB-WHITE","status":"AVAILABLE"},{"productSkuId":"10","quantity":0,"skuCode":"KB-BLACK","status":"AVAILABLE"}]}
```

SHA-256 `db1e17940b464fe8edd60dc405128e5219e58e4546b5a8d6dd0281fabfa9490a`

```json
{"endsAt":"2030-01-01T01:00:00.000Z","eventType":"FLASH_SALE_SCHEDULED","flashSaleId":"7","items":[{"flashSaleItemId":"71","maxQuantityPerUser":1,"productSkuId":"2","stockLimit":3}],"startsAt":"2030-01-01T00:00:00.000Z"}
```

SHA-256 `ddaca433115eb998a1a4e55279dd56fe043cf3c20a9f0218696f1fc02ad1b3c2`

### Storage and conflicts

Use one `processed_events` table in `inventory_db`.
The UUID primary key enforces uniqueness across both event types. Store
`event_type`, `schema_version`, `fingerprint_revision`, `payload_hash`, and
`processed_at` with the event ID. Use fingerprint revision `1` for JCS. The
hash is a 64-character lowercase hex value. Persist the marker with the
inventory updates in one PostgreSQL transaction.

| Delivery | Result |
| --- | --- |
| New ID with valid content | Apply the projection and insert the marker atomically. |
| Same ID, type, and business fingerprint | Acknowledge the replay. Keep stock quantities and history as recorded. |
| Same ID with a different type or fingerprint | Report a conflict and keep the original marker and projection. |
| Different ID for stock that was already initialized | Report a stock identity conflict and roll back the new marker and writes. |

When a unique insert loses a race, read the winning marker after rollback.
Compare using its stored fingerprint revision. Keep revision-specific
verification available while markers of that revision exist. If a later
version adds business fields, define their semantic defaults and fingerprint
before rollout. A replay comparison must account for any new values that
change business meaning.

## Transactional outbox

In the Product business transaction, create the event UUID v4 and occurrence
time at millisecond precision. Persist the event type, immutable snapshot,
schema version, topic, partition key, and aggregate identity with the business
writes. Store supplied `correlation_id` and `causation_id` in the outbox row
as immutable envelope metadata. Store absent values as SQL null and preserve
presence and value when publishing. Keep all IDs lossless across storage and
Protobuf.

Poll due `PENDING` rows and expired `PROCESSING` leases in bounded batches
using `FOR UPDATE SKIP LOCKED`. In the short claim transaction, set a fresh
lease owner token and deadline and increment the attempt count. An expired
claim consumes its attempt. If it consumed the last attempt, mark the row
`FAILED` instead of claiming it again. Start each send after the claim commits
and while its lease is current. Reuse the original envelope identity,
routing, payload, and metadata. Use `acks=all` and producer idempotence
enabled. Mark `PUBLISHED` after
acknowledgement. Require the row to be `PROCESSING` with the claimant's token
and an unexpired lease for every result update.

Reschedule transient failures with bounded exponential backoff and jitter.
Mark a row `FAILED` when its budget is exhausted or its payload is invalid.
A publish timeout can leave delivery uncertain. A lost acknowledgement or
a crash before marking publication can resend the same event. Consumer
deduplication makes the resend safe. After resolving the cause, requeue a
failed event by ID with a fresh retry budget and the original immutable data
and routing.

| Publisher setting | Initial configurable default |
| --- | --- |
| Poll interval and maximum claim size | 1 second, 10 rows |
| Automatic publication attempts | 10 total per event |
| Backoff | 1 second initial, multiplier 2, capped at 60 seconds, with jitter |
| Per-event send deadline and processing lease | 5 seconds, 60 seconds |

The send deadline covers handing the record to Kafka and waiting for its
acknowledgement. Size the lease for the full claimed batch plus database
updates. With the defaults, ten sequential sends take at most 50 seconds of
send time.

## Consumer offset policy

- Use a Spring Kafka record listener with `enable.auto.commit=false` and
  `AckMode.RECORD`. Return successfully after the database transaction commits
  or a replay is verified. Retry transient failures within a bounded budget.
  Stop the affected listener on a terminal invalid event, identity or
  fingerprint conflict, or exhausted retry budget. Leave the failing offset
  and later offsets uncommitted. Dead Letter Topics are deferred. Include
  topic, partition, offset, and event ID in diagnostics when available.
  [Spring Kafka offset handling](https://docs.spring.io/spring-kafka/reference/kafka/receiving-messages/message-listener-container.html)
- Start new consumer groups at `earliest` and use committed offsets on
  restart. For an existing group with missing offsets, verify the starting
  position against Inventory's projection before resuming.
  [Kafka consumer offsets](https://kafka.apache.org/42/configuration/consumer-configs/)
- Treat the product and flash-sale topics as independent. Verify both
  projections before declaring a sale SKU ready for checkout.

## Startup and recovery

Start Inventory on both topics before creating demo products or scheduling
sales. Verify Kafka acknowledgement in the Product outbox and projection
in the Inventory database. These are separate checkpoints.

After a failure, inspect the outbox state, event ID, Inventory marker, and
consumer position. For a stopped consumer, investigate the topic, partition,
and offset before resuming the group.

## Phase 1 verification

Use a Kafka test consumer to inspect events published by Product.

| Check | Expected evidence |
| --- | --- |
| Wire contract | Decode both published payloads with the generated Protobuf classes. Verify the topic, key, and stored snapshot, including `int64` IDs above JavaScript's safe integer range. Compare schema changes with the last released contract once available. [Testing strategy](../development/testing-strategy.md) |
| Publisher recovery | Interrupt publishing after Kafka acknowledgement and before the outbox update. Verify reclaim and explicit requeue preserve the envelope, optional metadata, routing, and payload. Verify stale claimants cannot mark the row and an exhausted budget yields `FAILED`. |

## Phase 2 verification

| Check | Expected evidence |
| --- | --- |
| Consumer contract | Consume both payloads through Inventory. Accept Product's persisted normalized codes and reject unnormalized, oversized, or duplicate codes as invalid events. Verify wrong-topic payloads, conflicting replays, and exhausted transient retries stop the affected listener with the failing offset uncommitted. |
| Fingerprint coverage | Verify both golden hashes. Reorder nested arrays and change tracing metadata while keeping the hash. Vary every business field, including nested fields, and verify the hash changes. Check `int64` IDs above JavaScript's safe integer range. |
| Consumer recovery | Interrupt Inventory after its database commit and before the offset commit. Verify that redelivery after this interruption or a publisher restart leaves one projection and one set of stock movements. |
| Projection | Verify both consumer groups and correlate each published event with its marker. |

In [Phase 4](../services/cart-service-design.md#phase-4-verification), use the
projected stock to complete regular and flash-sale checkout through Cart gRPC.
