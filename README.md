# Aionn Catalog Service

Catalog and merchant storefront microservice for the Aionn platform, built with Java 21 and Spring Boot 4.1.2. It owns products, variants (SKUs), categories, brands, attribute templates, merchants/storefronts, followers, wishlist, stock alerts, reviews, product questions, search history, sold counters, and the OpenSearch product index. It does not own stock quantities, orders, prices charged at checkout, promotion rules, or user profiles; those stay behind shared contract ports and integration events.

## Architecture

The service exposes REST APIs under `/api/v1/catalog/**` on port `8082` and internal contract RPC endpoints under `/internal/rpc/catalog/**` for other services. State lives in PostgreSQL (`aionn_catalog`), Redis (category-tree and two-tier cache), OpenSearch (product search), and a Kafka outbox topic; Cloudinary stores product/review images through signed upload signatures.

```mermaid
flowchart LR
    Client["Clients via gateway"] --> API["aionn-catalog-service :8082"]
    Other["Other services"] -->|"/internal/rpc/catalog/**"| API

    API --> App["Application services / use cases"]

    App --> PG[("PostgreSQL · aionn_catalog")]
    App --> Redis[("Redis · category tree cache")]
    App --> OS[("OpenSearch · catalog-products")]
    App --> Kafka["Kafka · aionn.catalog.catalog-events.v1"]
    App --> Cloudinary["Cloudinary"]
    App --> Identity["aionn-identity-service"]
    App --> Inventory["aionn-inventory-service"]
    App --> Ordering["aionn-ordering-service"]
    App --> Promotion["aionn-promotion-service"]
```

Service map:

- `aionn-catalog-service` (`SERVER_PORT`, default `8082`): REST API for catalog/merchant/storefront plus internal contract RPC.
- PostgreSQL database `aionn_catalog` (Flyway `V2.0`): merchants, categories, brands, attribute templates, products/variants/translations, reviews, sold counters, catalog settings, browsing history, followers, wishlist, questions, stock alerts, collections.
- Redis and Caffeine: category-tree cache (L1 in-process + L2 Redis) and shared two-tier cache support.
- OpenSearch index `catalog-products` (provider `opensearch` by default; `in-process` is an in-memory fallback): product search, filtering, facets, and indexing updates. Startup initializer prepares the index and syncs products; search reads fall back through a resilient wrapper.
- Kafka topic `aionn.catalog.catalog-events.v1`: catalog integration events published through the transactional outbox.
- Inbound contract ports exposed through internal RPC: `CatalogQueryPort`, `PricingQueryPort`, `ProductDirectoryQueryPort`, `CatalogProductAttributeQueryPort`, `MerchantQueryPort`, `MerchantDirectoryQueryPort`, `MerchantFollowerQueryPort`, `MerchantOwnershipVerifierPort`, `PlatformCommissionQueryPort`, `MerchantCommandPort`.
- Outbound contract calls: identity (`AddressLookupPort`, `KycVerificationPort`, `UserProfileLookupPort`, `UserRoleCommandPort`), inventory (`InventoryReadinessPort`), ordering (`OrderQueryPort`, `OrderSnapshotQueryPort`, `CartOperationsPort`), promotion (`FlashSaleQueryPort`), chat (`MerchantChatStatsPort`).
- External providers: Cloudinary signed upload parameters for product images and review images; OpenSearch for search; Resilience4j retry/circuit breaker for search/index resilience.

## What it does

- **Merchant storefronts:** register a merchant for the authenticated seller, update profile (name/logo/description), suspend/activate/close (user or admin; close only once open orders are settled), storefront trust stats, follower count, platform commission-rate settings, and merchant signup analytics.
- **Products and SKUs:** create, clone, add/remove variants, change variant price, update parcel/shipping characteristics, bulk price update, assign brand/categories, set attributes, update media/content/description, publish, submit/withdraw review moderation, admin approve/reject, deactivate/restore, soft-delete/undelete, and emergency takedown.
- **Catalog taxonomy:** category tree CRUD and move, brands CRUD (CS admins may correct content; structural changes require `SYSTEM_ADMIN`), and per-category attribute templates with filterable keys and Vietnamese/English labels.
- **Search:** product search with facets, SKU lookup, search history recording, and `SearchPerformed`/`ProductViewed` events used by recommendations and analytics. Product and merchant changes update the index asynchronously; sold counts reindex the product.
- **Reviews and Q&A:** review eligibility, submit/update/delete own review, merchant replies and abuse reports, admin hide/delete/restore, rating summary, product questions with merchant answers, and moderation lists.
- **Storefront engagement:** wishlist, back-in-stock alerts (notified on `StockReplenished` and emitting `ProductBackInStock`), merchant follow/unfollow, merchant follower notifications when a product is published (`MerchantFollowerProductListener` emits `MerchantFollowerNotificationIntegrationEvent` with type `PRODUCT_PUBLISHED`), and browsing-history tracking. Voucher/flash-sale follower notifications are emitted by the promotion service.
- **Media:** merchant-only signed upload parameters for product images; authenticated signed upload parameters for review images.
- **Admin tooling:** product moderation queue, merchant analytics, product analytics, platform-wide settings, and moderation for reviews/merchants/categories/brands.

