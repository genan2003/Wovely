# ADR 0007 — Catalog search in OpenSearch, fed by events

- **Status**: accepted (2026-12-08) · PLAN.md 8.2
- **Deciders**: team

## Context
Catalog search is a regex over MongoDB (`CatalogQueryService`). It can't rank results, tolerate typos ("pulovr"),
stem Romanian and English ("coșuri" / "cos"), count facets, autocomplete, or sort by distance, even though
listings have coordinates. Adding that to Mongo would mean Atlas Search, which isn't available self-hosted. The
stock that buyers filter on belongs to inventory (ADR 0001), and the listing data belongs to products.

## Decision
1. **A search service** (`backend/search`, :8085) owns a read model of the catalog in **OpenSearch 3.10.1**:
   Apache-2.0, self-hosted, with geo, aggregations and `search_as_you_type`, and k-NN for photo lookup later
   (PLAN 7.3). PLAN.md named 2.x, but 3.x is the maintained line with the same APIs used here. One shard, no
   replicas, security plugin off. The node is reachable only on the compose network; the dev override publishes
   it on 127.0.0.1.
2. **Products publishes `ProductChanged`** through an outbox, as inventory does in ADR 0001. A
   `BeforeConvertCallback` stamps every save of a listing with a new `contentVersion` and `outboxPending` in the
   same document write. `contentVersion` is a hybrid clock: above the previous version and unique within the
   JVM. A new review raises it with one atomic update (`ProductOutbox.touch`). `ProductEventRelay` publishes the
   listing's current state with publisher confirms, then clears the flag only if the version is unchanged.
   Existing listings are backfilled once at version 1.
3. **The index is a version-guarded read model.** Every document has two independent version streams: the listing
   (`version`, from `ProductChanged`) and its stock (`stockVersion`, from inventory's `StockChanged`). Both are
   applied as Painless scripted upserts that only move forward, so duplicates and out-of-order events change
   nothing. A listing that is not `APPROVED` stays in the index as a hidden document (`forSale=false`), keeping its
   version, so a late approval event can't bring an archived listing back.
4. **Zero-downtime reindex.** Searches read the alias `wovely-listings`. A reindex
   (`POST /api/admin/search/reindex`, or `/internal/search/reindex` with the service key) does three things in
   order:
   - creates `wovely-listings-<ms>` behind a second alias, `wovely-listings-building`, which live events also
     write to;
   - pages through products' `GET /internal/products/snapshot`, which returns each listing with its stock and
     inventory version, using the same guarded writes;
   - moves both aliases in one `_aliases` call and deletes the old index.

   The first start runs the same load automatically. Anything a dead-letter queue swallowed is repaired by a
   reindex.
5. **Query.** Text runs `multi_match` over three analyses of each field (folded, `english`, `romanian`), with
   `fuzziness: AUTO` and a name-phrase boost. Facets (category, materials, delivery emission, price, rating) are
   disjunctive: facet filters run as a `post_filter`, and each aggregation is filtered by the *other* facets.
   `near` + `radiusKm` adds `geo_distance` and returns the distance. Paging stops at page 100, because deep
   paging is what the facets are for.
6. **Fallback.** The gateway routes `/api/search/**` through a Resilience4j circuit breaker with a 3 s time
   limit. When search is down, slow or answering 5xx, the gateway replies 503 with `X-Search-Fallback: products`
   at once, and the SPA runs the same filters on `GET /api/products`, which now also takes `q`. The gateway
   doesn't translate one API into the other.
7. **Client.** A thin JSON client over `java.net.http` (`OpenSearchHttp`), because the query DSL is JSON anyway
   and the typed client would bring a second HTTP and Jackson stack.

## Consequences
- Search is eventually consistent: typically under 2 s (outbox poll 250 ms + refresh 1 s). Order checkout still
  reads price and status from products, never from the index.
- Another stateful container: about 512 MB heap (`OPENSEARCH_HEAP`) and a volume. The index can always be rebuilt
  from products, so it needs no backup (PLAN 10.8).
- `ProductChanged` is a public contract: it is in `docs/api/events.asyncapi.yaml`, and `EventContractTest`
  (common) fails when the record and the schema drift apart.
- Security plugin off is acceptable only while the node is unreachable from outside the compose network. Turning
  it on is part of PLAN 11.7.

## Options considered
- **Mongo text index / Atlas Search**: the text index has no fuzziness, facets or per-field analysers, and Atlas
  Search isn't self-hostable.
- **Elasticsearch**: its licence (SSPL/ELv2/AGPL) is less clear for a course project; the API is equivalent.
- **Meilisearch / Typesense**: excellent typo tolerance and facets, but weaker Romanian stemming and no k-NN on
  the same index for PLAN 7.3.
- **Change streams instead of an outbox**: they need a replica set and couple search to products' Mongo schema;
  the outbox keeps the event contract explicit (and ready for PLAN 10.2, database per service).
