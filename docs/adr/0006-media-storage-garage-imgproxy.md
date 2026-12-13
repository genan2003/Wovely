# ADR 0006 — Media in a Garage object store, uploaded directly, served through imgproxy

- **Status**: accepted (2026-11-16) · PLAN.md 8.1
- **Deciders**: team (Garage chosen over RustFS, SeaweedFS and the last MinIO image; see "Options")

## Context
Product photos are free-text URLs (`Product.imageUrl`), so sellers must host images elsewhere and any URL is
hot-linked, a tracking and mixed-content risk. Review photos exist in the model, but the SPA always sends
`photoUrls: []`. Storing image bytes in MongoDB would bloat the shared database and route every byte through a
Java service. Uploaded files are also untrusted input: phone photos carry the uploader's GPS position in EXIF,
and image formats can carry scripts (SVG) or hidden payloads (polyglots).

PLAN.md named **MinIO**, but the MinIO community edition stopped publishing images in October 2025, its repository
was archived in April 2026, and its images were removed from Docker Hub in September 2026. Pinning a final image
would mean running unpatched storage, which CLAUDE.md §5 rules out.

## Decision
1. **A media service** (`backend/media`, :8084) owns uploads. Metadata lives in the `media` collection: owner,
   purpose (`LISTING` sellers only, `REVIEW`, `AVATAR`, `CHAT`, `DISPUTE` (private evidence, PLAN.md 9.2)), status, dimensions and a SHA-256.
2. **Garage v2.5.0** stores the bytes in one private bucket, `wovely-media`. Garage is a small single-binary
   S3 store built for self-hosting. It covers everything needed here: pre-signed URLs, lifecycle `Expiration`,
   path-style addressing. With `server --single-node --default-bucket`, it lays out the node and creates the
   bucket and key from `GARAGE_DEFAULT_*`, so no init container or admin API is needed. Its secrets come from the
   environment, and `infra/garage/garage.toml` holds none.
3. **Direct, pre-signed uploads.** `POST /api/media/uploads` returns a pre-signed `PUT` URL, valid 15 minutes,
   whose signature covers `Content-Type` **and** `Content-Length`. The store refuses any other size or type
   before a byte is written. URLs are signed for the page origin (`MEDIA_PUBLIC_URL`). nginx forwards
   `/wovely-media/` to Garage unchanged, PUT only, at most 8 MB. Uploads are therefore same-origin and need no
   CSP or CORS change, and the bytes never pass through the gateway or a Java service.
4. **Validate on confirm.** `POST /api/media/{id}/confirm` reads the upload and runs `ImageSanitizer`:
   - It identifies the type by **magic bytes**: JPEG, PNG or WebP. SVG, HTML, GIF and anything else are
     refused.
   - It checks dimensions from the **header before decoding**: 64 px to 10 000 px per side, at most 50 MP.
   - It decodes, applies the EXIF orientation and **re-encodes from pixels**: JPEG q0.9, or PNG when the image
     has transparency.
   - Re-encoding is what removes EXIF/GPS, XMP, comments, text chunks and polyglot payloads: nothing of the
     original file survives except its pixels.
   - Rejected uploads become `REJECTED` (422 with the reason) and are deleted.
   - Accepted ones are stored at `media/<id>.<ext>`, become `READY`, and are marked for the outbox in the same
     update.
5. **imgproxy v4.0.24 serves renditions.** The service hands out `thumb`/`card`/`full` URLs signed with
   HMAC-SHA256 under `/img/`, also same-origin through nginx. imgproxy reads only `s3://wovely-media/media/`
   (`IMGPROXY_ALLOWED_SOURCES`), never raw `incoming/` uploads, and picks AVIF or WebP from the `Accept` header.
   Unsigned or altered URLs get 403.
6. **Expiry.** A confirm deadline of 1 hour is enforced by `MediaService#expireStaleUploads` (every 5 minutes).
   S3 lifecycle rules count in whole days, so a bucket rule deleting `incoming/` after 1 day is only the backstop.
7. **Ownership across services** (*amended by PLAN.md 7.2*). Other services go through `MediaClient`
   (`wovely-common`):
   - `POST /internal/media/attach {ownerId, purpose, ids, attachedTo}` is all-or-nothing: 403 for someone
     else's media, 400 for a different purpose, 409 if not ready or already attached elsewhere. It marks the
     media `attachedTo` (e.g. `listing:<id>`) and returns `MediaRef`s that include the signed renditions, so no
     other service needs the imgproxy key.
   - `POST /internal/media/detach` deletes media the target no longer shows. With `delete: false` it only
     releases the media, which undoes an attach whose save failed.
   - An attached photo can't be deleted by its owner (409).
   - `MediaReady` is published to the `wovely.media` exchange through an outbox (ADR 0001 pattern).
8. **Legacy images** (*PLAN.md 7.2*). `POST /internal/media/import` fetches an image hosted elsewhere for the
   one-off migration of old listing URLs.
   - It is an SSRF surface, so it accepts https only, from the exact hosts in `MEDIA_IMPORT_ALLOWED_HOSTS`
     (default `images.unsplash.com`), with no redirects, short timeouts and the 8 MB cap. The result passes
     through the same `ImageSanitizer` as uploads.
   - It is idempotent per source and target.
   - `MediaClient` uses its own 30 s read timeout, because an import takes longer than the shared 5 s.
   - With every image same-origin, the CSP `img-src` narrowed to `'self' data: blob:`.

## Options considered
| Option | Why not |
|---|---|
| MinIO (pinned final image) | Archived and unmaintained, with no security fixes. |
| RustFS 1.0.x | MinIO-compatible and Apache-2.0, but only recently 1.0; the least proven. |
| SeaweedFS | Mature, but heavier (master, volume, filer and S3 gateway), and S3 lifecycle support is partial. |
| GridFS in MongoDB | Bloats the shared database, and every byte would pass through a Java service. |
| Proxy uploads through the service | Holds an 8 MB body per request in the JVM and through the gateway. Pre-signed PUTs avoid both. |

## Consequences
- + Photos are stored by us, private by default, and free of location data. Thumbnails come in modern formats.
- + The upload path cannot be abused for size, because size is in the signature. Nothing unvalidated can ever be
  served, because imgproxy can't read `incoming/`.
- − Two more containers to run (`garage`, `imgproxy`), plus five secrets in `.env`.
- − Garage's default key has read/write/owner rights and is shared with imgproxy, which only needs read access.
  A separate read-only key (`garage key create` + `bucket allow --read`) is a later hardening step.
- − Renditions use capability URLs: anyone holding a signed URL can view that image, including for `CHAT`
  media. The ids are random and the signature can't be forged, but per-request authorisation for private
  media would need an auth hop before imgproxy.
- − AGPL-3.0: irrelevant as long as Garage is run unmodified.
- Follow-ups: PLAN 7.2 attaches media to listings and reviews; the CSP `img-src https:` then narrows to `'self'`.