## API surface

All REST responses use the shared `ApiResponse<T>` envelope. Protected endpoints require a valid `Authorization: Bearer <access token>`; admin endpoints enforce role authorities.

| Route group | Purpose |
| --- | --- |
| `/api/v1/catalog/products` | Product lifecycle, variants/prices/parcel, media/content, moderation, takedown, search, analytics, view tracking. |
| `/api/v1/catalog/categories` | Category tree CRUD/move and public reads (`roots`, `children`, `tree`). |
| `/api/v1/catalog/brands` | Brand CRUD and public list/get. |
| `/api/v1/catalog/attribute-templates` | Attribute template CRUD, filterable keys, translations, lookup by category/id. |
| `/api/v1/catalog/merchants` | Merchant registration/profile/lifecycle, `/me`, storefront stats, admin list/analytics, commission-rate settings. |
| `/api/v1/catalog/merchants/{merchantId}` | Follow/unfollow, follower count, storefront stats. |
| `/api/v1/catalog/products/{productId}/reviews`, `/api/v1/catalog/reviews/**` | Customer reviews, merchant replies/reports, admin moderation, rating summaries. |
| `/api/v1/catalog/products/{productId}/questions`, `/api/v1/catalog/questions/**` | Product questions and merchant answers. |
| `/api/v1/catalog/wishlist` | Saved products. |
| `/api/v1/catalog/search-history` | Recent searches. |
| `/api/v1/catalog/products/{productId}/variants/{skuId}/stock-alert` | Back-in-stock alert subscribe/cancel/status. |
| `/api/v1/catalog/media/upload-signatures` | Signed Cloudinary upload parameters for product and review images. |
| `/internal/rpc/catalog/**` | Internal contract RPC for other services; blocked from outside by the gateway. |

Category, brand, and review delete endpoints return `204 No Content` with no `ApiResponse` body; clients should not parse those successful responses as envelopes.

## Data and messaging

Flyway `V2.0__init_catalog_schema.sql` creates `merchants`, `categories`, `brands`, `attribute_templates`, `products`, `product_variants`, `product_translations`, `category_translations`, `brand_translations`, `product_reviews`, `product_sold_counters`, `catalog_settings`, `user_browsing_history`, `merchant_followers`, `wishlist_items`, `product_questions`, `stock_alerts`, and `collections`.

Integration events published to Kafka through the outbox: `MerchantActivatedIntegrationEvent`, `MerchantSuspendedIntegrationEvent`, `MerchantClosedIntegrationEvent`, `MerchantFollowerNotificationIntegrationEvent`, `ProductBackInStockIntegrationEvent`, `ProductViewedIntegrationEvent`, `SearchPerformedIntegrationEvent`, and `WishlistItemAddedIntegrationEvent`. Consumed events: `StockReplenishedIntegrationEvent` (inventory → trigger stock-alert notifications) and `OrderCompletedIntegrationEvent` (ordering → increment sold counters and reindex products).

The OpenSearch index is refreshed at startup (`CatalogIndexStartupInitializer`) and on product/merchant changes (`ProductSearchIndexUpdater`, `MerchantSearchSyncListener`); merchant suspension/closure removes its products from search, while reactivation reindexes them. Category-tree reads use the two-tier cache.

## Configuration

Secrets are supplied through environment variables (local `envs/catalog.env`; Kubernetes `aionn-runtime` plus `aionn-db-catalog`). Never commit real values.

