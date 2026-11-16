#!/usr/bin/env python3
"""Regenerates the media-service test fixtures (PLAN.md 8.1). Needs Pillow; output is committed.

    python3 scripts/fixtures/media_fixtures.py

Every photo carries EXIF with a GPS position and the marker text GPS-SECRET in ImageDescription, so a test can
prove the stored copy no longer contains them. The JPEG is stored rotated (EXIF orientation 6), like a phone photo.
"""
import io
import os
from PIL import Image, ImageDraw

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
TARGETS = [os.path.join(ROOT, "backend/media/src/test/resources/fixtures"), os.path.join(ROOT, "postman/fixtures")]
MARKER = "GPS-SECRET 45.79N 24.15E"  # Sibiu


def exif(orientation=1):
    e = Image.Exif()
    e[0x010E] = MARKER          # ImageDescription
    e[0x0112] = orientation     # Orientation
    # assigned as a whole: Pillow does not save GPS tags written through get_ifd() on a new Exif
    e[0x8825] = {1: "N", 2: (45.0, 47.0, 24.0), 3: "E", 4: (24.0, 9.0, 0.0)}
    return e


def photo(w, h):
    """Left half madder red, right half indigo, so a test can tell whether the rotation was applied."""
    img = Image.new("RGB", (w, h), (179, 58, 46))
    ImageDraw.Draw(img).rectangle([w // 2, 0, w, h], fill=(48, 63, 133))
    return img


def write(name, data):
    for target in TARGETS:
        os.makedirs(target, exist_ok=True)
        with open(os.path.join(target, name), "wb") as f:
            f.write(data)


def save(img, fmt, **kw):
    out = io.BytesIO()
    img.save(out, fmt, **kw)
    return out.getvalue()


write("photo-gps.jpg", save(photo(640, 480), "JPEG", quality=85, exif=exif(orientation=6)))
write("photo-gps.webp", save(photo(160, 120), "WEBP", quality=85, exif=exif()))
write("script.svg", b'<svg xmlns="http://www.w3.org/2000/svg" width="200" height="200">'
                    b'<script>alert(document.cookie)</script><rect width="200" height="200"/></svg>\n')


def woven(w, h, warp, weft, motif):
    """A small woven-looking demo photo for the seed data: warp/weft stripes and a centred motif."""
    img = Image.new("RGB", (w, h), warp)
    d = ImageDraw.Draw(img)
    for y in range(0, h, 24):
        d.rectangle([0, y, w, y + 9], fill=weft)
    for x in range(0, w, 48):
        d.rectangle([x, 0, x + 5, h], fill=warp)
    d.ellipse([w // 3, h // 3, 2 * w // 3, 2 * h // 3], fill=motif)
    return img


# Demo photos for the Postman seed collection (postman/fixtures only)
SEED = {"seed-mug.jpg": ((35, 46, 102), (231, 226, 211), (150, 41, 47)),
        "seed-basket.jpg": ((196, 154, 44), (231, 226, 211), (76, 95, 46)),
        "seed-vase.jpg": ((76, 95, 46), (219, 213, 195), (35, 46, 102))}
for name, (warp, weft, motif) in SEED.items():
    with open(os.path.join(ROOT, "postman", "fixtures", name), "wb") as f:
        f.write(save(woven(960, 720, warp, weft, motif), "JPEG", quality=85))

print("fixtures written to", ", ".join(os.path.relpath(t, ROOT) for t in TARGETS))
