# ADR 0008: Find listings by photo with a Python CLIP sidecar, a pHash fallback and OpenSearch k-NN

- **Status**: accepted (2026-12-08) · PLAN.md 7.3
- **Deciders**: team (chose "vision sidecar + pHash" over "pHash only", 2026-12-08)

## Context
Story 2's key feature is a seller at a craft fair recording a sale by snapping a photo of the item, without
scrolling through their listings. The manual-order screen could only list every product; it had no search by name
or by photo. A perceptual hash finds only near-identical pictures. A new photo of the same mug from another angle
needs a learned image embedding, and the mature tooling for that (PyTorch, open_clip) is Python.

## Decision
1. **`services/vision`, a Python 3.12 FastAPI sidecar.**
   - It exposes `POST /internal/embed`: raw JPEG, PNG or WebP in, at most 8 MB, guarded against decompression bombs.
     The answer is an L2-normalised 512-d embedding from **open_clip ViT-B/32, `laion2b_s34b_b79k`**, run on CPU
     with torch 2.5.1 from the CPU-only index.
   - The weights are downloaded at build time and the container runs with `HF_HUB_OFFLINE=1`, so it never fetches
     anything at runtime.
   - It is internal only: it checks the same `X-Internal-Api-Key` as `/internal/**` in Java, has no OpenAPI or
     docs pages, and the gateway never routes to it. It runs as a non-root user.
   - pytest runs in the image's `test` stage. That covers the API contract plus the real model: deterministic
     output, the same photo resized and re-encoded scoring above 0.95, and a different item scoring lower.
2. **Media owns the features.**
   - Listing photos and a new seller-only, private purpose, **`LOOKUP`**, are analysed in a background job.
   - The job always computes a 64-bit DCT **pHash** in Java (exact box filter, so textures don't cause moiré), and
     asks vision for the embedding.
   - When vision is down, the pHash is stored at once and the embedding is retried with exponential back-off, up to
     8 attempts. Uploads never wait for inference.
   - Lookup photos can't be attached to anything and are deleted after an hour.
   - Existing listing photos are backfilled once at startup.
   - An analysed photo attached to a listing publishes **`MediaAnalyzed`** through the outbox.
   - `POST /internal/media/features` returns stored features. `POST /internal/media/{id}/analyze` returns the
     caller's own photo, analysed on the spot, and checks that the caller owns it.
3. **Search keeps a photos index**, `wovely-photos`: one document per listing photo, with an HNSW `knn_vector`
   (Lucene engine, cosine similarity) and a `phash` field. It is fed from two sides:
   - **Membership**, from `ProductChanged`, which now carries `photoIds`. It is guarded by the listing version;
     ARCHIVED listings and removed photos are switched off.
   - **Features**, from media (on `ProductChanged` and on `MediaAnalyzed`).

   The index is updated in place, not alias-swapped, and a full reindex replays both sides.
4. **`POST /api/search/photo-lookup`** is for sellers only, and the acting seller comes from the JWT.
   - Media first confirms that the caller owns the photo (403 otherwise).
   - With an embedding: a filtered k-NN over the caller's own listings, compared only against vectors from the same
     model.
   - Without one: a pHash Hamming-distance script that keeps near-duplicates only (at most 12 bits differ).
   - The best photo per listing is kept, and the top 5 are returned with a similarity, name, cover, price and stock.
   - The gateway routes this endpoint without the catalog's products fallback.
5. **SPA**: the manual-order screen gets "Find by name" (case- and accent-insensitive) and "Find by photo"
   (camera capture on phones), and shows matches with "NN% alike" and an "Add to sale" action. A newer photo
   cancels a search still in flight.

## Consequences
- The vision image is **about 2.8 GB uncompressed** (CPU torch plus about 600 MB of weights), more than the plan's
  estimate of about 1 GB. It is built once and cached. CPU inference takes about 1 s per photo with 2 threads.
- Feature quality differs by path. With an embedding, a new photo of the same item is recognised. With pHash only,
  just near-identical pictures are, and the UI says so. pHash compares luminance structure, so items that differ
  only in colour look alike to it (see `PerceptualHashTest`).
- Changing the model means a new `embeddingModel` value. Vectors from different models are never compared, so a
  backfill (clearing `embedding` on media) and a reindex move everything over.
- Another internal contract: `MediaAnalyzed` and `photoIds` are in `events.asyncapi.yaml` and checked by
  `EventContractTest`.

## Options considered
- **pHash only**: tiny and fast, but it fails the real scenario (a new photo of the item).
- **ONNX Runtime in the Java media service**: avoids a Python service, but needs model conversion and a second
  preprocessing pipeline to keep exactly in line with CLIP's. Revisit if the image size matters more than
  maintenance.
- **A hosted vision API**: it would send sellers' photos to a third party, and it is not available offline or in CI.
- **A separate vector database (Qdrant, Milvus)**: OpenSearch already runs (ADR 0007) and its k-NN with filters is
  enough at a few hundred photos per seller.