| Variable | Default | Purpose |
| --- | --- | --- |
| `SERVER_PORT` | `8082` | HTTP port. |
| `POSTGRES_HOST`, `POSTGRES_LOCAL_PORT`, `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD` | `localhost`, `5432`, `aionn_catalog`, `postgres`, `postgres` | Catalog database connection. |
| `DB_POOL_MAX_SIZE`, `DB_POOL_MIN_IDLE` | `10`, `2` | Hikari pool bounds. |
| `REDIS_HOST`, `REDIS_LOCAL_PORT`, `REDIS_PASSWORD` | `localhost`, `6379`, empty | Redis connection and category-tree L2 cache. |
| `SPRING_KAFKA_BOOTSTRAP_SERVERS` | unset | Kafka bootstrap servers; enables outbox publishing when set. |
| `EUREKA_CLIENT_ENABLED`, `EUREKA_URL` | `true`, `http://localhost:8761/eureka/` | Eureka discovery in local Compose; Kubernetes disables it and uses Service DNS. |
| `CATALOG_SEARCH_PROVIDER` | `opensearch` | Search implementation (`opensearch` or `in-process`). |
| `CATALOG_SEARCH_OPENSEARCH_HOST`, `CATALOG_SEARCH_OPENSEARCH_PORT`, `CATALOG_SEARCH_OPENSEARCH_SCHEME` | `localhost`, `9200`, `http` | OpenSearch connection. |
| `CATALOG_SEARCH_OPENSEARCH_INDEX_NAME`, `..._USERNAME`, `..._PASSWORD` | `catalog-products`, empty, empty | Index name and credentials. |
| `CATALOG_SEARCH_OPENSEARCH_CONNECT_TIMEOUT`, `..._RESPONSE_TIMEOUT`, `..._INDEX_SHARDS`, `..._INDEX_REPLICAS` | `3s`, `10s`, `1`, `0` | Search client/index tuning. |
| `CATALOG_SEARCH_OPENSEARCH_NGRAM_MIN`, `..._NGRAM_MAX`, facet brand/category/attribute sizes | `2`, `15`, `50`/`100`/`50` | Edge-ngram and facet limits. |
| `CATALOG_CACHE_CATEGORY_TREE_L1_TTL_SECONDS`, `..._L1_MAX_SIZE`, `..._L2_TTL_SECONDS` | `60`, `10`, `300` | Category-tree cache tuning. |
| `CATALOG_MEDIA_PROVIDER`, `CLOUDINARY_CLOUD_NAME`, `CLOUDINARY_API_KEY`, `CLOUDINARY_API_SECRET` | `cloudinary`, empty, empty, empty | Media signing provider and credentials. |
| `CLOUDINARY_PRODUCT_IMAGE_FOLDER`, `CLOUDINARY_REVIEW_IMAGE_FOLDER` | `aionn/catalog/products`, `aionn/catalog/reviews` | Cloudinary upload folders. |
| `CATALOG_PRODUCT_DEFAULT_CURRENCY`, `CATALOG_PRODUCT_BULK_PRICE_UPDATE_MAX_SIZE`, `CATALOG_PRODUCT_REINDEX_PAGE_SIZE` | `VND`, `100`, `200` | Product defaults and batch sizes. |
| `CATALOG_MERCHANT_SEARCH_SYNC_PAGE_SIZE`, `CATALOG_PRODUCT_CLONE_NAME_SUFFIX`, `CATALOG_PRODUCT_BEST_SELLER_THRESHOLD` | `100`, ` (Copy)`, `2500` | Merchant sync, clone naming, best-seller flag. |
| `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`, `OTEL_TRACES_SAMPLER_PROBABILITY` | `http://localhost:4318/v1/traces`, `1.0` | OpenTelemetry trace export. |

## Development

Requires Java 21. Tests use JUnit 5, Spring slices, and shared test support. The build resolves `com.aionn.platform:shared-*` artifacts from GitHub Packages or `mavenLocal`; set `GITHUB_ACTOR` and `GITHUB_TOKEN` (or Gradle properties `gpr.user`/`gpr.key`) before building a clean checkout, or install the shared artifacts to `mavenLocal`.

```bash
chmod +x ./gradlew
./gradlew test
./gradlew bootRun
./gradlew bootJar
```

Build and run the container image (the Dockerfile copies the already-built boot jar). The example joins the workspace Compose network `aionn_default` (project name `aionn`) so `postgres-catalog`, `redis`, `opensearch`, `kafka`, and other service names resolve; start the Compose dependencies first and set the placeholder values locally:

```bash
chmod +x ./gradlew
export POSTGRES_PASSWORD='change-me'
export REDIS_PASSWORD='redis'
./gradlew bootJar
docker build -t aionn-catalog-service .
docker run --rm -p 8082:8082 --network aionn_default \
  -e POSTGRES_HOST=postgres-catalog \
  -e POSTGRES_USER=aionn_catalog_app \
  -e POSTGRES_PASSWORD="$POSTGRES_PASSWORD" \
  -e REDIS_HOST=redis \
  -e REDIS_PASSWORD="$REDIS_PASSWORD" \
  -e EUREKA_URL=http://aionn-discovery:8761/eureka/ \
  -e SPRING_KAFKA_BOOTSTRAP_SERVERS=kafka:9092 \
  -e CATALOG_SEARCH_OPENSEARCH_HOST=opensearch \
  -e CLOUDINARY_CLOUD_NAME=local-cloud \
  -e CLOUDINARY_API_KEY=local-key \
  -e CLOUDINARY_API_SECRET=local-secret \
  aionn-catalog-service
```

In the workspace Docker Compose stack, start it with `infra/scripts/start-local.ps1`; the service connects to `postgres-catalog`, Redis, Eureka, Kafka, and OpenSearch (`opensearch:9200`), and reads optional overrides from `envs/catalog.env`. Local demo products/reviews can be seeded with `infra/scripts/seed-demo.ps1`. In Kubernetes, `aionn-infra` runs `aionn-catalog-service` as one Deployment with startup/readiness/liveness probes on `/actuator/health*`; an init container waits for OpenSearch at `CATALOG_SEARCH_OPENSEARCH_HOST:9200` before the app starts.
