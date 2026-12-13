#!/usr/bin/env python3
"""Generates postman/Wovely.postman_collection.json and postman/Wovely.seed.postman_collection.json.

Edit the request definitions here, then run:  python3 scripts/postman/build_collection.py
The JSON files are the artefacts Postman/newman use; this script keeps them consistent
(auth headers, variable names, shared test snippets).

The main collection is an ordered scenario: each folder relies on variables set by earlier ones
(tokens, ids). Run the whole collection, not single folders, unless you set the variables yourself.
"""
import json
import os
import uuid

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT_DIR = os.path.join(ROOT, "postman")

# --------------------------------------------------------------------------- helpers

def js(*lines):
    return [l for block in lines for l in block.strip("\n").split("\n")]


def status(*codes):
    if len(codes) == 1:
        return f"""pm.test("status is {codes[0]}", () => pm.response.to.have.status({codes[0]}));"""
    arr = ", ".join(str(c) for c in codes)
    return f"""pm.test("status is one of [{arr}]", () => pm.expect(pm.response.code).to.be.oneOf([{arr}]));"""


def req(name, method, url, *, token=None, body=None, tests="", pre="", description="", headers=None, file=None):
    extra = [{"key": k, "value": v} for k, v in (headers or {}).items()]
    headers = ([{"key": "Content-Type", "value": "application/json"}] if body is not None else []) + extra
    item = {
        "name": name,
        "request": {
            "method": method,
            "header": headers,
            "url": url,
            "description": description,
        },
        "event": [],
    }
    if token:
        item["request"]["auth"] = {
            "type": "bearer",
            "bearer": [{"key": "token", "value": "{{" + token + "}}", "type": "string"}],
        }
    else:
        item["request"]["auth"] = {"type": "noauth"}
    if file is not None:
        # binary body from a repo-relative path; newman resolves it against its working directory (repo root)
        item["request"]["body"] = {"mode": "file", "file": {"src": file}}
    if body is not None:
        item["request"]["body"] = {
            "mode": "raw",
            "raw": json.dumps(body, indent=2) if not isinstance(body, str) else body,
            "options": {"raw": {"language": "json"}},
        }
    if pre:
        item["event"].append({"listen": "prerequest", "script": {"type": "text/javascript", "exec": js(pre)}})
    if tests:
        item["event"].append({"listen": "test", "script": {"type": "text/javascript", "exec": js(tests)}})
    return item


def folder(name, description, items):
    return {"name": name, "description": description, "item": items}


CORE = "{{baseUrlCore}}"
PRODUCTS = "{{baseUrlProducts}}"
INVENTORY = "{{baseUrlInventory}}"
MEDIA = "{{baseUrlMedia}}"
SEARCH = "{{baseUrlSearch}}"
NOTIFY = "{{baseUrlNotifications}}"
PAYMENTS = "{{baseUrlPayments}}"
MAILPIT = "{{baseUrlMailpit}}"
GATEWAY = "{{baseUrlGateway}}"
WEB = "{{baseUrlWeb}}"
JSON_OK = 'const body = pm.response.json();'

# PLAN.md 8.1 — media service. Fixture sizes are read here, because each signed URL binds the exact Content-Length.
FIXTURES = os.path.join(ROOT, "postman", "fixtures")
PHOTO, SVG = "postman/fixtures/photo-gps.jpg", "postman/fixtures/script.svg"
size_of = lambda path: os.path.getsize(os.path.join(ROOT, path))
PHOTO_SIZE = os.path.getsize(os.path.join(ROOT, PHOTO))
SVG_SIZE = os.path.getsize(os.path.join(ROOT, SVG))


def ticket(name, token, purpose, content_type, size, prefix, expect=201):
    return req(name, "POST", f"{MEDIA}/api/media/uploads", token=token,
               body={"purpose": purpose, "contentType": content_type, "sizeBytes": size},
               tests=f"""{status(expect)}
{JSON_OK}
pm.test("a pre-signed PUT on the page origin, bound to type and size", () => {{
  pm.expect(body.method).to.eql("PUT");
  pm.expect(body.headers["Content-Type"]).to.eql("{content_type}");
  pm.expect(body.uploadUrl).to.include("/wovely-media/incoming/" + body.id).and.include("X-Amz-Signature=");
  pm.expect(body.uploadUrl).to.match(/[?&]X-Amz-SignedHeaders=[^&]*content-length/);
  pm.expect(new Date(body.confirmBy) > new Date(body.urlExpiresAt)).to.be.true;
}});
pm.collectionVariables.set("{prefix}Id", body.id);
pm.collectionVariables.set("{prefix}UploadUrl", body.uploadUrl);""")


def upload(name, prefix, content_type, src, expect=200):
    return req(name, "PUT", "{{" + prefix + "UploadUrl}}", headers={"Content-Type": content_type}, file=src,
               tests=status(expect))



def confirm(name, prefix, token):
    """Confirm an upload and keep its id for attaching (PLAN.md 7.2)."""
    return req(name, "POST", f"{MEDIA}/api/media/{{{{{prefix}Id}}}}/confirm", token=token,
               tests=f"""{status(200)}
pm.test("READY", () => pm.expect(pm.response.json().status).to.eql("READY"));""")


def photo_upload(label, token, purpose, prefix, src=PHOTO):
    """Ticket, PUT and confirm: a ready photo whose id is in {{<prefix>Id}}."""
    return [ticket(f"{label}: ticket", token, purpose, "image/jpeg", size_of(src), prefix),
            upload(f"{label}: upload", prefix, "image/jpeg", src),
            confirm(f"{label}: confirm", prefix, token)]

NO_TOKEN_REJECTED = status(401)

# --------------------------------------------------------------------------- Auth

# Session cookies (PLAN.md 11.2): the refresh token only travels as an HttpOnly cookie, its CSRF companion as a
# readable cookie echoed in X-XSRF-TOKEN. Requests send the cookie explicitly from collection variables, so the
# scenario never depends on newman's cookie jar (which also holds whichever user signed in last).
SET_COOKIES = """
const setCookies = pm.response.headers.filter(h => h.key.toLowerCase() === "set-cookie").map(h => h.value);
const setCookie = name => setCookies.find(v => v.startsWith(name + "="));
const cookieValue = name => { const c = setCookie(name); return c === undefined ? undefined : c.split(";")[0].slice(name.length + 1); };
"""


def keep_session(refresh_var, csrf_var):
    """Test snippet: store the session cookies of the response in collection variables."""
    return f"""{SET_COOKIES}
pm.test("rotated session cookies are set", () => {{
  pm.expect(cookieValue("wovely_refresh")).to.be.a("string").and.not.empty;
  pm.expect(cookieValue("XSRF-TOKEN")).to.be.a("string").and.not.empty;
}});
pm.collectionVariables.set("{refresh_var}", cookieValue("wovely_refresh"));
pm.collectionVariables.set("{csrf_var}", cookieValue("XSRF-TOKEN"));"""


def session_headers(refresh_var, csrf_var=None):
    h = {"Cookie": "wovely_refresh={{" + refresh_var + "}}"}
    if csrf_var:
        h["X-XSRF-TOKEN"] = "{{" + csrf_var + "}}"
    return h


CLEARS_COOKIES = f"""{SET_COOKIES}
pm.test("clears both session cookies", () => {{
  pm.expect(setCookie("wovely_refresh")).to.match(/^wovely_refresh=;/).and.to.include("Max-Age=0");
  pm.expect(setCookie("XSRF-TOKEN")).to.match(/^XSRF-TOKEN=;/).and.to.include("Max-Age=0");
}});"""


def mailed_token(address_var, path, token_var, label, tries=40):
    """Test script for a GET on Mailpit's search: waits for an email to {{address_var}} whose link opens `path`,
    reads the full message and stores the token from the link in `token_var`. The token exists only in the email."""
    return f"""const address = pm.collectionVariables.get("{address_var}");
const mailpit = pm.variables.replaceIn("{{{{baseUrlMailpit}}}}");
const find = (left) => pm.sendRequest({{ url: mailpit + "/api/v1/search?query=" + encodeURIComponent("to:" + address), method: "GET" }}, (err, res) => {{
  const ids = !err && res.code === 200 ? (res.json().messages || []).map(m => m.ID) : [];
  const next = (i) => {{
    if (i >= Math.min(ids.length, 5)) {{ return left === 0 ? fail() : setTimeout(() => find(left - 1), 500); }}
    pm.sendRequest({{ url: mailpit + "/api/v1/message/" + ids[i], method: "GET" }}, (e2, msg) => {{
      const text = !e2 && msg.code === 200 ? msg.json().Text || "" : "";
      const m = text.match(/{path.replace('/', '\\/')}\\?token=([A-Za-z0-9_%-]+)/);
      if (m) {{
        pm.collectionVariables.set("{token_var}", decodeURIComponent(m[1]));
        pm.test("{label}", () => pm.expect(m[1]).to.have.length.above(40));
        pm.test("the email links to the public site, never to a service", () => pm.expect(text).to.not.match(/:808[0-9]/));
      }} else {{ next(i + 1); }}
    }});
  }};
  next(0);
}});
const fail = () => pm.test("{label}", () => pm.expect.fail("no email with a " + "{path}" + " link for " + address));
find({tries});"""

def signin(name, user, pwd, token_var, id_var):
    return req(
        f"Sign in as {name}", "POST", f"{CORE}/api/auth/signin",
        body={"username": user, "password": pwd},
        tests=f"""
{status(200)}
{JSON_OK}
pm.test("returns a bearer token, id and roles", () => {{
  pm.expect(body.accessToken).to.be.a("string").and.not.empty;
  pm.expect(body.tokenType).to.eql("Bearer");
  pm.expect(body.id).to.be.a("string").and.not.empty;
  pm.expect(body.roles).to.be.an("array").that.is.not.empty;
}});
pm.test("short-lived access token (PLAN 2.9)", () => pm.expect(body.expiresInMs).to.be.at.most(3600000));
{SET_COOKIES}
pm.test("refresh token only as an HttpOnly cookie, never in the body (PLAN 11.2)", () => {{
  pm.expect(body).to.not.have.property("refreshToken");
  const refresh = setCookie("wovely_refresh");
  pm.expect(refresh, "wovely_refresh cookie").to.be.a("string");
  ["HttpOnly", "Secure", "SameSite=Strict", "Path=/api/auth"].forEach(flag => pm.expect(refresh).to.include(flag));
}});
pm.test("readable CSRF cookie for the double submit (PLAN 11.2)", () => {{
  const csrf = setCookie("XSRF-TOKEN");
  pm.expect(csrf, "XSRF-TOKEN cookie").to.be.a("string").and.not.include("HttpOnly");
  ["Secure", "SameSite=Strict", "Path=/;"].forEach(flag => pm.expect(csrf).to.include(flag));
}});
pm.collectionVariables.set("{token_var}", body.accessToken);
pm.collectionVariables.set("{id_var}", body.id);
""")

auth = folder("Auth", "Signs in the seeded users and stores tokens/ids used by every later folder.", [
    signin("admin", "admin", "admin123", "adminToken", "adminId"),
    signin("seller", "seller", "seller123", "sellerToken", "sellerId"),
    signin("buyer", "testuser", "user123", "buyerToken", "buyerId"),
    req("Seller token carries ROLE_SELLER", "POST", f"{CORE}/api/auth/signin",
        body={"username": "seller", "password": "seller123"},
        tests=f"""{status(200)}
pm.test("roles contain ROLE_SELLER", () => pm.expect(pm.response.json().roles).to.include("ROLE_SELLER"));"""),
    req("Sign up new buyer", "POST", f"{CORE}/api/auth/signup",
        pre="""
const suffix = Date.now().toString(36);
pm.collectionVariables.set("newUsername", ("qa_" + suffix).slice(0, 20));
pm.collectionVariables.set("newEmail", "qa_" + suffix + "@wovely.test");
""",
        body={"username": "{{newUsername}}", "email": "{{newEmail}}", "password": "secret123"},
        tests=f"""{status(200)}
pm.test("success message", () => pm.expect(pm.response.json().message).to.match(/registered successfully/i));"""),
    req("Sign in as new buyer", "POST", f"{CORE}/api/auth/signin",
        body={"username": "{{newUsername}}", "password": "secret123"},
        tests=f"""{status(200)}
{JSON_OK}
pm.test("new user has only ROLE_USER", () => pm.expect(body.roles).to.eql(["ROLE_USER"]));
pm.collectionVariables.set("newUserToken", body.accessToken);
pm.collectionVariables.set("newUserId", body.id);"""),
    req("New buyer's confirmation email arrived (PLAN 9.1, Mailpit)", "GET", f"{MAILPIT}/api/v1/search?query=to:{{{{newEmail}}}}",
        tests=mailed_token("newEmail", "/verify-email", "newUserVerifyToken", "a verify-email link for the new buyer")),
    req("New buyer confirms the address (checkout needs it)", "POST", f"{CORE}/api/auth/verify-email",
        body={"token": "{{newUserVerifyToken}}"}, tests=status(200)),
    req("Second session for refresh tests", "POST", f"{CORE}/api/auth/signin",
        body={"username": "{{newUsername}}", "password": "secret123"},
        tests=f"""{status(200)}
{keep_session("refreshA", "csrfA")}"""),
    req("Refresh with the cookie but no CSRF header → 403 (PLAN 11.2)", "POST", f"{CORE}/api/auth/refresh",
        headers=session_headers("refreshA"),
        tests=f"""{status(403)}
pm.test("names the CSRF check", () => pm.expect(pm.response.json().message).to.match(/CSRF/));
pm.test("leaves the cookies alone", () => pm.expect(pm.response.headers.has("Set-Cookie")).to.be.false);"""),
    req("Refresh with a guessed CSRF token → 403", "POST", f"{CORE}/api/auth/refresh",
        headers={**session_headers("refreshA"), "X-XSRF-TOKEN": "guessed"}, tests=status(403)),
    req("Refresh token in the body is no longer accepted → 401", "POST", f"{CORE}/api/auth/refresh",
        body={"refreshToken": "{{refreshA}}"}, tests=status(401)),
    req("Refresh → new access token + rotated cookies (PLAN 2.9, 11.2)", "POST", f"{CORE}/api/auth/refresh",
        headers=session_headers("refreshA", "csrfA"),
        tests=f"""{status(200)}
{JSON_OK}
pm.test("new access token, no refresh token in the body", () => {{
  pm.expect(body.accessToken).to.be.a("string").and.not.empty;
  pm.expect(body).to.not.have.property("refreshToken");
  pm.expect(body.username).to.eql(pm.collectionVariables.get("newUsername"));
}});
{keep_session("refreshB", "csrfB")}
pm.test("both cookies rotated", () => {{
  pm.expect(pm.collectionVariables.get("refreshB")).to.not.eql(pm.collectionVariables.get("refreshA"));
  pm.expect(pm.collectionVariables.get("csrfB")).to.not.eql(pm.collectionVariables.get("csrfA"));
}});"""),
    req("Same spent cookie again at once (a second tab) → 200, not theft", "POST", f"{CORE}/api/auth/refresh",
        headers=session_headers("refreshA", "csrfA"),
        description="Tabs share cookies, so two refreshes can race. A reuse within REFRESH_REUSE_GRACE_MS (10 s) "
                    "of the rotation gets its own session while the successor is still live.",
        tests=f"""{status(200)}
{keep_session("refreshA2", "csrfA2")}"""),
    req("Forged sign-out without CSRF → 403", "POST", f"{CORE}/api/auth/signout",
        headers=session_headers("refreshB"),
        tests=f"""{status(403)}
pm.test("leaves the cookies alone", () => pm.expect(pm.response.headers.has("Set-Cookie")).to.be.false);"""),
    req("Sign out revokes the session and clears the cookies", "POST", f"{CORE}/api/auth/signout",
        headers=session_headers("refreshB", "csrfB"),
        tests=f"""{status(200)}
{CLEARS_COOKIES}"""),
    req("Signed-out cookie → 401 and cleared", "POST", f"{CORE}/api/auth/refresh",
        headers=session_headers("refreshB", "csrfB"),
        tests=f"""{status(401)}
{CLEARS_COOKIES}"""),
    req("Spent cookie once its successor is gone → 401 (theft detection)", "POST", f"{CORE}/api/auth/refresh",
        headers=session_headers("refreshA", "csrfA"), tests=status(401)),
    req("…and it revoked the whole family → 401", "POST", f"{CORE}/api/auth/refresh",
        headers=session_headers("refreshA2", "csrfA2"), tests=status(401)),
    req("Sign out without a cookie is idempotent", "POST", f"{CORE}/api/auth/signout",
        tests=f"""{status(200)}
{CLEARS_COOKIES}"""),
    req("Refresh with a garbage cookie → 401", "POST", f"{CORE}/api/auth/refresh",
        headers={"Cookie": "wovely_refresh=nope", "X-XSRF-TOKEN": "nope"}, tests=status(401)),
    req("Sign up with taken username → 400", "POST", f"{CORE}/api/auth/signup",
        body={"username": "seller", "email": "other@wovely.test", "password": "secret123"},
        tests=f"""{status(400)}
pm.test("explains username is taken", () => pm.expect(pm.response.json().message).to.match(/username is already taken/i));"""),
    req("Sign up with invalid email/short password → 400", "POST", f"{CORE}/api/auth/signup",
        body={"username": "ab", "email": "not-an-email", "password": "123"},
        tests=status(400)),
    req("Sign up as admin is rejected → 400 (PLAN 1.1)", "POST", f"{CORE}/api/auth/signup",
        body={"username": "wannabe_admin", "email": "wannabe@wovely.test", "password": "secret123", "roles": ["admin"]},
        tests=f"""{status(400)}
pm.test("explains admin cannot be self-assigned", () => pm.expect(pm.response.json().message).to.match(/cannot be self-assigned/i));"""),
    req("Sign up with an unknown role → 400", "POST", f"{CORE}/api/auth/signup",
        body={"username": "role_guess", "email": "role_guess@wovely.test", "password": "secret123", "roles": ["moderator"]},
        tests=f"""{status(400)}
pm.test("names the allowed roles", () => pm.expect(pm.response.json().message).to.match(/'user' or 'seller'/));"""),
    req("Sign up as a maker (seller)", "POST", f"{CORE}/api/auth/signup",
        pre="""
const suffix = Date.now().toString(36);
pm.collectionVariables.set("newSellerName", ("mk_" + suffix).slice(0, 20));
""",
        body={"username": "{{newSellerName}}", "email": "{{newSellerName}}@wovely.test", "password": "secret123", "roles": ["seller"]},
        tests=status(200)),
    req("New maker signs in with ROLE_SELLER", "POST", f"{CORE}/api/auth/signin",
        body={"username": "{{newSellerName}}", "password": "secret123"},
        tests=f"""{status(200)}
pm.test("seller role, no admin", () => {{
  const roles = pm.response.json().roles;
  pm.expect(roles).to.include("ROLE_SELLER");
  pm.expect(roles).to.not.include("ROLE_ADMIN");
}});
pm.collectionVariables.set("makerToken", pm.response.json().accessToken);"""),
    req("Sign in with wrong password → 401", "POST", f"{CORE}/api/auth/signin",
        body={"username": "seller", "password": "wrong-password"},
        tests=status(401)),
    req("Protected endpoint without token → 401", "GET", f"{CORE}/api/admin/users",
        tests=status(401)),
    req("Garbage token → 401", "GET", f"{CORE}/api/admin/users", token="garbageToken",
        tests=status(401),
        pre='pm.collectionVariables.set("garbageToken", "not.a.jwt");'),
    req("Get own profile", "GET", f"{CORE}/api/user/profile/{{{{sellerId}}}}", token="sellerToken",
        tests=f"""{status(200)}
pm.test("profile matches seller", () => pm.expect(pm.response.json().username).to.eql("seller"));"""),
    req("Update own profile", "PUT", f"{CORE}/api/user/profile/{{{{sellerId}}}}", token="sellerToken",
        body={"city": "Sibiu", "region": "Sibiu", "latitude": 45.7983, "longitude": 24.1256, "makerStory": "Weaving since 2010."},
        tests=status(200)),
    req("Buyer cannot read seller's private profile → 403 (PLAN 1.4)", "GET", f"{CORE}/api/user/profile/{{{{sellerId}}}}", token="buyerToken",
        tests=status(403)),
    req("Buyer cannot edit seller's profile → 403 (PLAN 1.4)", "PUT", f"{CORE}/api/user/profile/{{{{sellerId}}}}", token="buyerToken",
        body={"makerStory": "hacked"}, tests=status(403)),
    req("Public seller profile", "GET", f"{CORE}/api/public/users/seller/{{{{sellerId}}}}",
        tests=f"""{status(200)}
{JSON_OK}
pm.test("shows updated city", () => pm.expect(body.city).to.eql("Sibiu"));
pm.test("does not expose email", () => pm.expect(body).to.not.have.property("email"));"""),
])

def expect_stock(expected):
    """Inventory owns stock (PLAN 4.2) and the catalog's read model is fed by its events. Stock of cancelled and returned
    orders is released by a message too (PLAN 8.4), so poll both (up to ~5 s) until they show the value."""
    return f"""
(function pollInventory(left) {{
  pm.sendRequest({{ url: pm.variables.replaceIn("{{{{baseUrlInventory}}}}/api/inventory/seller/{{{{sellerId}}}}/product/{{{{productId}}}}"),
    method: "GET", header: {{ Authorization: "Bearer " + pm.collectionVariables.get("sellerToken") }} }}, (err, res) => {{
    const seen = err ? undefined : res.json().stockQuantity;
    if (seen === {expected} || left === 0) {{
      pm.test("inventory (stock owner) shows {expected}", () => pm.expect(seen).to.eql({expected}));
    }} else {{
      setTimeout(() => pollInventory(left - 1), 250);
    }}
  }});
}})(20);
(function pollCatalog(left) {{
  pm.sendRequest({{ url: pm.variables.replaceIn("{{{{baseUrlProducts}}}}/api/products/{{{{productId}}}}"), method: "GET" }}, (err, res) => {{
    const seen = err ? undefined : res.json().stockQuantity;
    if (seen === {expected} || left === 0) {{
      pm.test("catalog read model caught up to {expected} (event-driven)", () => pm.expect(seen).to.eql({expected}));
    }} else {{
      setTimeout(() => pollCatalog(left - 1), 250);
    }}
  }});
}})(20);"""


# --------------------------------------------------------------------------- Products

# PLAN.md 11.3 — what nginx (the SPA server) sends. The policy text itself is checked by e2e/csp.spec.ts.
CSP_SHELL = """
const csp = pm.response.headers.get("Content-Security-Policy") || "";
const directive = name => (csp.split(";").map(d => d.trim().split(/\\s+/)).find(d => d[0] === name) || []).slice(1);
const headerNonce = (directive("style-src").find(v => v.startsWith("'nonce-")) || "").slice(7, -1);
pm.test("strict CSP: scripts only from self, styles by per-response nonce", () => {
  pm.expect(directive("default-src")).to.eql(["'self'"]);
  pm.expect(directive("script-src")).to.eql(["'self'"]);
  pm.expect(directive("object-src")).to.eql(["'none'"]);
  pm.expect(directive("frame-ancestors")).to.eql(["'none'"]);
  pm.expect(csp).to.not.include("unsafe-eval");
  pm.expect(headerNonce).to.match(/^[0-9a-f]{32}$/);
});
pm.test("the page carries the same nonce and no placeholder", () => {
  const html = pm.response.text();
  pm.expect(html).to.not.include("__CSP_NONCE__");
  pm.expect(html).to.match(new RegExp('ngcspnonce="' + headerNonce + '"', "i"));
  pm.expect(html, "no inline event handlers (critical-CSS onload)").to.not.match(/\\son[a-z]+=/i);
});
pm.test("hardening headers", () => {
  pm.expect(pm.response.headers.get("X-Content-Type-Options")).to.eql("nosniff");
  pm.expect(pm.response.headers.get("X-Frame-Options")).to.eql("DENY");
  pm.expect(pm.response.headers.get("Referrer-Policy")).to.eql("strict-origin-when-cross-origin");
  pm.expect(pm.response.headers.get("Cross-Origin-Opener-Policy")).to.eql("same-origin");
  pm.expect(pm.response.headers.get("Permissions-Policy")).to.include("camera=()").and.include("geolocation=(self)");
});
pm.test("the shell is never cached (its nonce is single-use)", () =>
  pm.expect(pm.response.headers.get("Cache-Control")).to.eql("no-store"));
"""

web = folder("Web security headers", "PLAN.md 11.3 — nginx serves the SPA with a strict Content-Security-Policy "
             "(fresh nonce per response), Permissions-Policy, COOP and, behind TLS only, HSTS.", [
    req("Shell page has a strict CSP with a fresh nonce", "GET", f"{WEB}/",
        tests=f"""{status(200)}
{CSP_SHELL}
pm.test("no HSTS over plain HTTP", () => pm.expect(pm.response.headers.has("Strict-Transport-Security")).to.be.false);
pm.collectionVariables.set("cspNonce", headerNonce);"""),
    req("Deep link gets the same headers and a different nonce", "GET", f"{WEB}/seller/orders",
        tests=f"""{status(200)}
{CSP_SHELL}
pm.test("nonce differs per response", () => pm.expect(headerNonce).to.not.eql(pm.collectionVariables.get("cspNonce")));"""),
    req("HSTS when TLS is terminated in front of nginx", "GET", f"{WEB}/",
        headers={"X-Forwarded-Proto": "https"},
        tests=f"""{status(200)}
pm.test("Strict-Transport-Security for a year", () =>
  pm.expect(pm.response.headers.get("Strict-Transport-Security")).to.eql("max-age=31536000; includeSubDomains"));"""),
    req("Static assets carry the headers too", "GET", f"{WEB}/favicon.svg",
        tests=f"""{status(200)}
pm.test("nosniff and CSP on assets", () => {{
  pm.expect(pm.response.headers.get("X-Content-Type-Options")).to.eql("nosniff");
  pm.expect(pm.response.headers.get("Content-Security-Policy")).to.include("script-src 'self'");
}});"""),
    req("/internal stays unreachable from the browser side", "GET", f"{WEB}/internal/inventory/stock/x",
        tests=status(404)),
])

products = folder("Products", "Catalog, categories, seller product management and admin listing moderation.", [
    req("List categories", "GET", f"{PRODUCTS}/api/categories",
        tests=f"""{status(200)}
pm.test("seeded categories exist", () => pm.expect(pm.response.json()).to.be.an("array").that.is.not.empty);"""),
    req("List root categories", "GET", f"{PRODUCTS}/api/categories/roots",
        tests=f"""{status(200)}
const roots = pm.response.json();
pm.test("roots is a non-empty array", () => pm.expect(roots).to.be.an("array").that.is.not.empty);
pm.collectionVariables.set("rootCategoryId", roots[0].id);
pm.collectionVariables.set("rootCategoryName", roots[0].name);"""),
    req("List sub-categories", "GET", f"{PRODUCTS}/api/categories/children/{{{{rootCategoryId}}}}",
        tests=f"""{status(200)}
pm.test("is an array", () => pm.expect(pm.response.json()).to.be.an("array"));"""),
    req("Anonymous cannot create product → 401 (PLAN 1.2)", "POST", f"{PRODUCTS}/api/products",
        body={"name": "Spam", "price": 1, "sellerId": "{{sellerId}}"}, tests=status(401)),
    req("Buyer cannot create product → 403 (PLAN 1.2)", "POST", f"{PRODUCTS}/api/products", token="buyerToken",
        body={"name": "Spam", "price": 1}, tests=status(403)),
    *photo_upload("Seller's listing photo", "sellerToken", "LISTING", "listingPhoto"),
    *photo_upload("Another maker's photo", "makerToken", "LISTING", "makerPhoto"),
    req("Writing imageUrl is refused → 400 (PLAN 7.2)", "POST", f"{PRODUCTS}/api/products", token="sellerToken",
        body={"name": "QA", "price": 1, "imageUrl": "https://images.unsplash.com/photo-1"},
        tests=f"""{status(400)}
pm.test("explains the new way", () => pm.expect(pm.response.json().message).to.include("imageUrl is read-only"));"""),
    req("A photo without a description → 400", "POST", f"{PRODUCTS}/api/products", token="sellerToken",
        body={"name": "QA", "price": 1, "images": [{"mediaId": "{{listingPhotoId}}", "alt": " "}]}, tests=status(400)),
    req("Someone else's photo → 403, no listing (PLAN 7.2 IDOR)", "POST", f"{PRODUCTS}/api/products", token="sellerToken",
        body={"name": "QA stolen photo", "price": 1, "images": [{"mediaId": "{{makerPhotoId}}", "alt": "Not mine"}]},
        tests=f"""{status(403)}
pm.test("media's reason", () => pm.expect(pm.response.json().message).to.include("belongs to someone else"));"""),
    req("Seller creates product", "POST", f"{PRODUCTS}/api/products", token="sellerToken",
        body={
            "name": "QA Woven Basket", "description": "Hand-woven willow basket (Postman test).",
            "price": 42.5, "sellerId": "{{sellerId}}",
            "images": [{"mediaId": "{{listingPhotoId}}", "alt": "Willow basket on a linen cloth"}],
            "category": "{{rootCategoryName}}", "categoryPath": "{{rootCategoryName}}",
            "materials": ["willow"], "city": "Sibiu", "region": "Sibiu", "latitude": 45.7983, "longitude": 24.1256,
            "co2EmissionScore": "Low", "shippingMethod": "Carbon Neutral Courier",
            "isHandmade": True, "stockQuantity": 5, "lowStockThreshold": 2,
        },
        tests=f"""{status(201)}
{JSON_OK}
pm.test("belongs to the seller", () => pm.expect(body.sellerId).to.eql(pm.collectionVariables.get("sellerId")));
pm.test("stock is 5", () => pm.expect(body.stockQuantity).to.eql(5));
pm.test("new listings await moderation (PENDING)", () => pm.expect(body.status).to.eql("PENDING"));
pm.test("carbon-neutral courier → LOW delivery emission (PLAN 3.5)", () => pm.expect(body.deliveryEmission).to.eql("LOW"));
pm.test("price stored as whole cents, shown as a decimal too (PLAN 7.5)", () => {{
  pm.expect(body.priceCents).to.eql(4250);
  pm.expect(body.price).to.eql(42.5);
}});
pm.test("the photo is attached with its description; imageUrl is the cover (PLAN 7.2)", () => {{
  pm.expect(body.images).to.have.lengthOf(1);
  pm.expect(body.images[0].mediaId).to.eql(pm.collectionVariables.get("listingPhotoId"));
  pm.expect(body.images[0].alt).to.eql("Willow basket on a linen cloth");
  pm.expect(body.images[0].urls.card).to.match(/^[/]img[/]/);
  pm.expect(body.imageUrl).to.eql(body.images[0].urls.card);
}});
pm.collectionVariables.set("productId", body.id);
pm.collectionVariables.set("productPrice", body.price);"""),
    req("A photo in use can't be deleted by its owner → 409", "DELETE", f"{MEDIA}/api/media/{{{{listingPhotoId}}}}",
        token="sellerToken", tests=status(409)),
    *photo_upload("Replacement photo", "sellerToken", "LISTING", "newPhoto"),
    req("Seller replaces the photo; the new one is the cover", "PUT", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}/product/{{{{productId}}}}",
        token="sellerToken", body={"images": [{"mediaId": "{{newPhotoId}}", "alt": "The basket handle, close up"}]},
        tests=f"""{status(200)}
{JSON_OK}
pm.test("only the new photo", () => {{
  pm.expect(body.images.map(i => i.mediaId)).to.eql([pm.collectionVariables.get("newPhotoId")]);
  pm.expect(body.imageUrl).to.eql(body.images[0].urls.card);
}});"""),
    req("The replaced photo was deleted", "GET", f"{MEDIA}/api/media/{{{{listingPhotoId}}}}", token="sellerToken",
        tests=f"""{status(200)}
pm.test("DELETED", () => pm.expect(pm.response.json().status).to.eql("DELETED"));"""),
    req("The same photo listed twice → 400", "PUT", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}/product/{{{{productId}}}}",
        token="sellerToken", body={"images": [{"mediaId": "{{newPhotoId}}", "alt": "a"}, {"mediaId": "{{newPhotoId}}", "alt": "b"}]},
        tests=status(400)),
    req("Price with three decimals → 400, never rounded (PLAN 7.5)", "POST", f"{PRODUCTS}/api/products", token="sellerToken",
        body={"name": "QA Rounding Basket", "price": 12.345, "category": "{{rootCategoryName}}", "stockQuantity": 1},
        tests=status(400)),
    req("Pending product is not in the public catalog", "GET", f"{PRODUCTS}/api/products",
        tests=f"""{status(200)}
pm.test("not listed before approval", () => pm.expect(pm.response.json().map(p => p.id)).to.not.include(pm.collectionVariables.get("productId")));"""),
    req("Admin approves product", "PUT", f"{PRODUCTS}/api/products/admin/{{{{productId}}}}/status", token="adminToken",
        body={"status": "APPROVED"},
        tests=f"""{status(200)}
pm.test("status is APPROVED", () => pm.expect(pm.response.json().status).to.eql("APPROVED"));"""),
    req("Invalid moderation status → 400", "PUT", f"{PRODUCTS}/api/products/admin/{{{{productId}}}}/status", token="adminToken",
        body={"status": "MAYBE"}, tests=status(400)),
    req("Buyer cannot moderate products → 403", "PUT", f"{PRODUCTS}/api/products/admin/{{{{productId}}}}/status", token="buyerToken",
        body={"status": "REJECTED"}, tests=status(403)),
    req("Admin lists pending products", "GET", f"{PRODUCTS}/api/products/admin/pending", token="adminToken",
        tests=f"""{status(200)}
pm.test("is an array, even when empty", () => pm.expect(pm.response.json()).to.be.an("array"));"""),
    req("Catalog contains approved product", "GET", f"{PRODUCTS}/api/products",
        tests=f"""{status(200)}
const list = pm.response.json();
pm.test("only APPROVED products are listed", () => list.forEach(p => pm.expect(p.status).to.eql("APPROVED")));
pm.test("contains the new product", () => pm.expect(list.map(p => p.id)).to.include(pm.collectionVariables.get("productId")));"""),
    req("Catalog filter: eco + price range", "GET", f"{PRODUCTS}/api/products?isEco=true&minPrice=10&maxPrice=100&city=sib",
        tests=f"""{status(200)}
const list = pm.response.json();
pm.test("all results match filters", () => list.forEach(p => {{
  pm.expect(p.deliveryEmission).to.be.oneOf(["ZERO", "LOW"]);
  pm.expect(p.price).to.be.within(10, 100);
  pm.expect(p.city.toLowerCase()).to.include("sib");
}}));
pm.test("new product matches", () => pm.expect(list.map(p => p.id)).to.include(pm.collectionVariables.get("productId")));"""),
    req("Catalog pagination (PLAN 2.10)", "GET", f"{PRODUCTS}/api/products?page=0&size=1",
        tests=f"""{status(200)}
pm.test("at most one item", () => pm.expect(pm.response.json().length).to.be.at.most(1));
pm.test("X-Total-Count header", () => pm.expect(Number(pm.response.headers.get("X-Total-Count"))).to.be.at.least(1));"""),
    req("Catalog filter input is regex-quoted", "GET", f"{PRODUCTS}/api/products?city=.*",
        tests=f"""{status(200)}
pm.test("'.*' matches literally, not everything", () => pm.response.json().forEach(p => pm.expect(p.city).to.include(".*")));"""),
    req("Get product by id", "GET", f"{PRODUCTS}/api/products/{{{{productId}}}}",
        tests=f"""{status(200)}
pm.test("name matches", () => pm.expect(pm.response.json().name).to.eql("QA Woven Basket"));"""),
    req("Get unknown product → 404", "GET", f"{PRODUCTS}/api/products/000000000000000000000000",
        tests=status(404)),
    req("Seller inventory view", "GET", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}", token="sellerToken",
        tests=f"""{status(200)}
{JSON_OK}
pm.test("has items and counters", () => {{
  pm.expect(body.items).to.be.an("array");
  pm.expect(body).to.include.keys("totalItems", "lowStockCount", "outOfStockCount");
}});
pm.test("contains the new product", () => pm.expect(body.items.map(i => i.id)).to.include(pm.collectionVariables.get("productId")));"""),
    req("Seller dashboard", "GET", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}/dashboard", token="sellerToken",
        tests=f"""{status(200)}
pm.test("has summary keys", () => pm.expect(pm.response.json()).to.include.keys("totalProducts", "inStock", "lowStock", "outOfStock", "categoryBreakdown"));"""),
    req("Seller sets stock to 10", "PUT", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}/product/{{{{productId}}}}/stock", token="sellerToken",
        body={"quantity": 10},
        tests=f"""{status(200)}
pm.test("stock is 10", () => pm.expect(pm.response.json().stockQuantity).to.eql(10));"""),
    req("Seller updates product", "PUT", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}/product/{{{{productId}}}}", token="sellerToken",
        body={
            "name": "QA Woven Basket", "description": "Updated description.", "price": 45.0,
            "category": "{{rootCategoryName}}", "categoryPath": "{{rootCategoryName}}",
            "city": "Sibiu", "region": "Sibiu", "latitude": 45.7983, "longitude": 24.1256, "co2EmissionScore": "Low",
            "shippingMethod": "Carbon Neutral Courier", "isHandmade": True, "lowStockThreshold": 2,
        },
        tests=f"""{status(200)}
{JSON_OK}
pm.test("price updated", () => pm.expect(body.price).to.eql(45));
pm.test("stock unchanged", () => pm.expect(body.stockQuantity).to.eql(10));
pm.test("new description sends the listing back for review", () => pm.expect(body.status).to.eql("PENDING"));
pm.test("photos left out of the edit are kept (PLAN 7.2)", () => pm.expect(body.images).to.have.lengthOf(1));
pm.test("fields not sent are kept (materials)", () => pm.expect(body.materials).to.eql(["willow"]));
pm.collectionVariables.set("productPrice", body.price);"""),
    req("Resubmitted listing leaves the catalog", "GET", f"{PRODUCTS}/api/products",
        tests=f"""{status(200)}
pm.test("not listed while awaiting review", () => pm.expect(pm.response.json().map(p => p.id)).to.not.include(pm.collectionVariables.get("productId")));"""),
    req("Resubmitted listing is in the approval queue", "GET", f"{PRODUCTS}/api/products/admin/pending", token="adminToken",
        tests=f"""{status(200)}
pm.test("queue contains it", () => pm.expect(pm.response.json().map(p => p.id)).to.include(pm.collectionVariables.get("productId")));"""),
    req("Admin re-approves the edited listing", "PUT", f"{PRODUCTS}/api/products/admin/{{{{productId}}}}/status", token="adminToken",
        body={"status": "APPROVED", "reason": "Edit reviewed"},
        tests=f"""{status(200)}
pm.test("live again", () => pm.expect(pm.response.json().status).to.eql("APPROVED"));"""),
    req("Seller cannot approve their own listing; price-only edit stays live", "PUT", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}/product/{{{{productId}}}}", token="sellerToken",
        body={"price": 45.0, "status": "APPROVED"},
        tests=f"""{status(200)}
pm.test("still APPROVED (status in the body is ignored)", () => pm.expect(pm.response.json().status).to.eql("APPROVED"));"""),
    req("Invalid listing edit → 400", "PUT", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}/product/{{{{productId}}}}", token="sellerToken",
        body={"price": -5, "stockQuantity": -1}, tests=status(400)),
    req("Other seller cannot edit the listing → 403 (IDOR)", "PUT", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}/product/{{{{productId}}}}", token="buyerToken",
        body={"name": "Mine"}, tests=status(403)),
    req("Seller view of unknown product → 404", "GET", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}/product/000000000000000000000000", token="sellerToken",
        tests=f"""{status(404)}
pm.test("error body", () => pm.expect(pm.response.json()).to.include.keys("status", "error", "message", "path", "timestamp"));"""),
    req("Seller offers local pickup; claimed level is ignored (PLAN 3.5)", "PUT", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}/product/{{{{productId}}}}", token="sellerToken",
        body={
            "name": "QA Woven Basket", "description": "Updated description.", "price": 45.0,
            "category": "{{rootCategoryName}}", "categoryPath": "{{rootCategoryName}}",
            "city": "Sibiu", "region": "Sibiu", "latitude": 45.7983, "longitude": 24.1256, "co2EmissionScore": "High",
            "shippingMethod": "Express", "localPickup": True, "deliveryEmission": "STANDARD",
            "isHandmade": True, "lowStockThreshold": 2,
        },
        tests=f"""{status(200)}
{JSON_OK}
pm.test("local pickup → ZERO", () => pm.expect(body.deliveryEmission).to.eql("ZERO"));
pm.test("delivery-only edit stays live", () => pm.expect(body.status).to.eql("APPROVED"));
pm.test("localPickup stored", () => pm.expect(body.localPickup).to.be.true);"""),

    req("Catalog: zero-emission only (PLAN 3.5)", "GET", f"{PRODUCTS}/api/products?deliveryEmission=ZERO",
        tests=f"""{status(200)}
const list = pm.response.json();
pm.test("every result is ZERO", () => list.forEach(p => pm.expect(p.deliveryEmission).to.eql("ZERO")));
pm.test("contains the pickup product", () => pm.expect(list.map(p => p.id)).to.include(pm.collectionVariables.get("productId")));"""),
    req("Catalog: eco-friendly includes zero-emission", "GET", f"{PRODUCTS}/api/products?deliveryEmission=LOW",
        tests=f"""{status(200)}
const list = pm.response.json();
pm.test("ZERO or LOW only", () => list.forEach(p => pm.expect(p.deliveryEmission).to.be.oneOf(["ZERO", "LOW"])));
pm.test("contains the pickup product", () => pm.expect(list.map(p => p.id)).to.include(pm.collectionVariables.get("productId")));"""),
    req("Catalog: local pickup filter", "GET", f"{PRODUCTS}/api/products?localPickup=true",
        tests=f"""{status(200)}
const list = pm.response.json();
pm.test("every result offers pickup", () => list.forEach(p => pm.expect(p.localPickup).to.be.true));
pm.test("contains the pickup product", () => pm.expect(list.map(p => p.id)).to.include(pm.collectionVariables.get("productId")));"""),
    req("Catalog: unknown emission level → 400", "GET", f"{PRODUCTS}/api/products?deliveryEmission=NEGATIVE",
        tests=status(400)),
    req("Seller low-stock list", "GET", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}/low-stock", token="sellerToken",
        tests=f"""{status(200)}
pm.test("alert type", () => pm.expect(pm.response.json().alertType).to.eql("LOW_STOCK"));"""),
    req("Buyer cannot open seller inventory → 403", "GET", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}", token="buyerToken",
        tests=status(403)),
    req("Seller inventory without token → 401", "GET", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}",
        tests=NO_TOKEN_REJECTED),
    req("Buyer cannot restock seller's product → 403 (PLAN 1.4)", "POST", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}/product/{{{{productId}}}}/restock", token="buyerToken",
        body={"quantity": 1000}, tests=status(403)),
    req("Old public reduce-stock is closed → 401 (PLAN 1.3)", "POST", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}/product/{{{{productId}}}}/reduce-stock",
        body={"quantity": 10}, tests=status(401)),
    req("Products has no stock API for other services any more (PLAN 4.2)", "POST", f"{PRODUCTS}/internal/products/seller/{{{{sellerId}}}}/product/{{{{productId}}}}/reduce-stock",
        body={"quantity": 10}, tests=status(401)),
    req("Inventory stock API with user JWT → 403 (PLAN 1.3 / 4.2)", "POST", f"{INVENTORY}/internal/inventory/stock/{{{{productId}}}}/reserve", token="sellerToken",
        body={"quantity": 10}, tests=f"""{status(403)}
{expect_stock(10)}"""),
    req("Buyer cannot create categories → 403", "POST", f"{PRODUCTS}/api/categories", token="buyerToken",
        body={"name": "Spam", "level": 0}, tests=status(403)),
    req("Category without a name → 400", "POST", f"{PRODUCTS}/api/categories", token="adminToken",
        body={"slug": "no-name"}, tests=status(400)),
    req("Category under an unknown parent → 400", "POST", f"{PRODUCTS}/api/categories", token="adminToken",
        body={"name": "Orphan", "parentId": "000000000000000000000000"}, tests=status(400)),
])

# --------------------------------------------------------------------------- Inventory

inventory = folder("Inventory", "Inventory microservice: seller-owned views; sync/stock only via /internal with the service key.", [
    req("Seller reads own inventory (PLAN 2.1)", "GET", f"{INVENTORY}/api/inventory/seller/{{{{sellerId}}}}", token="sellerToken",
        tests=f"""{status(200)}
pm.test("has items and counters", () => pm.expect(pm.response.json()).to.include.keys("items", "totalItems"));"""),
    req("Buyer cannot read seller inventory → 403 (PLAN 1.4)", "GET", f"{INVENTORY}/api/inventory/seller/{{{{sellerId}}}}", token="buyerToken",
        tests=status(403)),
    req("Old public sync endpoint is closed → 401 (PLAN 1.3)", "PUT", f"{INVENTORY}/api/inventory/seller/{{{{sellerId}}}}/product/{{{{productId}}}}",
        body={"stockQuantity": 999}, tests=status(401)),
    req("Inventory stock API without key → 401 (PLAN 1.3 / 4.2)", "POST", f"{INVENTORY}/internal/inventory/stock/{{{{productId}}}}/reserve",
        body={"quantity": 1}, tests=status(401)),
    req("Undoing a reservation without the service key → 401 (PLAN 8.4)", "POST", f"{INVENTORY}/internal/inventory/stock/{{{{productId}}}}/undo",
        body={"sellerId": "{{sellerId}}", "operationId": "postman"}, tests=status(401)),
    req("Undoing a reservation as its seller → 403 (PLAN 8.4)", "POST", f"{INVENTORY}/internal/inventory/stock/{{{{productId}}}}/undo", token="sellerToken",
        body={"sellerId": "{{sellerId}}", "operationId": "postman"}, tests=f"""{status(403)}
{expect_stock(10)}"""),
    req("Inventory without token → 401", "GET", f"{INVENTORY}/api/inventory/seller/{{{{sellerId}}}}",
        tests=NO_TOKEN_REJECTED),
    req("Inventory dashboard without token → 401", "GET", f"{INVENTORY}/api/inventory/seller/{{{{sellerId}}}}/dashboard",
        tests=NO_TOKEN_REJECTED),
    req("Inventory low-stock alerts use each item's threshold", "GET", f"{INVENTORY}/api/inventory/seller/{{{{sellerId}}}}/low-stock", token="sellerToken",
        tests=f"""{status(200)}
{JSON_OK}
pm.test("alert type", () => pm.expect(body.alertType).to.eql("LOW_STOCK"));
pm.test("every item is at or below its own threshold", () => body.items.forEach(i => pm.expect(i.stockQuantity).to.be.at.most(i.lowStockThreshold)));"""),
    req("Inventory dashboard", "GET", f"{INVENTORY}/api/inventory/seller/{{{{sellerId}}}}/dashboard", token="sellerToken",
        tests=f"""{status(200)}
pm.test("has summary keys", () => pm.expect(pm.response.json()).to.include.keys("totalProducts", "inStock", "lowStock", "outOfStock", "categoryBreakdown", "lowStockPreview"));"""),
    req("Inventory item of unknown product → 404", "GET", f"{INVENTORY}/api/inventory/seller/{{{{sellerId}}}}/product/000000000000000000000000", token="sellerToken",
        tests=f"""{status(404)}
pm.test("error body, no leaked exception", () => pm.expect(pm.response.json()).to.include.keys("status", "message", "path"));"""),
    req("Other seller cannot read the inventory dashboard → 403 (IDOR)", "GET", f"{INVENTORY}/api/inventory/seller/{{{{sellerId}}}}/dashboard", token="buyerToken",
        tests=status(403)),
])


# --------------------------------------------------------------------------- Gateway (PLAN 4.1)

ONE_CORRELATION_ID = """pm.test("exactly one X-Correlation-Id", () => {
  const ids = pm.response.headers.all().filter(h => h.key.toLowerCase() === "x-correlation-id");
  pm.expect(ids).to.have.lengthOf(1);
});"""

gateway = folder("Gateway", "Single entry point (Spring Cloud Gateway): routing, edge JWT check, /internal blocked, "
                 "correlation ids, Redis rate limiting. The browser reaches it through nginx on :4200.", [
    req("Catalog is routed to products", "GET", f"{GATEWAY}/api/products?page=0&size=1",
        tests=f"""{status(200)}
pm.test("array of products", () => pm.expect(pm.response.json()).to.be.an("array"));
pm.test("rate-limit headers present", () => pm.expect(pm.response.headers.has("X-RateLimit-Remaining")).to.be.true);
{ONE_CORRELATION_ID}"""),
    req("Wallet is routed to payments (token passes the edge)", "GET", f"{GATEWAY}/api/wallet", token="buyerToken",
        tests=f"""{status(200)}
pm.test("wallet shape", () => pm.expect(pm.response.json()).to.have.property("balanceCents"));"""),
    req("Inventory is routed to inventory", "GET", f"{GATEWAY}/api/inventory/seller/{{{{sellerId}}}}", token="sellerToken",
        tests=status(200)),
    req("Invalid token stops at the edge → 401", "GET", f"{GATEWAY}/api/wallet", token="garbageToken",
        tests=f"""{status(401)}
pm.test("edge error shape", () => {{
  const b = pm.response.json();
  pm.expect(b.message).to.eql("Invalid or expired token");
  pm.expect(b).to.include.keys("status", "error", "path", "timestamp");
}});"""),
    req("Anonymous call is passed on and refused by the service → 401", "GET", f"{GATEWAY}/api/wallet",
        tests=status(401)),
    req("/internal is not reachable through the gateway → 404", "POST",
        f"{GATEWAY}/internal/products/seller/{{{{sellerId}}}}/product/x/reduce-stock",
        body={"quantity": 1},
        pre="""pm.request.headers.add({ key: "X-Internal-Api-Key", value: "guessed-key" });""",
        tests=status(404)),
    req("Client correlation id is reused and echoed", "GET", f"{GATEWAY}/api/categories",
        pre="""pm.request.headers.add({ key: "X-Correlation-Id", value: "postman-run-0001" });""",
        tests=f"""{status(200)}
pm.test("same id back", () => pm.expect(pm.response.headers.get("X-Correlation-Id")).to.eql("postman-run-0001"));
{ONE_CORRELATION_ID}"""),
    req("Unsafe correlation id is replaced", "GET", f"{GATEWAY}/api/categories",
        pre="""pm.request.headers.add({ key: "X-Correlation-Id", value: "bad id; <script>" });""",
        tests=f"""{status(200)}
pm.test("fresh uuid instead", () => pm.expect(pm.response.headers.get("X-Correlation-Id")).to.match(/^[0-9a-f-]{{36}}$/));"""),
])

# --------------------------------------------------------------------------- Orders – Buyer

def order_body_raw(qty):
    return json.dumps({
        "items": [{"productId": "{{productId}}", "quantity": qty}],
        "shippingAddress": "Str. Testului 1, Sibiu",
        "deliveryOption": "BICYCLE",
    }, indent=2)

TAMPERED_ORDER = json.dumps({
    "buyerId": "{{newUserId}}", "sellerId": "someone", "status": "DELIVERED", "totalAmount": 0.01,
    "items": [{"productId": "{{productId}}", "quantity": 1, "price": 0.01}],
    "deliveryOption": "CARBON_NEUTRAL_COURIER", "deliveryFee": 0,
    "shippingAddress": "Str. Testului 1, Sibiu",
}, indent=2)

ADDRESS = {"label": "QA", "recipientName": "Ana Pop", "street": "Str. Florilor 3", "city": "Sibiu",
           "postalCode": "550000", "country": "Romania", "phone": "+40 712 345 678"}

orders_buyer = folder("Orders – Buyer", "Address book, checkout with real-time stock deduction, cancellation with auto-restock, buyer order history.", [
    req("Wallet needs a token → 401 (PLAN 3.7)", "GET", f"{PAYMENTS}/api/wallet", tests=status(401)),
    req("Invalid top-ups → 400", "POST", f"{PAYMENTS}/api/wallet/top-up", token="buyerToken",
        body={"amount": -5},
        tests=f"""{status(400)}
const bad = [{{ amount: 5000.01 }}, {{ amount: 1.001 }}, {{}}];
bad.forEach(b => pm.sendRequest({{ url: pm.variables.replaceIn("{{{{baseUrlPayments}}}}/api/wallet/top-up"), method: "POST",
  header: {{ "Content-Type": "application/json", Authorization: "Bearer " + pm.collectionVariables.get("buyerToken") }},
  body: {{ mode: "raw", raw: JSON.stringify(b) }} }}, (err, res) => pm.test("rejects " + JSON.stringify(b), () => pm.expect(res.code).to.eql(400))));"""),
    req("Top-up with an idempotency key (PLAN 10.4)", "POST", f"{PAYMENTS}/api/wallet/top-up", token="buyerToken",
        headers={"Idempotency-Key": "{{topUpKey}}"}, body={"amount": 5},
        pre='pm.collectionVariables.set("topUpKey", pm.variables.replaceIn("{{$guid}}"));',
        tests=f"""{status(200)}
pm.test("first answer is not a replay", () => pm.expect(pm.response.headers.has("Idempotency-Replayed")).to.be.false);
pm.collectionVariables.set("keyedBalance", pm.response.json().balanceCents);"""),
    req("Same top-up again → credited once, same answer (PLAN 10.4)", "POST", f"{PAYMENTS}/api/wallet/top-up", token="buyerToken",
        headers={"Idempotency-Key": "{{topUpKey}}"}, body={"amount": 5},
        tests=f"""{status(200)}
pm.test("marked as a replay", () => pm.expect(pm.response.headers.get("Idempotency-Replayed")).to.eql("true"));
pm.test("same balance", () => pm.expect(pm.response.json().balanceCents).to.eql(Number(pm.collectionVariables.get("keyedBalance"))));
pm.sendRequest({{ url: pm.variables.replaceIn("{{{{baseUrlPayments}}}}/api/wallet"), method: "GET",
  header: {{ Authorization: "Bearer " + pm.collectionVariables.get("buyerToken") }} }}, (err, res) =>
  pm.test("wallet credited once", () => pm.expect(res.json().balanceCents).to.eql(Number(pm.collectionVariables.get("keyedBalance")))));"""),
    req("Same key for another amount → 422 (PLAN 10.4)", "POST", f"{PAYMENTS}/api/wallet/top-up", token="buyerToken",
        headers={"Idempotency-Key": "{{topUpKey}}"}, body={"amount": 6},
        tests=f"""{status(422)}
pm.test("explains the key", () => pm.expect(pm.response.json().message).to.match(/already used for a different request/i));"""),
    req("Malformed idempotency key → 400 (PLAN 10.4)", "POST", f"{PAYMENTS}/api/wallet/top-up", token="buyerToken",
        headers={"Idempotency-Key": "short"}, body={"amount": 5},
        tests=f"""{status(400)}
pm.test("names the header", () => pm.expect(pm.response.json().message).to.include("Idempotency-Key"));"""),
    req("Idempotency key without a token → 401 (PLAN 10.4)", "POST", f"{PAYMENTS}/api/wallet/top-up",
        headers={"Idempotency-Key": "{{topUpKey}}"}, body={"amount": 5}, tests=status(401)),
    req("Buyer tops up the demo wallet (amount only, card data ignored)", "POST", f"{PAYMENTS}/api/wallet/top-up", token="buyerToken",
        body={"amount": 1000, "cardNumber": "4111111111111111"},
        tests=f"""{status(200)}
{JSON_OK}
pm.test("balance in cents and RON", () => {{
  pm.expect(body.balanceCents).to.be.a("number").and.at.least(100000);
  pm.expect(body.currency).to.eql("RON");
}});
pm.test("no card data echoed", () => pm.expect(JSON.stringify(body)).to.not.include("4111"));
pm.collectionVariables.set("walletBefore", body.balanceCents);"""),
    req("Address book needs a token → 401", "GET", f"{CORE}/api/user/addresses", tests=status(401)),
    req("Buyer saves a shipping address", "POST", f"{CORE}/api/user/addresses", token="buyerToken",
        body=ADDRESS,
        tests=f"""{status(201)}
{JSON_OK}
pm.test("has an id and the fields", () => {{
  pm.expect(body.id).to.be.a("string").and.not.empty;
  pm.expect(body.city).to.eql("Sibiu");
}});
pm.collectionVariables.set("addressId", body.id);"""),
    req("Invalid address → 400", "POST", f"{CORE}/api/user/addresses", token="buyerToken",
        body={**ADDRESS, "street": "", "phone": "<script>"}, tests=status(400)),
    req("Buyer lists own addresses (exactly one default)", "GET", f"{CORE}/api/user/addresses", token="buyerToken",
        tests=f"""{status(200)}
const list = pm.response.json();
pm.test("contains the new address", () => pm.expect(list.map(a => a.id)).to.include(pm.collectionVariables.get("addressId")));
pm.test("exactly one default", () => pm.expect(list.filter(a => a.default)).to.have.lengthOf(1));"""),
    req("Buyer makes it the default", "POST", f"{CORE}/api/user/addresses/{{{{addressId}}}}/default", token="buyerToken",
        tests=f"""{status(200)}
pm.test("is default", () => pm.expect(pm.response.json().default).to.be.true);"""),
    req("Other user cannot touch the buyer's address → 404", "PUT", f"{CORE}/api/user/addresses/{{{{addressId}}}}", token="newUserToken",
        body=ADDRESS, tests=status(404)),
    req("Checkout with someone else's address → 404, no stock change", "POST", f"{CORE}/api/orders", token="newUserToken",
        body={"deliveryOption": "BICYCLE", "addressId": "{{addressId}}", "items": [{"productId": "{{productId}}", "quantity": 1}]},
        tests=f"""{status(404)}
{expect_stock(10)}"""),
    req("Checkout with an empty wallet → 409, no stock change (PLAN 3.7)", "POST", f"{CORE}/api/orders", token="newUserToken",
        body={"deliveryOption": "BICYCLE", "shippingAddress": "Str. Lipsei 1, Sibiu", "items": [{"productId": "{{productId}}", "quantity": 1}]},
        tests=f"""{status(409)}
pm.test("explains the balance", () => pm.expect(pm.response.json().message).to.match(/insufficient wallet balance/i));
{expect_stock(10)}"""),
    req("Checkout without any address → 400, no stock change", "POST", f"{CORE}/api/orders", token="newUserToken",
        body={"deliveryOption": "BICYCLE", "items": [{"productId": "{{productId}}", "quantity": 1}]},
        tests=f"""{status(400)}
pm.test("asks for an address", () => pm.expect(pm.response.json().message).to.match(/shipping address/i));
{expect_stock(10)}"""),
    req("Create order A (qty 2, saved address) → stock 10→8", "POST", f"{CORE}/api/orders", token="buyerToken",
        headers={"Idempotency-Key": "{{checkoutKey}}"},
        pre='pm.collectionVariables.set("checkoutKey", pm.variables.replaceIn("{{$guid}}"));',
        body={"deliveryOption": "BICYCLE", "addressId": "{{addressId}}", "items": [{"productId": "{{productId}}", "quantity": 2}]},
        tests=f"""{status(201)}
{JSON_OK}
pm.test("ships to the formatted address-book entry", () =>
  pm.expect(body.shippingAddress).to.eql("Ana Pop, Str. Florilor 3, 550000 Sibiu, Romania, tel. +40 712 345 678"));
pm.sendRequest({{ url: pm.variables.replaceIn("{{{{baseUrlPayments}}}}/api/wallet"), method: "GET",
  header: {{ Authorization: "Bearer " + pm.collectionVariables.get("buyerToken") }} }}, (err, res) => {{
  pm.test("wallet debited by exactly the order total in cents (PLAN 3.7, 7.5)", () =>
    pm.expect(res.json().balanceCents).to.eql(Number(pm.collectionVariables.get("walletBefore")) - body.totalCents));
}});
pm.test("totals are exact cents: items + delivery (PLAN 7.5)", () => {{
  const items = body.items.reduce((sum, i) => sum + i.priceCents * i.quantity, 0);
  pm.expect(body.totalCents).to.eql(items + body.deliveryFeeCents);
  pm.expect(Math.round(body.totalAmount * 100)).to.eql(body.totalCents);
  body.items.forEach(i => pm.expect(Math.round(i.price * 100)).to.eql(i.priceCents));
}});
pm.test("order is PENDING with an order number", () => {{
  pm.expect(body.status).to.eql("PENDING");
  pm.expect(body.orderNumber).to.match(/^ORD-/);
}});
pm.test("belongs to buyer and seller", () => {{
  pm.expect(body.buyerId).to.eql(pm.collectionVariables.get("buyerId"));
  pm.expect(body.sellerId).to.eql(pm.collectionVariables.get("sellerId"));
}});
pm.collectionVariables.set("orderAId", body.id);
{expect_stock(8)}"""),
    req("Checkout sent twice → the same order, stock still 8 (PLAN 10.4)", "POST", f"{CORE}/api/orders", token="buyerToken",
        headers={"Idempotency-Key": "{{checkoutKey}}"},
        body={"deliveryOption": "BICYCLE", "addressId": "{{addressId}}", "items": [{"productId": "{{productId}}", "quantity": 2}]},
        tests=f"""{status(201)}
pm.test("marked as a replay", () => pm.expect(pm.response.headers.get("Idempotency-Replayed")).to.eql("true"));
pm.test("same order", () => pm.expect(pm.response.json().id).to.eql(pm.collectionVariables.get("orderAId")));
{expect_stock(8)}"""),
    req("Buyer deletes the address (keeps the book small across runs)", "DELETE", f"{CORE}/api/user/addresses/{{{{addressId}}}}", token="buyerToken",
        tests=f"""{status(204)}
pm.sendRequest({{ url: pm.variables.replaceIn("{{{{baseUrlCore}}}}/api/user/addresses"), method: "GET",
  header: {{ Authorization: "Bearer " + pm.collectionVariables.get("buyerToken") }} }}, (err, res) => {{
  pm.test("address gone", () => pm.expect(res.json().map(a => a.id)).to.not.include(pm.collectionVariables.get("addressId")));
}});"""),
    req("Cancel order A → CANCELLED, stock 8→10", "POST", f"{CORE}/api/orders/{{{{orderAId}}}}/cancel", token="buyerToken",
        body={"reason": "Changed my mind"},
        tests=f"""{status(200)}
{JSON_OK}
pm.test("status CANCELLED with reason", () => {{
  pm.expect(body.status).to.eql("CANCELLED");
  pm.expect(body.cancellationReason).to.eql("Changed my mind");
}});
pm.test("timeline: placed, then cancelled by the buyer with the reason (PLAN 7.1)", () => {{
  const t = body.timeline;
  pm.expect(t.map(e => e.status)).to.eql(["PENDING", "CANCELLED"]);
  pm.expect(t[0].from).to.eql(null);
  pm.expect(t[1]).to.include({{ from: "PENDING", actor: "BUYER", reason: "Changed my mind", inferred: false }});
  pm.expect(t[1]).to.not.have.property("actorId");
}});
{expect_stock(10)}"""),
    req("Cancelling refunded the wallet; ledger shows payment + refund (PLAN 3.7)", "GET", f"{PAYMENTS}/api/wallet/transactions?limit=10", token="buyerToken",
        tests=f"""{status(200)}
const orderA = pm.collectionVariables.get("orderAId");
(function poll(left) {{ // the refund travels as a message (PLAN 8.4)
  pm.sendRequest({{ url: pm.variables.replaceIn("{{{{baseUrlPayments}}}}/api/wallet/transactions?limit=10"), method: "GET",
    header: {{ Authorization: "Bearer " + pm.collectionVariables.get("buyerToken") }} }}, (err, res) => {{
    const all = err ? [] : res.json(), tx = all.filter(t => t.orderId === orderA);
    const pay = tx.filter(t => t.type === "PAYMENT"), ref = tx.filter(t => t.type === "REFUND");
    if (!ref.length && left > 0) {{ return setTimeout(() => poll(left - 1), 250); }}
    pm.test("one PAYMENT and one REFUND of the same amount", () => {{
      pm.expect(pay).to.have.lengthOf(1);
      pm.expect(ref).to.have.lengthOf(1);
      pm.expect(ref[0].amountCents).to.eql(-pay[0].amountCents);
    }});
    pm.test("balance back to before the order", () =>
      pm.expect(all[0].balanceAfterCents).to.eql(Number(pm.collectionVariables.get("walletBefore"))));
  }});
}})(20);"""),
    req("Cancel order A again → no double restock", "POST", f"{CORE}/api/orders/{{{{orderAId}}}}/cancel", token="buyerToken",
        body={"reason": "again"},
        tests=f"""{status(200)}
{expect_stock(10)}"""),
    req("Create order B (qty 1) → stock 10→9", "POST", f"{CORE}/api/orders", token="buyerToken",
        body=order_body_raw(1),
        tests=f"""{status(201)}
{JSON_OK}
pm.collectionVariables.set("orderBId", body.id);
pm.collectionVariables.set("orderBNumber", body.orderNumber);
{expect_stock(9)}"""),
    req("Confirm receipt before shipping → 409 (PLAN 2.4)", "POST", f"{CORE}/api/orders/{{{{orderBId}}}}/confirm-receipt", token="buyerToken",
        tests=f"""{status(409)}
pm.test("explains the transition", () => pm.expect(pm.response.json().message).to.match(/PENDING to DELIVERED/));"""),
    req("Order over available stock → 409", "POST", f"{CORE}/api/orders", token="buyerToken",
        body=order_body_raw(9999),
        tests=f"""{status(409)}
pm.test("explains insufficient stock", () => pm.expect(pm.response.json().message).to.match(/insufficient stock/i));
{expect_stock(9)}"""),
    req("Delivery price list is public (PLAN 3.7)", "GET", f"{CORE}/api/public/delivery-options",
        tests=f"""{status(200)}
{JSON_OK}
pm.test("three options with fees in RON and cents", () => {{
  pm.expect(body.map(o => o.id)).to.eql(["BICYCLE", "ELECTRIC_VAN", "CARBON_NEUTRAL_COURIER"]);
  body.forEach(o => pm.expect(Math.round(o.fee * 100)).to.eql(o.feeCents));
}});"""),
    req("Checkout without a delivery option → 400, no stock change (PLAN 3.7)", "POST", f"{CORE}/api/orders", token="buyerToken",
        body={"shippingAddress": "Str. Testului 1, Sibiu", "items": [{"productId": "{{productId}}", "quantity": 1}]},
        tests=status(400)),
    req("Order without token → 401", "POST", f"{CORE}/api/orders",
        body=order_body_raw(1), tests=status(401)),
    req("Tampered price/total/status/buyer are ignored (PLAN 1.5)", "POST", f"{CORE}/api/orders", token="buyerToken",
        body=TAMPERED_ORDER,
        tests=f"""{status(201)}
{JSON_OK}
pm.test("server price and total (items + server delivery fee)", () => {{
  pm.expect(body.items[0].price).to.eql(Number(pm.collectionVariables.get("productPrice")));
  pm.expect(body.deliveryFee).to.eql(25);
  pm.expect(body.totalAmount).to.eql(Number(pm.collectionVariables.get("productPrice")) + 25);
}});
pm.test("buyer from token, PENDING, real seller", () => {{
  pm.expect(body.buyerId).to.eql(pm.collectionVariables.get("buyerId"));
  pm.expect(body.status).to.eql("PENDING");
  pm.expect(body.sellerId).to.eql(pm.collectionVariables.get("sellerId"));
}});
pm.collectionVariables.set("orderTamperedId", body.id);
{expect_stock(8)}"""),
    req("Cancel tampered order → stock back to 9", "POST", f"{CORE}/api/orders/{{{{orderTamperedId}}}}/cancel", token="buyerToken",
        body={"reason": "test cleanup"},
        tests=f"""{status(200)}
{expect_stock(9)}"""),
    req("Other user cannot read order B → 403 (PLAN 1.4)", "GET", f"{CORE}/api/orders/{{{{orderBId}}}}", token="newUserToken",
        tests=status(403)),
    req("Other user cannot cancel order B → 403 (PLAN 1.4)", "POST", f"{CORE}/api/orders/{{{{orderBId}}}}/cancel", token="newUserToken",
        body={"reason": "griefing"}, tests=f"""{status(403)}
{expect_stock(9)}"""),
    req("Other user cannot list buyer's orders → 403 (PLAN 1.4)", "GET", f"{CORE}/api/orders/buyer/{{{{buyerId}}}}", token="newUserToken",
        tests=status(403)),
    req("Buyer order history", "GET", f"{CORE}/api/orders/buyer/{{{{buyerId}}}}", token="buyerToken",
        tests=f"""{status(200)}
const ids = pm.response.json().map(o => o.id);
pm.test("contains orders A and B", () => {{
  pm.expect(ids).to.include(pm.collectionVariables.get("orderAId"));
  pm.expect(ids).to.include(pm.collectionVariables.get("orderBId"));
}});"""),
    req("Get order B", "GET", f"{CORE}/api/orders/{{{{orderBId}}}}", token="buyerToken",
        tests=f"""{status(200)}
{JSON_OK}
pm.test("one item, qty 1", () => {{
  pm.expect(body.items).to.have.lengthOf(1);
  pm.expect(body.items[0].quantity).to.eql(1);
}});"""),
    req("Get unknown order → 404", "GET", f"{CORE}/api/orders/000000000000000000000000", token="buyerToken",
        tests=status(404)),
])

# --------------------------------------------------------------------------- Orders – Seller

BOOKS_BALANCE = f"""{status(200)}
{JSON_OK}
pm.test("all accounts add up to zero", () => pm.expect(body.sumCents).to.eql(0));
pm.test("no account or order disagrees with its entries", () => {{
  pm.expect(body.mismatchedAccounts).to.be.empty;
  pm.expect(body.mismatchedOrders).to.be.empty;
  pm.expect(body.balanced).to.be.true;
}});"""

payments = folder("Payments", "PLAN.md 8.4 — the PostgreSQL double-entry ledger: access rules and the trial balance. "
                  "Wallet, checkout and refund requests are in the order folders.", [
    req("Core has no wallet any more → 404", "GET", f"{CORE}/api/wallet", token="buyerToken", tests=status(404)),
    req("Buyer reads the own transactions", "GET", f"{PAYMENTS}/api/wallet/transactions?limit=5", token="buyerToken",
        tests=f"""{status(200)}
pm.test("a list of at most 5", () => pm.expect(pm.response.json()).to.be.an("array").with.lengthOf.at.most(5));"""),
    req("The old wallets can't be imported by an admin → 403", "POST", f"{PAYMENTS}/internal/payments/import/start", token="adminToken",
        tests=status(403)),
    req("Holding order money without the service key → 401", "PUT", f"{PAYMENTS}/internal/payments/orders/x/hold",
        body={"orderNumber": "x", "buyerId": "x", "sellerId": "x", "amountCents": 1}, tests=status(401)),
    req("Holding order money as an admin → 403", "PUT", f"{PAYMENTS}/internal/payments/orders/x/hold", token="adminToken",
        body={"orderNumber": "x", "buyerId": "x", "sellerId": "x", "amountCents": 1}, tests=status(403)),
    req("Trial balance without a token → 401", "GET", f"{PAYMENTS}/api/admin/payments/trial-balance", tests=status(401)),
    req("Trial balance as a buyer → 403", "GET", f"{PAYMENTS}/api/admin/payments/trial-balance", token="buyerToken",
        tests=status(403)),
    req("The books balance", "GET", f"{GATEWAY}/api/admin/payments/trial-balance", token="adminToken", tests=BOOKS_BALANCE),
])

orders_seller = folder("Orders – Seller", "Seller order lifecycle, edit lock, eco label and manual (off-platform) orders.", [
    req("Seller lists own orders", "GET", f"{CORE}/api/seller/orders/seller/{{{{sellerId}}}}", token="sellerToken",
        tests=f"""{status(200)}
{JSON_OK}
pm.test("has orders and count", () => {{
  pm.expect(body.orders).to.be.an("array");
  pm.expect(body.totalOrders).to.eql(body.orders.length);
}});
pm.test("contains order B", () => pm.expect(body.orders.map(o => o.id)).to.include(pm.collectionVariables.get("orderBId")));"""),
    req("Seller edits address while PENDING", "PUT", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/edit", token="sellerToken",
        body={"shippingAddress": "Str. Nouă 2, Sibiu"},
        tests=f"""{status(200)}
pm.test("address updated", () => pm.expect(pm.response.json().order.shippingAddress).to.eql("Str. Nouă 2, Sibiu"));"""),
    req("Seller edits items: qty 1→2 → stock 9→8 (PLAN 2.5)", "PUT", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/edit", token="sellerToken",
        body={"items": [{"productId": "{{productId}}", "quantity": 2}]},
        tests=f"""{status(200)}
pm.test("total recomputed from server price, delivery kept", () => {{
  const order = pm.response.json().order;
  pm.expect(order.totalAmount).to.eql(2 * Number(pm.collectionVariables.get("productPrice")) + order.deliveryFee);
}});
{expect_stock(8)}"""),
    req("Seller edits items: qty 2→1 → stock 8→9", "PUT", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/edit", token="sellerToken",
        body={"items": [{"productId": "{{productId}}", "quantity": 1}]},
        tests=f"""{status(200)}
{expect_stock(9)}"""),
    req("Edit to more than stock → 409, nothing changes", "PUT", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/edit", token="sellerToken",
        body={"items": [{"productId": "{{productId}}", "quantity": 999}]},
        tests=f"""{status(409)}
{expect_stock(9)}"""),
    req("Seller moves order B to PROCESSING", "PATCH", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/status", token="sellerToken",
        body={"status": "PROCESSING", "estimatedDeliveryDays": "3"},
        tests=f"""{status(200)}
{JSON_OK}
pm.test("status PROCESSING, ETA 3 days", () => {{
  pm.expect(body.order.status).to.eql("PROCESSING");
  pm.expect(body.order.estimatedDeliveryDays).to.eql(3);
}});"""),
    req("Still editable while PROCESSING (README: locks beyond Processing)", "PUT", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/edit", token="sellerToken",
        body={"shippingAddress": "Str. Nouă 2, Sibiu"},
        tests=f"""{status(200)}
pm.test("still editable", () => pm.expect(pm.response.json().order.editable).to.be.true);"""),
    req("Invalid status value → 400", "PATCH", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/status", token="sellerToken",
        body={"status": "TELEPORTED"}, tests=status(400)),
    req("Cannot ship without a label/tracking → 409 (PLAN 3.6)", "PATCH", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/status", token="sellerToken",
        body={"status": "SHIPPED"},
        tests=f"""{status(409)}
pm.test("asks for a label", () => pm.expect(pm.response.json().message).to.match(/shipping label/i));"""),
    req("Ship with Wovely: generate eco shipping label (PLAN 3.6)", "POST", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/eco-label", token="sellerToken",
        tests=f"""{status(200)}
{JSON_OK}
pm.test("label returned", () => pm.expect(body.label).to.be.a("string").and.not.empty);
pm.test("tracking number issued by the carrier", () => {{
  pm.expect(body.order.trackingNumber).to.match(/^WVL-(GRL|ECP|BIO|EFD)-[A-Z2-9]{{10}}$/);
  pm.expect(body.label).to.include(body.order.trackingNumber);
}});
pm.test("carrier and CO2 estimate stored", () => {{
  pm.expect(body.order.carrierName).to.be.oneOf(["GreenLogistics", "EcoParcel", "BioShip", "EarthFriendly Delivery"]);
  pm.expect(body.order.estimatedCo2Kg).to.be.a("number").and.at.least(0);
  pm.expect(body.order.shippingDistanceKm).to.be.within(5, 1200);
}});
pm.collectionVariables.set("orderBTracking", body.order.trackingNumber);"""),
    req("Edit locked once a shipping label exists → 409", "PUT", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/edit", token="sellerToken",
        body={"shippingAddress": "Too late"},
        tests=f"""{status(409)}
pm.test("explains the lock", () => pm.expect(pm.response.json().message).to.match(/shipping label/i));"""),
    req("Second label for the same order → 409", "POST", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/eco-label", token="sellerToken",
        tests=status(409)),
    req("Label for a cancelled order → 409", "POST", f"{CORE}/api/seller/orders/{{{{orderAId}}}}/eco-label", token="sellerToken",
        tests=status(409)),
    req("Seller moves order B to SHIPPED", "PATCH", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/status", token="sellerToken",
        body={"status": "SHIPPED"},
        tests=f"""{status(200)}
pm.test("status SHIPPED", () => pm.expect(pm.response.json().order.status).to.eql("SHIPPED"));"""),
    req("Seller cannot move SHIPPED back to PENDING → 409 (PLAN 2.4)", "PATCH", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/status", token="sellerToken",
        body={"status": "PENDING"}, tests=status(409)),
    req("Seller cannot refund → 409 (admin only)", "PATCH", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/status", token="sellerToken",
        body={"status": "REFUNDED"}, tests=status(409)),
    req("Buyer cannot cancel a shipped order → 409", "POST", f"{CORE}/api/orders/{{{{orderBId}}}}/cancel", token="buyerToken",
        body={"reason": "too late"}, tests=f"""{status(409)}
{expect_stock(9)}"""),
    req("Buyer cannot use seller order endpoints → 403", "PATCH", f"{CORE}/api/seller/orders/{{{{orderBId}}}}/status", token="buyerToken",
        body={"status": "DELIVERED"}, tests=status(403)),
    req("Seller creates manual order (qty 1) → stock 9→8", "POST", f"{CORE}/api/seller/orders/manual", token="sellerToken",
        body=json.dumps({
            "sellerId": "{{sellerId}}", "sellerName": "seller", "buyerName": "Craft fair visitor",
            "shippingAddress": "Picked up at stand", "paymentMethod": "CASH", "source": "CRAFT_FAIR",
            "items": [{"productId": "{{productId}}", "productName": "QA Woven Basket", "quantity": 1, "price": "{{productPrice}}"}],
        }, indent=2).replace('"{{productPrice}}"', "{{productPrice}}"),
        tests=f"""{status(201)}
{JSON_OK}
pm.test("manual order is COMPLETED with MAN- number", () => {{
  pm.expect(body.order.status).to.eql("COMPLETED");
  pm.expect(body.orderNumber).to.match(/^MAN-/);
}});
{expect_stock(8)}"""),
    req("Seller cannot create manual order for another seller → 403 (PLAN 1.4)", "POST", f"{CORE}/api/seller/orders/manual", token="sellerToken",
        body={"sellerId": "{{buyerId}}", "sellerName": "x", "buyerName": "y", "shippingAddress": "z",
              "items": [{"productId": "{{productId}}", "productName": "QA Woven Basket", "quantity": 1, "price": 1}]},
        tests=status(403)),
    req("Manual order missing fields → 400", "POST", f"{CORE}/api/seller/orders/manual", token="sellerToken",
        body={"sellerId": "{{sellerId}}"}, tests=status(400)),
])

# --------------------------------------------------------------------------- Admin

admin = folder("Admin", "User governance, order intervention and audit trail.", [
    req("List users", "GET", f"{CORE}/api/admin/users", token="adminToken",
        tests=f"""{status(200)}
const users = pm.response.json();
pm.test("contains seeded users", () => pm.expect(users.map(u => u.username)).to.include.members(["admin", "seller", "testuser"]));
pm.test("CRM shape", () => pm.expect(users[0]).to.include.keys("id", "username", "email", "roles", "strikes", "accountStatus"));"""),
    req("Buyer cannot list users → 403", "GET", f"{CORE}/api/admin/users", token="buyerToken",
        tests=status(403)),
    req("Search users by email (case-insensitive, PLAN 3.1)", "GET",
        f"{CORE}/api/admin/users?query={{{{upperEmail}}}}", token="adminToken",
        pre="""pm.variables.set("upperEmail", encodeURIComponent(pm.collectionVariables.get("newEmail").toUpperCase()));""",
        tests=f"""{status(200)}
const users = pm.response.json();
pm.test("exactly the new user", () => {{
  pm.expect(users).to.have.lengthOf(1);
  pm.expect(users[0].username).to.eql(pm.collectionVariables.get("newUsername"));
}});
pm.test("no password in CRM view", () => pm.expect(users[0]).to.not.have.property("password"));"""),
    req("Search users by username + status filter", "GET",
        f"{CORE}/api/admin/users?query=seller&status=ACTIVE", token="adminToken",
        tests=f"""{status(200)}
const users = pm.response.json();
pm.test("every hit matches the query and status", () => users.forEach(u => {{
  pm.expect((u.username + " " + u.email + " " + (u.fullName || "")).toLowerCase()).to.include("seller");
  pm.expect(u.accountStatus).to.eql("ACTIVE");
}}));
pm.test("seeded seller found", () => pm.expect(users.map(u => u.username)).to.include("seller"));"""),
    req("Search treats regex metacharacters literally", "GET", f"{CORE}/api/admin/users?query=.*", token="adminToken",
        tests=f"""{status(200)}
pm.test("no regex injection", () => pm.expect(pm.response.json()).to.have.lengthOf(0));"""),
    req("Search with unknown status → 400", "GET", f"{CORE}/api/admin/users?status=EXILED", token="adminToken",
        tests=status(400)),
    req("Seller cannot search users → 403", "GET", f"{CORE}/api/admin/users?query=a", token="sellerToken",
        tests=status(403)),
    req("Get user by id", "GET", f"{CORE}/api/admin/users/{{{{newUserId}}}}", token="adminToken",
        tests=f"""{status(200)}
pm.test("is the new user", () => pm.expect(pm.response.json().username).to.eql(pm.collectionVariables.get("newUsername")));"""),
    req("Get unknown user → 404", "GET", f"{CORE}/api/admin/users/000000000000000000000000", token="adminToken",
        tests=status(404)),
    req("Give new user a strike", "POST", f"{CORE}/api/admin/users/{{{{newUserId}}}}/penalty", token="adminToken",
        body={"action": "STRIKE"},
        tests=f"""{status(200)}
pm.test("strikes = 1", () => pm.expect(pm.response.json().strikes).to.eql(1));"""),
    req("New user signs in again (refresh token for the ban test)", "POST", f"{CORE}/api/auth/signin",
        body={"username": "{{newUsername}}", "password": "secret123"},
        tests=f"""{status(200)}
{keep_session("refreshC", "csrfC")}"""),
    req("Suspend new user for 7 days", "POST", f"{CORE}/api/admin/users/{{{{newUserId}}}}/penalty", token="adminToken",
        body={"action": "STATUS", "newStatus": "SUSPENDED", "suspendDays": 7},
        tests=f"""{status(200)}
{JSON_OK}
pm.test("SUSPENDED with an end date", () => {{
  pm.expect(body.accountStatus).to.eql("SUSPENDED");
  pm.expect(body.suspendedUntil).to.not.be.null;
}});"""),
    req("Suspended user cannot sign in → 401", "POST", f"{CORE}/api/auth/signin",
        body={"username": "{{newUsername}}", "password": "secret123"}, tests=status(401)),
    req("Suspension revoked the refresh token → 401 (PLAN 2.9)", "POST", f"{CORE}/api/auth/refresh",
        headers=session_headers("refreshC", "csrfC"), tests=status(401)),
    req("Reactivate new user", "POST", f"{CORE}/api/admin/users/{{{{newUserId}}}}/penalty", token="adminToken",
        body={"action": "STATUS", "newStatus": "ACTIVE"},
        tests=f"""{status(200)}
pm.test("ACTIVE again", () => pm.expect(pm.response.json().accountStatus).to.eql("ACTIVE"));"""),
    req("Invalid penalty action → 400", "POST", f"{CORE}/api/admin/users/{{{{newUserId}}}}/penalty", token="adminToken",
        body={"action": "EXILE"}, tests=status(400)),
    req("Suspension without a length → 400 (it would never end)", "POST", f"{CORE}/api/admin/users/{{{{newUserId}}}}/penalty", token="adminToken",
        body={"action": "STATUS", "newStatus": "SUSPENDED"}, tests=status(400)),
    req("Suspension longer than 365 days → 400", "POST", f"{CORE}/api/admin/users/{{{{newUserId}}}}/penalty", token="adminToken",
        body={"action": "STATUS", "newStatus": "SUSPENDED", "suspendDays": 400}, tests=status(400)),
    req("Seller cannot penalise users → 403", "POST", f"{CORE}/api/admin/users/{{{{newUserId}}}}/penalty", token="sellerToken",
        body={"action": "STRIKE"}, tests=status(403)),
    req("Penalty for unknown user → 404", "POST", f"{CORE}/api/admin/users/000000000000000000000000/penalty", token="adminToken",
        body={"action": "STRIKE"}, tests=status(404)),
    req("List all orders", "GET", f"{CORE}/api/admin/orders", token="adminToken",
        tests=f"""{status(200)}
pm.test("contains order B", () => pm.expect(pm.response.json().map(o => o.id)).to.include(pm.collectionVariables.get("orderBId")));"""),
    req("Get order by number", "GET", f"{CORE}/api/admin/orders/number/{{{{orderBNumber}}}}", token="adminToken",
        tests=f"""{status(200)}
pm.test("is order B", () => pm.expect(pm.response.json().id).to.eql(pm.collectionVariables.get("orderBId")));"""),
    req("Search orders by buyer name", "GET", f"{CORE}/api/admin/orders/search?query=testuser", token="adminToken",
        tests=f"""{status(200)}
pm.test("all results match", () => pm.response.json().forEach(o =>
  pm.expect((o.buyerName + o.sellerName + o.orderNumber).toLowerCase()).to.include("testuser")));"""),
    req("Orders by status SHIPPED", "GET", f"{CORE}/api/admin/orders/status/SHIPPED", token="adminToken",
        tests=f"""{status(200)}
pm.test("all SHIPPED", () => pm.response.json().forEach(o => pm.expect(o.status).to.eql("SHIPPED")));"""),
    req("Intervention: update tracking number", "POST", f"{CORE}/api/admin/orders/{{{{orderBId}}}}/intervene", token="adminToken",
        body={"action": "UPDATE_TRACKING", "trackingNumber": "TRK-QA-001", "adminNotes": "Carrier mix-up fixed"},
        tests=f"""{status(200)}
pm.test("tracking updated", () => pm.expect(pm.response.json().trackingNumber).to.eql("TRK-QA-001"));"""),
    req("Mark order B disputed (PLAN 2.3)", "POST", f"{CORE}/api/admin/orders/{{{{orderBId}}}}/intervene", token="adminToken",
        body={"action": "MARK_DISPUTED", "reason": "Buyer says parcel is damaged"},
        tests=f"""{status(200)}
pm.test("DISPUTED", () => pm.expect(pm.response.json().status).to.eql("DISPUTED"));"""),
    req("Dispute flag is persisted", "GET", f"{CORE}/api/admin/orders/{{{{orderBId}}}}", token="adminToken",
        tests=f"""{status(200)}
{JSON_OK}
pm.test("isDisputed + reason survived the save", () => {{
  pm.expect(body.isDisputed).to.eql(true);
  pm.expect(body.disputeReason).to.eql("Buyer says parcel is damaged");
}});"""),
    req("Disputed orders list contains order B", "GET", f"{CORE}/api/admin/orders/disputed", token="adminToken",
        tests=f"""{status(200)}
pm.test("listed", () => pm.expect(pm.response.json().map(o => o.id)).to.include(pm.collectionVariables.get("orderBId")));"""),
    req("No other intervention while it is disputed → 409 (PLAN 9.2)", "POST", f"{CORE}/api/admin/orders/{{{{orderBId}}}}/intervene", token="adminToken",
        body={"action": "FORCE_REFUND", "reason": "shortcut"}, tests=status(409)),
    req("Resolve dispute → back to SHIPPED", "POST", f"{CORE}/api/admin/orders/{{{{orderBId}}}}/intervene", token="adminToken",
        body={"action": "RESOLVE_DISPUTE", "newStatus": "SHIPPED", "reason": "Photos show intact parcel"},
        tests=f"""{status(200)}
{JSON_OK}
pm.test("flag cleared, SHIPPED", () => {{
  pm.expect(body.status).to.eql("SHIPPED");
  pm.expect(body.isDisputed).to.eql(false);
}});"""),
    req("Unknown intervention → 400", "POST", f"{CORE}/api/admin/orders/{{{{orderBId}}}}/intervene", token="adminToken",
        body={"action": "TELEPORT"}, tests=status(400)),
    req("Audit trail records the intervention", "GET", f"{CORE}/api/admin/orders/audit", token="adminToken",
        tests=f"""{status(200)}
const logs = pm.response.json();
pm.test("has an ORDER_INTERVENTION entry for order B", () => pm.expect(
  logs.some(l => l.targetId === pm.collectionVariables.get("orderBId") && l.actionType === "ORDER_INTERVENTION")).to.be.true);
pm.test("records the admin as actor (PLAN 2.7)", () => pm.expect(
  logs.find(l => l.actionType === "ORDER_INTERVENTION").adminId).to.eql(pm.collectionVariables.get("adminId")));
pm.test("user penalties are audited (PLAN 2.7)", () => pm.expect(
  logs.some(l => l.actionType === "USER_PENALTY" && l.targetId === pm.collectionVariables.get("newUserId"))).to.be.true);
pm.test("product moderation is audited (PLAN 2.7)", () => pm.expect(
  logs.some(l => l.actionType === "PRODUCT_STATUS" && l.targetId === pm.collectionVariables.get("productId"))).to.be.true);"""),
    req("Seller cannot intervene → 403", "POST", f"{CORE}/api/admin/orders/{{{{orderBId}}}}/intervene", token="sellerToken",
        body={"action": "FORCE_REFUND"}, tests=status(403)),
])

# --------------------------------------------------------------------------- Chat

chat = folder("Chat", "Pre-purchase messaging between buyer and seller.", [
    req("Buyer messages seller about product", "POST", f"{CORE}/api/chat/send", token="buyerToken",
        body={"senderId": "{{sellerId}}", "receiverId": "{{sellerId}}", "productId": "{{productId}}",
              "content": "Hi! Could you make this basket in blue?"},
        tests=f"""{status(201)}
{JSON_OK}
pm.test("sender comes from the token, not the body (PLAN 1.6)", () => pm.expect(body.senderId).to.eql(pm.collectionVariables.get("buyerId")));
pm.test("stored unread with timestamp", () => {{
  pm.expect(body.id).to.be.a("string");
  pm.expect(body.read).to.eql(false);
  pm.expect(body.timestamp).to.be.a("string");
}});
pm.collectionVariables.set("chatMessageId", body.id);"""),
    req("Seller sees unread message", "GET", f"{CORE}/api/chat/unread/{{{{sellerId}}}}", token="sellerToken",
        tests=f"""{status(200)}
pm.test("contains the message", () => pm.expect(pm.response.json().map(m => m.id)).to.include(pm.collectionVariables.get("chatMessageId")));"""),
    req("Seller opens conversation (marks read)", "GET", f"{CORE}/api/chat/conversation?user1={{{{sellerId}}}}&user2={{{{buyerId}}}}", token="sellerToken",
        tests=f"""{status(200)}
const msgs = pm.response.json();
pm.test("chronological order", () => {{
  for (let i = 1; i < msgs.length; i++) pm.expect(msgs[i].timestamp >= msgs[i - 1].timestamp).to.be.true;
}});
pm.test("message now read", () => pm.expect(msgs.find(m => m.id === pm.collectionVariables.get("chatMessageId")).read).to.be.true);"""),
    req("Seller replies", "POST", f"{CORE}/api/chat/send", token="sellerToken",
        body={"senderId": "{{sellerId}}", "receiverId": "{{buyerId}}", "productId": "{{productId}}",
              "content": "Sure, blue is possible!"},
        tests=status(201)),
    req("Buyer conversation list", "GET", f"{CORE}/api/chat/conversations/{{{{buyerId}}}}", token="buyerToken",
        tests=f"""{status(200)}
pm.test("one entry per partner incl. seller", () => {{
  const partners = pm.response.json().map(m => m.senderId === pm.collectionVariables.get("buyerId") ? m.receiverId : m.senderId);
  pm.expect(partners).to.include(pm.collectionVariables.get("sellerId"));
  pm.expect(new Set(partners).size).to.eql(partners.length);
}});"""),
    req("Other user cannot read buyer↔seller conversation → 403 (PLAN 1.6)", "GET", f"{CORE}/api/chat/conversation?user1={{{{buyerId}}}}&user2={{{{sellerId}}}}", token="newUserToken",
        tests=status(403)),
    req("Other user cannot read seller's unread list → 403 (PLAN 1.6)", "GET", f"{CORE}/api/chat/unread/{{{{sellerId}}}}", token="newUserToken",
        tests=status(403)),
    req("Chat without token → 401", "GET", f"{CORE}/api/chat/unread/{{{{sellerId}}}}", tests=status(401)),
])

# --------------------------------------------------------------------------- Reviews

reviews = folder("Reviews", "Product reviews (products service) and seller reviews (core). "
                 "\"Verified Purchase\" = the author has a DELIVERED/COMPLETED order with the product / seller (PLAN 3.3).", [
    req("Chat message over 2000 characters → 400", "POST", f"{CORE}/api/chat/send", token="buyerToken",
        body={"receiverId": "{{sellerId}}", "content": "x" * 2001}, tests=status(400)),
    req("Chat message without content → 400", "POST", f"{CORE}/api/chat/send", token="buyerToken",
        body={"receiverId": "{{sellerId}}", "content": "   "}, tests=status(400)),
    req("Anonymous cannot review → 401 (PLAN 1.7)", "POST", f"{PRODUCTS}/api/reviews",
        body={"productId": "{{productId}}", "rating": 1, "comment": "fake"}, tests=status(401)),
    req("Review without a rating → 400", "POST", f"{PRODUCTS}/api/reviews", token="buyerToken",
        body={"productId": "{{productId}}", "comment": "No stars"}, tests=status(400)),
    req("Review with more than 6 photos → 400", "POST", f"{PRODUCTS}/api/reviews", token="buyerToken",
        body={"productId": "{{productId}}", "rating": 4, "photos": [{"mediaId": "m", "alt": "a"}] * 7}, tests=status(400)),
    req("Review with photo URLs → 400 (PLAN 7.2)", "POST", f"{PRODUCTS}/api/reviews", token="buyerToken",
        body={"productId": "{{productId}}", "rating": 4, "photoUrls": ["https://x.test/p.jpg"]}, tests=status(400)),
    *photo_upload("Buyer's review photo", "buyerToken", "REVIEW", "reviewPhoto"),
    req("Buyer confirms receipt of order B (makes the purchase verifiable)", "POST", f"{CORE}/api/orders/{{{{orderBId}}}}/confirm-receipt", token="buyerToken",
        tests=f"""{status(200)}
pm.test("DELIVERED", () => pm.expect(pm.response.json().status).to.eql("DELIVERED"));"""),
    req("Buyer reviews product", "POST", f"{PRODUCTS}/api/reviews", token="buyerToken",
        body={"productId": "{{productId}}", "userId": "{{sellerId}}", "username": "Impostor",
              "rating": 5, "comment": "Beautiful craftsmanship.",
              "photos": [{"mediaId": "{{reviewPhotoId}}", "alt": "The basket in our hallway"}]},
        tests=f"""{status(201)}
pm.test("rating stored", () => pm.expect(pm.response.json().rating).to.eql(5));
pm.test("the photo is attached with its renditions (PLAN 7.2)", () => {{
  const photo = pm.response.json().photos[0];
  pm.expect(photo.mediaId).to.eql(pm.collectionVariables.get("reviewPhotoId"));
  pm.expect(photo.urls.thumb).to.match(/^[/]img[/]/);
}});
pm.test("author comes from the token (PLAN 1.7)", () => {{
  pm.expect(pm.response.json().userId).to.eql(pm.collectionVariables.get("buyerId"));
  pm.expect(pm.response.json().username).to.eql("testuser");
}});
pm.test("Verified Purchase — buyer received order B (PLAN 3.3)", () => pm.expect(pm.response.json().verifiedPurchase).to.be.true);"""),
    req("Second review of same product → 409 (PLAN 1.7)", "POST", f"{PRODUCTS}/api/reviews", token="buyerToken",
        body={"productId": "{{productId}}", "rating": 1, "comment": "again"}, tests=status(409)),
    req("Non-buyer review is not verified, even if the client claims so (PLAN 3.3)", "POST", f"{PRODUCTS}/api/reviews", token="newUserToken",
        body={"productId": "{{productId}}", "rating": 4, "comment": "Saw it at a fair.", "verifiedPurchase": True},
        tests=f"""{status(201)}
pm.test("verifiedPurchase forced to false", () => pm.expect(pm.response.json().verifiedPurchase).to.be.false);"""),
    req("Product reviews with average", "GET", f"{PRODUCTS}/api/reviews/product/{{{{productId}}}}",
        tests=f"""{status(200)}
{JSON_OK}
pm.test("has review and average", () => {{
  pm.expect(body.totalReviews).to.be.at.least(1);
  pm.expect(body.averageRating).to.be.within(1, 5);
}});
pm.test("verified and unverified reviews are distinguishable", () => {{
  const flags = body.reviews.map(r => r.verifiedPurchase);
  pm.expect(flags).to.include(true);
  pm.expect(flags).to.include(false);
}});"""),
    req("Buyer marks order B item reviewed", "POST", f"{CORE}/api/orders/{{{{orderBId}}}}/mark-reviewed", token="buyerToken",
        body='["{{productId}}"]',
        tests=f"""{status(200)}
pm.sendRequest({{ url: pm.variables.replaceIn("{{{{baseUrlCore}}}}/api/orders/{{{{orderBId}}}}"), method: "GET",
  header: {{ Authorization: "Bearer " + pm.collectionVariables.get("buyerToken") }} }}, (err, res) => {{
  pm.test("item flagged reviewed", () => pm.expect(res.json().items[0].reviewed).to.be.true);
}});"""),
    req("Anonymous cannot review seller → 401 (PLAN 1.7)", "POST", f"{CORE}/api/public/users/seller/{{{{sellerId}}}}/reviews",
        body={"overallRating": 1, "communicationRating": 1, "shippingRating": 1, "comment": "fake"}, tests=status(401)),
    req("Seller review missing a rating → 400", "POST", f"{CORE}/api/public/users/seller/{{{{sellerId}}}}/reviews", token="buyerToken",
        body={"overallRating": 5, "communicationRating": 5}, tests=status(400)),
    req("Buyer reviews seller", "POST", f"{CORE}/api/public/users/seller/{{{{sellerId}}}}/reviews", token="buyerToken",
        body={"buyerId": "{{buyerId}}", "buyerName": "testuser", "overallRating": 5,
              "communicationRating": 5, "shippingRating": 4, "comment": "Fast replies."},
        tests=f"""{status(200)}
pm.test("bound to seller", () => pm.expect(pm.response.json().sellerId).to.eql(pm.collectionVariables.get("sellerId")));
pm.test("buyer comes from the token", () => pm.expect(pm.response.json().buyerId).to.eql(pm.collectionVariables.get("buyerId")));
pm.test("Verified Purchase from this seller (PLAN 3.3)", () => pm.expect(pm.response.json().verifiedPurchase).to.be.true);"""),
    req("Non-customer seller review is not verified (PLAN 3.3)", "POST", f"{CORE}/api/public/users/seller/{{{{sellerId}}}}/reviews", token="newUserToken",
        body={"overallRating": 3, "communicationRating": 3, "shippingRating": 3, "comment": "Only chatted.", "verifiedPurchase": True},
        tests=f"""{status(200)}
pm.test("verifiedPurchase forced to false", () => pm.expect(pm.response.json().verifiedPurchase).to.be.false);"""),
    req("Seller reviews list", "GET", f"{CORE}/api/public/users/seller/{{{{sellerId}}}}/reviews",
        tests=f"""{status(200)}
pm.test("at least one review", () => pm.expect(pm.response.json()).to.be.an("array").that.is.not.empty);"""),
])

# --------------------------------------------------------------------------- Returns

returns = folder("Returns", "Return requests on delivered orders.", [
    req("Order B is already DELIVERED (precondition, confirmed in Reviews)", "GET", f"{CORE}/api/orders/{{{{orderBId}}}}", token="buyerToken",
        tests=f"""{status(200)}
pm.test("DELIVERED", () => pm.expect(pm.response.json().status).to.eql("DELIVERED"));
pm.test("return window: 30 days from delivery", () => {{
  const body = pm.response.json();
  pm.expect(body.deliveredAt).to.be.ok;
  const days = (new Date(body.returnDeadline) - new Date(body.deliveredAt)) / 86400000;
  pm.expect(days).to.be.closeTo(30, 0.01);
}});"""),
    req("Other user cannot open a return on order B → 403 (PLAN 1.4)", "POST", f"{CORE}/api/returns", token="newUserToken",
        body={"orderId": "{{orderBId}}", "items": [{"productId": "{{productId}}"}]}, tests=status(403)),
    req("Return on a cancelled order → 409 (PLAN 2.6)", "POST", f"{CORE}/api/returns", token="buyerToken",
        body={"orderId": "{{orderAId}}", "items": [{"productId": "{{productId}}"}]}, tests=status(409)),
    req("Buyer requests return for order B", "POST", f"{CORE}/api/returns", token="buyerToken",
        headers={"Idempotency-Key": "{{returnKey}}"},
        pre='pm.collectionVariables.set("returnKey", pm.variables.replaceIn("{{$guid}}"));',
        body=json.dumps({
            "orderId": "{{orderBId}}", "orderNumber": "{{orderBNumber}}", "buyerId": "{{buyerId}}",
            "sellerId": "{{sellerId}}", "sellerName": "seller", "reason": "Colour differs from photo",
            "status": "PICKED_UP", "totalAmount": "{{productPrice}}",
            "items": [{"productId": "{{productId}}", "productName": "QA Woven Basket", "quantity": 1, "price": "{{productPrice}}"}],
        }, indent=2).replace('"{{productPrice}}"', "{{productPrice}}"),
        tests=f"""{status(200)}
{JSON_OK}
pm.test("return stored for order B", () => pm.expect(body.orderId).to.eql(pm.collectionVariables.get("orderBId")));
pm.test("status and amounts come from the server", () => {{
  pm.expect(body.status).to.eql("PICKED_UP");
  pm.expect(body.buyerId).to.eql(pm.collectionVariables.get("buyerId"));
  pm.expect(body.totalAmount).to.eql(Number(pm.collectionVariables.get("productPrice")));
}});
pm.collectionVariables.set("returnId", body.id);"""),
    req("Return sent twice → the same return (PLAN 10.4)", "POST", f"{CORE}/api/returns", token="buyerToken",
        headers={"Idempotency-Key": "{{returnKey}}"},
        body=json.dumps({
            "orderId": "{{orderBId}}", "orderNumber": "{{orderBNumber}}", "buyerId": "{{buyerId}}",
            "sellerId": "{{sellerId}}", "sellerName": "seller", "reason": "Colour differs from photo",
            "status": "PICKED_UP", "totalAmount": "{{productPrice}}",
            "items": [{"productId": "{{productId}}", "productName": "QA Woven Basket", "quantity": 1, "price": "{{productPrice}}"}],
        }, indent=2).replace('"{{productPrice}}"', "{{productPrice}}"),
        tests=f"""{status(200)}
pm.test("marked as a replay", () => pm.expect(pm.response.headers.get("Idempotency-Replayed")).to.eql("true"));
pm.test("same return", () => pm.expect(pm.response.json().id).to.eql(pm.collectionVariables.get("returnId")));"""),
    req("Duplicate return for same item → 400", "POST", f"{CORE}/api/returns", token="buyerToken",
        body={"orderId": "{{orderBId}}", "buyerId": "{{buyerId}}", "sellerId": "{{sellerId}}",
              "items": [{"productId": "{{productId}}", "quantity": 1}]},
        tests=f"""{status(400)}
pm.test("explains duplicate", () => pm.expect(pm.response.json().message).to.match(/already requested/i));"""),
    req("Return for unknown order → 400", "POST", f"{CORE}/api/returns", token="buyerToken",
        body={"orderId": "000000000000000000000000", "items": []},
        tests=status(400)),
    req("Return without items → 400", "POST", f"{CORE}/api/returns", token="buyerToken",
        body={"orderId": "{{orderBId}}", "items": [], "reason": "Nothing"}, tests=status(400)),
    req("Buyer return list", "GET", f"{CORE}/api/returns/buyer/{{{{buyerId}}}}", token="buyerToken",
        tests=f"""{status(200)}
pm.test("contains the return", () => pm.expect(pm.response.json().map(r => r.id)).to.include(pm.collectionVariables.get("returnId")));"""),
    req("Seller return list", "GET", f"{CORE}/api/returns/seller/{{{{sellerId}}}}", token="sellerToken",
        tests=f"""{status(200)}
pm.test("contains the return", () => pm.expect(pm.response.json().map(r => r.id)).to.include(pm.collectionVariables.get("returnId")));"""),
    req("Seller updates return status", "PATCH", f"{CORE}/api/returns/{{{{returnId}}}}/status", token="sellerToken",
        body={"status": "ARRIVED"},
        tests=f"""{status(200)}
pm.test("status ARRIVED", () => pm.expect(pm.response.json().status).to.eql("ARRIVED"));"""),
    req("Seller refunds the return → stock 8→9, order REFUNDED (PLAN 2.6)", "PATCH", f"{CORE}/api/returns/{{{{returnId}}}}/status", token="sellerToken",
        body={"status": "REFUNDED"},
        tests=f"""{status(200)}
pm.test("REFUNDED", () => pm.expect(pm.response.json().status).to.eql("REFUNDED"));
{expect_stock(9)}
pm.sendRequest({{ url: pm.variables.replaceIn("{{{{baseUrlCore}}}}/api/orders/{{{{orderBId}}}}"), method: "GET",
  header: {{ Authorization: "Bearer " + pm.collectionVariables.get("buyerToken") }} }}, (err, res) => {{
  pm.test("order fully refunded", () => {{
    pm.expect(res.json().refundedAmount).to.eql(Number(pm.collectionVariables.get("productPrice")));
    pm.expect(res.json().status).to.eql("REFUNDED");
  }});
  pm.test("timeline tells the whole story in order (PLAN 7.1)", () => {{
    const t = res.json().timeline;
    pm.expect(t[0]).to.include({{ status: "PENDING", from: null, actor: "BUYER" }});
    t.slice(1).forEach((e, i) => {{
      pm.expect(e.from, "step " + (i + 1) + " starts where the previous ended").to.eql(t[i].status);
      pm.expect(new Date(e.at).getTime()).to.be.at.least(new Date(t[i].at).getTime());
    }});
    pm.expect(t.find(e => e.status === "DISPUTED")).to.include({{ actor: "ADMIN" }});
    pm.expect(t.at(-1)).to.include({{ status: "REFUNDED", actor: "SYSTEM", reason: "All items returned" }});
    t.forEach(e => pm.expect(e).to.not.have.property("actorId"));
  }});
}});"""),
    req("Refunded return cannot move again → 409", "PATCH", f"{CORE}/api/returns/{{{{returnId}}}}/status", token="sellerToken",
        body={"status": "DENIED"}, tests=status(409)),
    req("Invalid return status → 400", "PATCH", f"{CORE}/api/returns/{{{{returnId}}}}/status", token="sellerToken",
        body={"status": "TELEPORTED"}, tests=status(400)),
    req("Buyer cannot update return status → 403", "PATCH", f"{CORE}/api/returns/{{{{returnId}}}}/status", token="buyerToken",
        body={"status": "REFUNDED"}, tests=status(403)),
    req("Admin lists all returns", "GET", f"{CORE}/api/returns/all", token="adminToken",
        tests=f"""{status(200)}
pm.test("is an array", () => pm.expect(pm.response.json()).to.be.an("array").that.is.not.empty);"""),
])

# --------------------------------------------------------------------------- Reports

DISPUTE = f"{CORE}/api/orders/{{{{orderDId}}}}/dispute"
DECISION = f"{CORE}/api/admin/disputes/{{{{orderDId}}}}/decision"

def seller_moves(to):
    return req(f"Seller moves order D to {to}", "PATCH", f"{CORE}/api/seller/orders/{{{{orderDId}}}}/status", token="sellerToken",
               body={"status": to}, tests=status(200))

disputes = folder("Disputes", "PLAN.md 9.2 — a buyer disputes an order with a photo, the seller contests, an admin splits the money.", [
    *photo_upload("Evidence", "buyerToken", "DISPUTE", "evidence"),
    *photo_upload("Seller's photo", "sellerToken", "DISPUTE", "sellerEvidence"),
    *photo_upload("Review photo", "buyerToken", "REVIEW", "notEvidence"),
    req("Evidence is private: the seller can't look it up → 404", "GET", f"{MEDIA}/api/media/{{{{evidenceId}}}}", token="sellerToken", tests=status(404)),
    req("Create order D (qty 1)", "POST", f"{CORE}/api/orders", token="buyerToken", body=order_body_raw(1),
        tests=f"""{status(201)}
{JSON_OK}
pm.collectionVariables.set("orderDId", body.id);
pm.collectionVariables.set("orderDTotal", body.totalCents);"""),
    req("A fresh order can't be disputed → 409", "POST", DISPUTE, token="buyerToken", body={"reason": "NOT_AS_DESCRIBED", "text": "x"}, tests=status(409)),
    seller_moves("CONFIRMED"),
    seller_moves("PROCESSING"),
    req("Seller buys the label of order D", "POST", f"{CORE}/api/seller/orders/{{{{orderDId}}}}/eco-label", token="sellerToken", body={}, tests=status(200)),
    seller_moves("SHIPPED"),
    req("Missing parcel before the promised day → 409 with the date", "POST", DISPUTE, token="buyerToken", body={"reason": "NOT_RECEIVED", "text": "Where is it?"},
        tests=f"""{status(409)}
pm.test("names the day", () => pm.expect(pm.response.json().message).to.match(/from \\d{{4}}-\\d{{2}}-\\d{{2}}/));"""),
    req("Buyer sees from when order D can be disputed", "GET", f"{CORE}/api/orders/{{{{orderDId}}}}", token="buyerToken",
        tests=f"""{status(200)}
{JSON_OK}
pm.test("not yet, but soon", () => {{
  pm.expect(body.dispute.canOpen).to.be.false;
  pm.expect(body.dispute.reasons).to.eql([]);
  pm.expect(new Date(body.dispute.openableFrom)).to.be.above(new Date());
}});"""),
    seller_moves("DELIVERED"),
    req("Seller can't complete the order and pay themselves → 409", "PATCH", f"{CORE}/api/seller/orders/{{{{orderDId}}}}/status", token="sellerToken",
        body={"status": "COMPLETED"}, tests=status(409)),
    req("No dispute yet → 404", "GET", DISPUTE, token="buyerToken", tests=status(404)),
    req("Report without a description → 400", "POST", DISPUTE, token="buyerToken", body={"reason": "NOT_AS_DESCRIBED", "text": " "}, tests=status(400)),
    req("Report without a token → 401", "POST", DISPUTE, body={"reason": "NOT_AS_DESCRIBED", "text": "x"}, tests=status(401)),
    req("Somebody else can't report it → 403", "POST", DISPUTE, token="newUserToken", body={"reason": "NOT_AS_DESCRIBED", "text": "x"}, tests=status(403)),
    req("Somebody else's photo as evidence → 403", "POST", DISPUTE, token="buyerToken",
        body={"reason": "NOT_AS_DESCRIBED", "text": "x", "photos": [{"mediaId": "{{sellerEvidenceId}}", "alt": "x"}]}, tests=status(403)),
    req("A photo uploaded for a review → 400", "POST", DISPUTE, token="buyerToken",
        body={"reason": "NOT_AS_DESCRIBED", "text": "x", "photos": [{"mediaId": "{{notEvidenceId}}", "alt": "x"}]}, tests=status(400)),
    req("A photo without a description → 400", "POST", DISPUTE, token="buyerToken",
        body={"reason": "NOT_AS_DESCRIBED", "text": "x", "photos": [{"mediaId": "{{evidenceId}}"}]}, tests=status(400)),
    req("The refusals changed nothing: no dispute", "GET", DISPUTE, token="buyerToken", tests=status(404)),
    req("Buyer reports a problem with a photo", "POST", DISPUTE, token="buyerToken",
        body={"reason": "NOT_AS_DESCRIBED", "text": "The basket is smaller than described",
              "photos": [{"mediaId": "{{evidenceId}}", "alt": "The basket next to a ruler"}]},
        tests=f"""{status(201)}
{JSON_OK}
pm.test("open, with 72 hours for the seller", () => {{
  pm.expect(body.state).to.eql("OPEN");
  pm.expect((new Date(body.respondBy) - new Date(body.openedAt)) / 3600000).to.be.closeTo(72, 0.1);
  pm.expect(body.actions).to.have.members(["MESSAGE", "WITHDRAW"]);
  pm.expect(body.viewer).to.eql("BUYER");
}});"""),
    req("The buyer can't take the evidence back → 409", "DELETE", f"{MEDIA}/api/media/{{{{evidenceId}}}}", token="buyerToken", tests=status(409)),
    req("The same photo again → 409", "POST", DISPUTE + "/messages", token="buyerToken",
        body={"text": "Again", "photos": [{"mediaId": "{{evidenceId}}", "alt": "x"}]}, tests=status(409)),
    req("The seller sees the photo in the dispute", "GET", DISPUTE, token="sellerToken",
        tests=f"""{status(200)}
{JSON_OK}
const photo = body.messages[0].photos[0];
pm.test("with its description", () => pm.expect(photo.alt).to.eql("The basket next to a ruler"));
pm.sendRequest(pm.variables.replaceIn("{{{{baseUrlWeb}}}}") + photo.urls.thumb, (err, res) => pm.test("and it loads", () => {{
  pm.expect(res.code).to.eql(200);
  pm.expect(res.headers.get("Content-Type")).to.match(/^image\\//);
}}));"""),
    req("Order lists don't contain the evidence", "GET", f"{CORE}/api/orders/buyer/{{{{buyerId}}}}", token="buyerToken",
        tests=f"""{status(200)}
pm.test("no photo links", () => pm.expect(pm.response.text()).to.not.include(pm.collectionVariables.get("evidenceId")));"""),
    req("Reporting it twice → 409", "POST", DISPUTE, token="buyerToken", body={"reason": "NOT_AS_DESCRIBED", "text": "x"}, tests=status(409)),
    req("The order is frozen: completing → 409", "POST", f"{CORE}/api/orders/{{{{orderDId}}}}/complete", token="buyerToken", tests=status(409)),
    req("The order is frozen: returning → 409", "POST", f"{CORE}/api/returns", token="buyerToken",
        body={"orderId": "{{orderDId}}", "items": [{"productId": "{{productId}}"}]}, tests=status(409)),
    req("Somebody else can't read the dispute → 403", "GET", DISPUTE, token="newUserToken", tests=status(403)),
    req("Admin can't decide while the seller has time → 409", "POST", DECISION, token="adminToken", body={"outcome": "REFUNDED", "explanation": "x"}, tests=status(409)),
    req("Buyer can't answer for the seller → 403", "POST", DISPUTE + "/response", token="buyerToken", body={"action": "REFUND"}, tests=status(403)),
    req("Contesting needs a reason → 400", "POST", DISPUTE + "/response", token="sellerToken", body={"action": "CONTEST"}, tests=status(400)),
    req("Seller contests", "POST", DISPUTE + "/response", token="sellerToken", body={"action": "CONTEST", "text": "The size is in the listing", "photos": [{"mediaId": "{{sellerEvidenceId}}", "alt": "Size on the label"}]},
        tests=f"""{status(200)}
pm.test("with an admin now", () => pm.expect(pm.response.json().state).to.eql("UNDER_REVIEW"));"""),
    req("Admin writes to both", "POST", DISPUTE + "/messages", token="adminToken", body={"text": "We are comparing the listing"},
        tests=f"""{status(200)}
pm.test("three messages, the last from Wovely", () => {{
  const m = pm.response.json().messages;
  pm.expect(m).to.have.lengthOf(3);
  pm.expect(m[2].authorName).to.eql("Wovely");
}});"""),
    req("It is in the admins' queue", "GET", f"{CORE}/api/admin/disputes?state=UNDER_REVIEW&size=100", token="adminToken",
        tests=f"""{status(200)}
pm.test("contains order D", () => pm.expect(pm.response.json().disputes.map(d => d.orderId)).to.include(pm.collectionVariables.get("orderDId")));"""),
    req("The queue is for admins → 403", "GET", f"{CORE}/api/admin/disputes", token="sellerToken", tests=status(403)),
    req("Seller can't decide → 403", "POST", DECISION, token="sellerToken", body={"outcome": "SELLER_PAID", "explanation": "x"}, tests=status(403)),
    req("A share above the total → 400", "POST", DECISION, token="adminToken", body={"outcome": "SPLIT", "refundAmount": 99999, "explanation": "x"}, tests=status(400)),
    req("Admin splits: 5 RON to the buyer", "POST", DECISION, token="adminToken",
        body={"outcome": "SPLIT", "refundAmount": 5, "explanation": "The listing shows the size, but not clearly"},
        tests=f"""{status(200)}
{JSON_OK}
pm.test("decided, with the share and the reason", () => {{
  pm.expect(body.state).to.eql("SPLIT");
  pm.expect(body.refundCents).to.eql(500);
  pm.expect(body.explanation).to.include("not clearly");
}});
(function poll(left) {{ // the money travels as a message
  pm.sendRequest({{ url: pm.variables.replaceIn("{{{{baseUrlPayments}}}}/api/wallet/transactions?limit=20"), method: "GET",
    header: {{ Authorization: "Bearer " + pm.collectionVariables.get("buyerToken") }} }}, (err, res) => {{
    const mine = err ? [] : res.json().filter(t => t.orderId === pm.collectionVariables.get("orderDId") && t.type === "REFUND");
    if (!mine.length && left > 0) {{ return setTimeout(() => poll(left - 1), 250); }}
    pm.test("the buyer got 5.00 RON, named as a dispute refund", () => {{
      pm.expect(mine).to.have.lengthOf(1);
      pm.expect(mine[0].amountCents).to.eql(500);
      pm.expect(mine[0].description).to.include("Dispute refund");
    }});
  }});
}})(20);"""),
    req("The order is completed", "GET", f"{CORE}/api/orders/{{{{orderDId}}}}", token="buyerToken",
        tests=f"""{status(200)}
pm.test("COMPLETED, no longer disputed", () => {{
  pm.expect(pm.response.json().status).to.eql("COMPLETED");
  pm.expect(pm.response.json().dispute.canOpen).to.be.false;
}});"""),
    req("The decision is final → 409", "POST", DECISION, token="adminToken", body={"outcome": "REFUNDED", "explanation": "x"}, tests=status(409)),
    req("No new dispute after a decision → 409", "POST", DISPUTE, token="buyerToken", body={"reason": "NOT_AS_DESCRIBED", "text": "x"}, tests=status(409)),
])

reports = folder("Reports", "Flagged content queue; admin may read chat logs only through a CHAT report (PLAN 3.2).", [
    req("Buyer reports chat with seller (other user's id)", "POST", f"{CORE}/api/reports", token="buyerToken",
        body={"reporterId": "{{sellerId}}", "reporterName": "forged", "targetType": "CHAT",
              "targetId": "{{sellerId}}", "targetName": "forged", "reason": "Testing moderation flow", "status": "RESOLVED"},
        tests=f"""{status(200)}
{JSON_OK}
pm.test("reporter comes from the token", () => pm.expect(body.reporterId).to.eql(pm.collectionVariables.get("buyerId")));
pm.test("server-set status and name", () => {{
  pm.expect(body.status).to.eql("PENDING");
  pm.expect(body.targetName).to.eql("Chat with seller");
}});
pm.test("participants stored sorted (PLAN 3.2)", () => {{
  const ids = [pm.collectionVariables.get("buyerId"), pm.collectionVariables.get("sellerId")].sort();
  pm.expect(body.participantIds).to.eql(ids);
  pm.expect(body.targetId).to.eql(ids.join(":"));
}});
pm.collectionVariables.set("reportId", body.id);"""),
    req("Same open chat report again → 409", "POST", f"{CORE}/api/reports", token="buyerToken",
        body={"targetType": "CHAT", "targetId": "{{buyerId}}:{{sellerId}}", "reason": "again"}, tests=status(409)),
    req("Cannot report someone else's conversation → 403", "POST", f"{CORE}/api/reports", token="newUserToken",
        body={"targetType": "CHAT", "targetId": "{{buyerId}}:{{sellerId}}", "reason": "snooping"}, tests=status(403)),
    req("Cannot report a conversation that never happened → 400", "POST", f"{CORE}/api/reports", token="newUserToken",
        body={"targetType": "CHAT", "targetId": "{{adminId}}", "reason": "made up"}, tests=status(400)),
    req("Chat report with unknown user → 404", "POST", f"{CORE}/api/reports", token="buyerToken",
        body={"targetType": "CHAT", "targetId": "000000000000000000000000", "reason": "ghost"}, tests=status(404)),
    req("Report without reason → 400", "POST", f"{CORE}/api/reports", token="buyerToken",
        body={"targetType": "PRODUCT", "targetId": "{{productId}}"}, tests=status(400)),
    req("Unknown target type → 400", "POST", f"{CORE}/api/reports", token="buyerToken",
        body={"targetType": "USER", "targetId": "{{sellerId}}", "reason": "x"}, tests=status(400)),
    req("Anonymous cannot report → 401", "POST", f"{CORE}/api/reports",
        body={"targetType": "PRODUCT", "targetId": "{{productId}}", "reason": "x"}, tests=status(401)),
    req("New user reports listing (name from catalog)", "POST", f"{CORE}/api/reports", token="newUserToken",
        body={"targetType": "PRODUCT", "targetId": "{{productId}}", "targetName": "forged", "reason": "Looks mass-produced"},
        tests=f"""{status(200)}
pm.test("targetName is the real product name", () => pm.expect(pm.response.json().targetName).to.not.eql("forged"));
pm.collectionVariables.set("productReportId", pm.response.json().id);"""),
    req("Report unknown product → 400", "POST", f"{CORE}/api/reports", token="buyerToken",
        body={"targetType": "PRODUCT", "targetId": "000000000000000000000000", "reason": "x"}, tests=status(400)),
    req("Admin flagged-content queue", "GET", f"{CORE}/api/reports/all", token="adminToken",
        tests=f"""{status(200)}
pm.test("contains both reports", () => pm.expect(pm.response.json().map(r => r.id))
  .to.include.members([pm.collectionVariables.get("reportId"), pm.collectionVariables.get("productReportId")]));"""),
    req("Admin reads reported chat log", "GET", f"{CORE}/api/reports/chat-log/{{{{reportId}}}}", token="adminToken",
        tests=f"""{status(200)}
const msgs = pm.response.json();
pm.test("only messages between the two participants", () => {{
  const ids = [pm.collectionVariables.get("buyerId"), pm.collectionVariables.get("sellerId")];
  pm.expect(msgs).to.not.be.empty;
  msgs.forEach(m => {{ pm.expect(ids).to.include(m.senderId); pm.expect(ids).to.include(m.receiverId); }});
}});
pm.test("oldest first", () => {{
  for (let i = 1; i < msgs.length; i++) pm.expect(msgs[i].timestamp >= msgs[i - 1].timestamp).to.be.true;
}});"""),
    req("Product report has no chat log → 400", "GET", f"{CORE}/api/reports/chat-log/{{{{productReportId}}}}", token="adminToken",
        tests=status(400)),
    req("Unknown report chat log → 404", "GET", f"{CORE}/api/reports/chat-log/000000000000000000000000", token="adminToken",
        tests=status(404)),
    req("Admin resolves report", "PATCH", f"{CORE}/api/reports/{{{{reportId}}}}/status", token="adminToken",
        body={"status": "RESOLVED"},
        tests=f"""{status(200)}
pm.test("RESOLVED", () => pm.expect(pm.response.json().status).to.eql("RESOLVED"));"""),
    req("Deciding a decided report → 409", "PATCH", f"{CORE}/api/reports/{{{{reportId}}}}/status", token="adminToken",
        body={"status": "DISMISSED"}, tests=status(409)),
    req("Invalid report status → 400", "PATCH", f"{CORE}/api/reports/{{{{productReportId}}}}/status", token="adminToken",
        body={"status": "DELETED"}, tests=status(400)),
    req("Admin dismisses product report", "PATCH", f"{CORE}/api/reports/{{{{productReportId}}}}/status", token="adminToken",
        body={"status": "DISMISSED"},
        tests=f"""{status(200)}
pm.test("DISMISSED", () => pm.expect(pm.response.json().status).to.eql("DISMISSED"));"""),
    req("Decisions are audited", "GET", f"{CORE}/api/admin/orders/audit", token="adminToken",
        tests=f"""{status(200)}
const types = pm.response.json().map(a => a.actionType);
pm.test("REPORT_RESOLVED, REPORT_DISMISSED and CHAT_LOG_VIEWED logged", () =>
  pm.expect(types).to.include.members(["REPORT_RESOLVED", "REPORT_DISMISSED", "CHAT_LOG_VIEWED"]));"""),
    req("Seller cannot decide reports → 403", "PATCH", f"{CORE}/api/reports/{{{{reportId}}}}/status", token="sellerToken",
        body={"status": "DISMISSED"}, tests=status(403)),
    req("Buyer cannot read report queue → 403", "GET", f"{CORE}/api/reports/all", token="buyerToken",
        tests=status(403)),
    req("Buyer cannot read chat logs → 403", "GET", f"{CORE}/api/reports/chat-log/{{{{reportId}}}}", token="buyerToken",
        tests=status(403)),
])


# --------------------------------------------------------------------------- Search (PLAN 8.2)

def poll_search(query, until, label, tries=40):
    """Test script: re-runs a search until `until(body)` holds. Events reach the index asynchronously
    (products outbox → RabbitMQ → search → OpenSearch refresh), so a single request could race them."""
    return f"""{status(200)}
const want = (body) => {until};
const poll = (left) => pm.sendRequest({{ url: pm.variables.replaceIn("{{{{baseUrlSearch}}}}/api/search?{query}"), method: "GET" }}, (err, res) => {{
  const ok = !err && res.code === 200 && want(res.json());
  if (ok || left === 0) {{
    pm.test("{label}", () => pm.expect(ok, err ? String(err) : JSON.stringify(res.json()).slice(0, 400)).to.be.true);
  }} else {{
    setTimeout(() => poll(left - 1), 250);
  }}
}});
if (!want(pm.response.json())) {{ poll({tries}); }} else {{ pm.test("{label}", () => pm.expect(true).to.be.true); }}"""

HAS_PRODUCT = '(body.items || []).some(i => i.id === pm.collectionVariables.get("productId"))'


LOOKUP_BODY = {"mediaId": "{{lookupPhotoId}}"}

photo_lookup = [
    req("A buyer cannot upload a lookup photo → 403 (PLAN 7.3)", "POST", f"{MEDIA}/api/media/uploads", token="buyerToken",
        body={"purpose": "LOOKUP", "contentType": "image/jpeg", "sizeBytes": PHOTO_SIZE}, tests=status(403)),
    *photo_upload("Seller snaps the listing's photo to find it (PLAN 7.3)", "sellerToken", "LOOKUP", "lookupPhoto"),
    req("A lookup photo is private → 404 for anyone else", "GET", f"{MEDIA}/api/media/{{{{lookupPhotoId}}}}",
        token="makerToken", tests=status(404)),
    req("Find by photo without a token → 401", "POST", f"{GATEWAY}/api/search/photo-lookup", body=LOOKUP_BODY,
        tests=status(401)),
    req("Buyers cannot find by photo → 403", "POST", f"{SEARCH}/api/search/photo-lookup", token="buyerToken",
        body=LOOKUP_BODY, tests=status(403)),
    req("Another seller cannot search with this seller's photo → 403 (IDOR)", "POST", f"{SEARCH}/api/search/photo-lookup",
        token="makerToken", body=LOOKUP_BODY, tests=status(403) + """
pm.test("explains", () => pm.expect(pm.response.json().message).to.eql("This photo belongs to someone else"));"""),
    req("Blank photo id → 400", "POST", f"{SEARCH}/api/search/photo-lookup", token="sellerToken",
        body={"mediaId": " "}, tests=status(400)),
    req("Unknown photo → 404", "POST", f"{SEARCH}/api/search/photo-lookup", token="sellerToken",
        body={"mediaId": "000000000000000000000000"}, tests=status(404)),
    req("Find by photo: the seller's own listing is found as the same picture (through the gateway)", "POST", f"{GATEWAY}/api/search/photo-lookup",
        token="sellerToken", body=LOOKUP_BODY, tests=status(200) + """
// the listing photo is analysed in the background (media job → MediaAnalyzed → search): poll until it is in
const productId = pm.collectionVariables.get("productId");
// several of the seller's listings may carry the very same picture (a tie at 100%): the listing must be among them
const own = (b) => (b.matches || []).find(m => m.productId === productId);
const first = (b) => !!own(b);
const check = (b) => {
  pm.test("own listing among the matches", () => pm.expect(first(b), JSON.stringify(b).slice(0, 400)).to.be.true);
  pm.test("as the same picture (≥ 0.99), nothing ranked above it", () => {
    pm.expect(own(b).similarity).to.be.at.least(0.99);
    pm.expect(b.matches[0].similarity).to.be.at.most(own(b).similarity);
  });
  pm.test("matched by embedding (vision up) or pHash", () => pm.expect(b.method).to.be.oneOf(["EMBEDDING", "PHASH"]));
  pm.test("price in RON and cents (PLAN 7.5)", () => pm.expect(Math.round(b.matches[0].price * 100)).to.eql(b.matches[0].priceCents));
};
const poll = (left) => pm.sendRequest({ url: pm.variables.replaceIn("{{baseUrlGateway}}/api/search/photo-lookup"), method: "POST",
    header: { "Content-Type": "application/json", Authorization: "Bearer " + pm.collectionVariables.get("sellerToken") },
    body: { mode: "raw", raw: JSON.stringify({ mediaId: pm.collectionVariables.get("lookupPhotoId") }) } }, (err, res) => {
  const b = res && res.code === 200 ? res.json() : {};
  if (first(b) || left === 0) { check(b); } else { setTimeout(() => poll(left - 1), 500); }
});
const body = pm.response.json();
if (first(body)) { check(body); } else { poll(60); }"""),
]

search = folder("Search", "PLAN.md 8.2 — OpenSearch catalog search fed by ProductChanged / StockChanged events: typo "
                "tolerance, facets, near me, autocomplete, admin reindex with alias swap. Public, read-only.", [
    req("Approved listing reaches the index (typo: 'wovn baskt')", "GET", f"{SEARCH}/api/search?q=wovn%20baskt",
        tests=poll_search("q=wovn%20baskt", HAS_PRODUCT, "the approved listing is found despite two typos") + """
pm.test("result shape: total, page, items, facets", () => {
  const b = pm.response.json();
  pm.expect(b).to.include.keys("total", "page", "size", "sort", "items", "facets");
  pm.expect(b.facets).to.include.keys("category", "materials", "deliveryEmission", "price", "rating");
  pm.expect(b.sort).to.eql("relevance");
});"""),
    req("Search through the gateway: price in RON and cents, cover photo, no stock leak", "GET",
        f"{GATEWAY}/api/search?q=woven%20basket&category={{{{rootCategoryParam}}}}",
        pre='pm.variables.set("rootCategoryParam", encodeURIComponent(pm.collectionVariables.get("rootCategoryName")));',
        tests=f"""{status(200)}
{JSON_OK}
const hit = body.items.find(i => i.id === pm.collectionVariables.get("productId"));
pm.test("found under its category", () => pm.expect(hit).to.be.an("object"));
pm.test("price and priceCents agree (PLAN 7.5)", () => pm.expect(Math.round(hit.price * 100)).to.eql(hit.priceCents));
pm.test("cover image carries alt text and signed renditions (PLAN 7.2)", () => {{
  pm.expect(hit.images[0].alt).to.be.a("string").and.not.empty;
  pm.expect(hit.images[0].urls.card).to.match(/^[/]img[/]/);
}});
pm.test("only a stock flag, never the seller's stock count", () => {{
  pm.expect(hit).to.have.property("inStock");
  pm.expect(hit).to.not.have.property("stockQuantity");
}});
pm.test("category facet counts the listing", () =>
  pm.expect(body.facets.category.map(b => b.value)).to.include(pm.collectionVariables.get("rootCategoryName")));"""),
    req("Facet filter: material + low-emission delivery", "GET",
        f"{SEARCH}/api/search?q=basket&material=willow&deliveryEmission=LOW&handmade=true",
        tests=f"""{status(200)}
{JSON_OK}
pm.test("listing matches every filter", () => pm.expect(body.items.map(i => i.id)).to.include(pm.collectionVariables.get("productId")));
pm.test("every hit is zero- or low-emission", () => body.items.forEach(i => pm.expect(i.deliveryEmission).to.be.oneOf(["ZERO", "LOW"])));
pm.test("material facet still lists willow", () => pm.expect(body.facets.materials.map(b => b.value)).to.include("willow"));"""),
    req("Zero-emission filter follows the listing's real delivery level", "GET", f"{SEARCH}/api/search?q=woven%20basket&deliveryEmission=ZERO",
        # The seller switched the listing to local pickup (ZERO) in the Products folder just before: the index learns
        # it from ProductChanged within about half a second, so this waits for it like the other search checks.
        tests=poll_search("q=woven%20basket&deliveryEmission=ZERO", HAS_PRODUCT,
                          "the local-pickup listing shows up in a ZERO-only search") + """
pm.sendRequest({ url: pm.variables.replaceIn("{{baseUrlProducts}}/api/products/{{productId}}"), method: "GET" }, (err, res) => {
  pm.test("…because products says its delivery is ZERO (local pickup counts)", () => pm.expect(res.json().deliveryEmission).to.eql("ZERO"));
});
pm.test("every hit is zero-emission", () => pm.response.json().items.forEach(i => pm.expect(i.deliveryEmission).to.eql("ZERO")));"""),
    req("Near Sibiu, sorted by distance", "GET", f"{SEARCH}/api/search?q=basket&near=45.79,24.15&radiusKm=50&sort=distance",
        tests=f"""{status(200)}
{JSON_OK}
const hit = body.items.find(i => i.id === pm.collectionVariables.get("productId"));
pm.test("the Sibiu listing is within 50 km", () => pm.expect(hit).to.be.an("object"));
pm.test("hits carry their distance, nearest first", () => {{
  const d = body.items.map(i => i.distanceKm);
  d.forEach(x => pm.expect(x).to.be.a("number").and.at.most(50));
  pm.expect(d).to.eql([...d].sort((a, b) => a - b));
}});"""),
    req("Autocomplete suggests the listing name", "GET", f"{SEARCH}/api/search/suggest?q=QA%20Wov",
        tests=f"""{status(200)}
pm.test("suggestion for the listing", () =>
  pm.expect(pm.response.json().map(s => s.id)).to.include(pm.collectionVariables.get("productId")));"""),
    req("radiusKm without near → 400", "GET", f"{SEARCH}/api/search?radiusKm=10",
        tests=f"""{status(400)}
pm.test("explains", () => pm.expect(pm.response.json().message).to.eql("radiusKm needs near=lat,lon"));"""),
    req("near off the map → 400", "GET", f"{SEARCH}/api/search?near=95,10", tests=status(400)),
    req("Page size over 100 → 400", "GET", f"{SEARCH}/api/search?size=1000", tests=status(400)),
    req("Unknown sort → 400", "GET", f"{SEARCH}/api/search?sort=cheapest", tests=status(400)),
    req("Reindex without a token → 401", "POST", f"{GATEWAY}/api/admin/search/reindex", tests=status(401)),
    req("Seller cannot reindex → 403", "POST", f"{SEARCH}/api/admin/search/reindex", token="sellerToken", tests=status(403)),
    req("Buyer cannot read reindex status → 403", "GET", f"{SEARCH}/api/admin/search/reindex", token="buyerToken",
        tests=status(403)),
    req("Internal reindex is not reachable through the gateway → 404", "POST", f"{GATEWAY}/internal/search/reindex",
        tests=status(404)),
    req("Internal reindex needs the service key → 401", "POST", f"{SEARCH}/internal/search/reindex", tests=status(401)),
    req("Admin starts a reindex (alias swap, zero downtime)", "POST", f"{GATEWAY}/api/admin/search/reindex", token="adminToken",
        tests=f"""{status(202, 409)}
if (pm.response.code === 202) {{
  pm.test("running", () => pm.expect(pm.response.json().state).to.eql("RUNNING"));
}}"""),
    req("Search keeps answering during and after the reindex", "GET", f"{SEARCH}/api/search?q=woven%20basket",
        tests=poll_search("q=woven%20basket", HAS_PRODUCT, "the listing is in the new index too") + """
const check = (left) => pm.sendRequest({ url: pm.variables.replaceIn("{{baseUrlSearch}}/api/admin/search/reindex"), method: "GET",
    header: { Authorization: "Bearer " + pm.collectionVariables.get("adminToken") } }, (err, res) => {
  const st = res && res.json().state;
  if (st === "RUNNING" && left > 0) { setTimeout(() => check(left - 1), 250); return; }
  pm.test("reindex finished (DONE)", () => pm.expect(st).to.eql("DONE"));
});
check(80);"""),
    *photo_lookup,
])

# --------------------------------------------------------------------------- Cleanup

cleanup = folder("Cleanup", "Archives the test product so repeated runs don't pile up catalog entries.", [
    req("Seller deletes (archives) test product", "DELETE", f"{PRODUCTS}/api/products/seller/{{{{sellerId}}}}/product/{{{{productId}}}}", token="sellerToken",
        tests=f"""{status(200)}
pm.sendRequest({{ url: pm.variables.replaceIn("{{{{baseUrlProducts}}}}/api/products/{{{{productId}}}}"), method: "GET" }}, (err, res) => {{
  pm.test("soft-deleted: still resolvable for order history, status ARCHIVED (PLAN 2.8)", () => pm.expect(res.json().status).to.eql("ARCHIVED"));
}});"""),
    req("Archived product left the catalog", "GET", f"{PRODUCTS}/api/products",
        tests=f"""{status(200)}
pm.test("not listed", () => pm.expect(pm.response.json().map(p => p.id)).to.not.include(pm.collectionVariables.get("productId")));"""),
    req("Archived product cannot be ordered → 400", "POST", f"{CORE}/api/orders", token="buyerToken",
        body=order_body_raw(1), tests=status(400)),
    req("Archived listing leaves the search index (PLAN 8.2)", "GET", f"{SEARCH}/api/search?q=woven%20basket",
        tests=poll_search("q=woven%20basket", "!" + HAS_PRODUCT, "the archived listing is no longer found")),
    req("After everything the books still balance (PLAN 8.4)", "GET", f"{PAYMENTS}/api/admin/payments/trial-balance", token="adminToken",
        tests=BOOKS_BALANCE),
])

# --------------------------------------------------------------------------- collections

# --------------------------------------------------------------------------- Notifications (PLAN.md 8.3)

def poll_get(url, token_var, until, label, tries=60, then=""):
    """Test script: re-reads `url` until `until(body)` holds. Notifications arrive asynchronously
    (outbox relay → RabbitMQ → notifications), so one request could race them. `then` runs with the body."""
    auth = f'header: {{ Authorization: "Bearer " + pm.collectionVariables.get("{token_var}") }},' if token_var else ""
    return f"""const want = (body) => {until};
const done = (body, ok) => {{
  pm.test("{label}", () => pm.expect(ok, JSON.stringify(body).slice(0, 400)).to.be.true);
  if (ok) {{ {then} }}
}};
const poll = (left) => pm.sendRequest({{ url: pm.variables.replaceIn("{url}"), method: "GET", {auth} }}, (err, res) => {{
  const body = !err && res.code === 200 ? res.json() : {{}};
  if (want(body) || left === 0) {{ done(body, want(body)); }} else {{ setTimeout(() => poll(left - 1), 500); }}
}});
const first = pm.response.code === 200 ? pm.response.json() : {{}};
if (want(first)) {{ done(first, true); }} else {{ poll({tries}); }}"""

SHIPPED_NOTE = '(body.items || []).find(n => n.type === "ORDER_UPDATE" && n.title.includes(pm.collectionVariables.get("orderBNumber")))'

notifications = folder("Notifications", "PLAN.md 8.3 — order, return, listing, penalty and chat events become in-app "
                       "notifications and emails (Mailpit in dev/CI), per user preferences. The SSE stream "
                       "(/api/notifications/stream) is covered by the gateway IT and Playwright, not here.", [
    req("Inbox without a token → 401", "GET", f"{NOTIFY}/api/notifications", tests=status(401)),
    req("Buyer is told that order B shipped (event → inbox)", "GET", f"{NOTIFY}/api/notifications?size=50",
        token="buyerToken", tests=status(200) + "\n" + poll_get(f"{NOTIFY}/api/notifications?size=50", "buyerToken",
        "!!" + SHIPPED_NOTE, "an ORDER_UPDATE entry names order B",
        then="""const n = """ + SHIPPED_NOTE.replace("body.items", "body.items") + """;
pm.collectionVariables.set("notificationId", n.id);
pm.test("entry shape: id, type, title, body, link, read, createdAt; no owner id", () => {
  pm.expect(n).to.include.keys("id", "type", "title", "body", "link", "read", "createdAt");
  pm.expect(n).to.not.have.property("userId");
  pm.expect(n.link).to.eql("/cart?tab=shipped");
});
pm.test("page shape with the unread count", () => pm.expect(body).to.include.keys("items", "page", "size", "total", "unread"));""")),
    req("Seller is told about the dispute, with the deadline (PLAN 9.2)", "GET", f"{NOTIFY}/api/notifications?size=50", token="sellerToken",
        tests=status(200) + "\n" + poll_get(f"{NOTIFY}/api/notifications?size=50", "sellerToken",
        '(body.items || []).some(n => n.type === "DISPUTE_UPDATE" && n.link === "/orders/" + pm.collectionVariables.get("orderDId") + "/dispute" && /\\d{2}\\.\\d{2}\\.\\d{4}, \\d{2}:\\d{2}/.test(n.body))',
        "a DISPUTE_UPDATE entry names the date")),
    req("Buyer is told about the decision and the amount (PLAN 9.2)", "GET", f"{NOTIFY}/api/notifications?size=50", token="buyerToken",
        tests=status(200) + "\n" + poll_get(f"{NOTIFY}/api/notifications?size=50", "buyerToken",
        '(body.items || []).some(n => n.type === "DISPUTE_UPDATE" && n.body.includes("5.00 RON"))', "5.00 RON are mentioned")),
    req("Seller is told about the buyer's chat message", "GET", f"{NOTIFY}/api/notifications?size=50", token="sellerToken",
        tests=status(200) + "\n" + poll_get(f"{NOTIFY}/api/notifications?size=50", "sellerToken",
        '(body.items || []).some(n => n.type === "CHAT" && n.link === "/messages")', "a CHAT entry for the seller")),
    req("Unread count through the gateway", "GET", f"{GATEWAY}/api/notifications/unread-count", token="buyerToken",
        tests=f"""{status(200)}
pm.test("at least the shipped notice is unread", () => pm.expect(pm.response.json().count).to.be.at.least(1));"""),
    req("Another user cannot mark the buyer's notification read → 404 (IDOR)", "POST",
        f"{NOTIFY}/api/notifications/{{{{notificationId}}}}/read", token="newUserToken", tests=status(404)),
    req("Buyer marks it read → 204", "POST", f"{NOTIFY}/api/notifications/{{{{notificationId}}}}/read",
        token="buyerToken", tests=status(204)),
    req("…and it shows as read", "GET", f"{NOTIFY}/api/notifications?size=50", token="buyerToken",
        tests=f"""{status(200)}
pm.test("read", () => pm.expect(pm.response.json().items.find(n => n.id === pm.collectionVariables.get("notificationId")).read).to.be.true);"""),
    req("Page size over 50 → 400", "GET", f"{NOTIFY}/api/notifications?size=500", token="buyerToken", tests=status(400)),
    req("The buyer got the shipped email (Mailpit)", "GET", f"{MAILPIT}/api/v1/search?query={{{{orderBNumber}}}}",
        tests=poll_get(f"{MAILPIT}/api/v1/search?query={{{{orderBNumber}}}}", None,
        '(body.messages || []).some(m => (m.Subject || "").includes(pm.collectionVariables.get("orderBNumber")))',
        "an email whose subject names order B",
        then="""pm.test("sent from Wovely, to one person", () => {
  const m = body.messages.find(x => x.Subject.includes(pm.collectionVariables.get("orderBNumber")));
  pm.expect(m.From.Address).to.match(/wovely/);
  pm.expect(m.To.length).to.eql(1);
});""")),
    req("Default preferences", "GET", f"{NOTIFY}/api/notifications/preferences", token="buyerToken",
        tests=f"""{status(200)}
{JSON_OK}
pm.test("every type, account email locked", () => {{
  pm.expect(body.channels).to.have.all.keys("ORDER_UPDATE", "RETURN_UPDATE", "DISPUTE_UPDATE", "LISTING_MODERATION", "ACCOUNT", "CHAT");
  pm.expect(body.lockedEmail).to.eql(["ACCOUNT"]);
  pm.expect(body.channels.ACCOUNT).to.include("EMAIL");
  pm.expect(body.language).to.be.oneOf(["ro", "en"]);
}});"""),
    req("Unsupported language → 400", "PUT", f"{NOTIFY}/api/notifications/preferences", token="buyerToken",
        body={"language": "de"}, tests=status(400)),
    req("Account emails cannot be switched off → 400", "PUT", f"{NOTIFY}/api/notifications/preferences",
        token="buyerToken", body={"channels": {"ACCOUNT": ["IN_APP"]}}, tests=status(400)),
    req("Unknown notification type → 400", "PUT", f"{NOTIFY}/api/notifications/preferences", token="buyerToken",
        body={"channels": {"SPAM": ["EMAIL"]}}, tests=status(400)),
    req("English, orders in the app only", "PUT", f"{NOTIFY}/api/notifications/preferences", token="buyerToken",
        body={"language": "en", "channels": {"ORDER_UPDATE": ["IN_APP"]}}, tests=f"""{status(200)}
{JSON_OK}
pm.test("saved", () => {{
  pm.expect(body.language).to.eql("en");
  pm.expect(body.channels.ORDER_UPDATE).to.eql(["IN_APP"]);
  pm.expect(body.channels.RETURN_UPDATE).to.include("EMAIL");
}});"""),
    req("Back to the defaults (keeps reruns stable)", "PUT", f"{NOTIFY}/api/notifications/preferences",
        token="buyerToken", body={"language": "ro", "channels": {"ORDER_UPDATE": ["IN_APP", "EMAIL"]}},
        tests=status(200)),
    req("Mark all read", "POST", f"{NOTIFY}/api/notifications/read-all", token="buyerToken", tests=f"""{status(200)}
pm.test("reports how many", () => pm.expect(pm.response.json().updated).to.be.a("number"));"""),
    req("…unread count is zero", "GET", f"{NOTIFY}/api/notifications/unread-count", token="buyerToken",
        tests=f"""{status(200)}
pm.test("zero", () => pm.expect(pm.response.json().count).to.eql(0));"""),
])

# --------------------------------------------------------------------------- Account emails (PLAN.md 9.1)

FORGOT_BODY = "If an account uses that address, we have sent it a link to choose a new password."

account_emails = folder("Account emails", "PLAN.md 9.1 — email verification, password reset and change of email. "
                        "Links are read from Mailpit's API: the token exists only in the email.", [
    req("Sign up a new account (unconfirmed)", "POST", f"{CORE}/api/auth/signup",
        pre="""
const suffix = Date.now().toString(36);
pm.collectionVariables.set("acctUser", ("ae_" + suffix).slice(0, 20));
pm.collectionVariables.set("acctEmail", ("ae_" + suffix).slice(0, 20) + "@wovely.test");
pm.collectionVariables.set("acctNewEmail", ("ne_" + suffix).slice(0, 20) + "@wovely.test");
""",
        body={"username": "{{acctUser}}", "email": "{{acctEmail}}", "password": "secret123"}, tests=status(200)),
    req("Sign in: the address is not confirmed yet", "POST", f"{CORE}/api/auth/signin",
        body={"username": "{{acctUser}}", "password": "secret123"}, tests=f"""{status(200)}
{JSON_OK}
pm.test("emailVerified false, in the body and the token", () => {{
  pm.expect(body.emailVerified).to.eql(false);
  pm.expect(JSON.parse(atob(body.accessToken.split(".")[1].replace(/-/g, "+").replace(/_/g, "/"))).ev).to.eql(false);
}});
pm.collectionVariables.set("acctToken", body.accessToken);"""),
    req("Unconfirmed accounts cannot check out → 403", "POST", f"{CORE}/api/orders", token="acctToken",
        body={"items": [{"productId": "{{productId}}", "quantity": 1}], "deliveryOption": "BICYCLE"},
        tests=f"""{status(403)}
pm.test("says why", () => pm.expect(pm.response.json().message).to.eql("Confirm your email address before checking out"));"""),
    req("Unconfirmed makers cannot publish a listing → 403", "POST", f"{PRODUCTS}/api/products", token="makerToken",
        body={"name": "Too early", "price": 10}, tests=f"""{status(403)}
pm.test("says why", () => pm.expect(pm.response.json().message).to.eql("Confirm your email address before publishing listings"));"""),
    req("The verification email arrived (Mailpit)", "GET", f"{MAILPIT}/api/v1/search?query=to:{{{{acctEmail}}}}",
        tests=mailed_token("acctEmail", "/verify-email", "verifyToken", "a verify-email link with a 256-bit token")),
    req("Resend without a session → 401", "POST", f"{CORE}/api/user/me/verification-email", tests=status(401)),
    req("Confirm with a made-up token → 400", "POST", f"{CORE}/api/auth/verify-email",
        body={"token": "made-up-token"}, tests=status(400)),
    req("Confirm the address from the link", "POST", f"{CORE}/api/auth/verify-email", body={"token": "{{verifyToken}}"},
        tests=f"""{status(200)}
pm.test("confirmed", () => pm.expect(pm.response.json()).to.include({{ emailVerified: true, email: pm.collectionVariables.get("acctEmail") }}));"""),
    req("The same link a second time → 400 (single use)", "POST", f"{CORE}/api/auth/verify-email",
        body={"token": "{{verifyToken}}"}, tests=status(400)),
    req("Sign in again: confirmed", "POST", f"{CORE}/api/auth/signin",
        body={"username": "{{acctUser}}", "password": "secret123"}, tests=f"""{status(200)}
pm.test("emailVerified true", () => pm.expect(pm.response.json().emailVerified).to.eql(true));
pm.collectionVariables.set("acctToken", pm.response.json().accessToken);"""),
    req("Resend for a confirmed address → 409", "POST", f"{CORE}/api/user/me/verification-email", token="acctToken",
        tests=status(409)),
    req("Forgot password, unknown address → 202", "POST", f"{CORE}/api/auth/forgot-password",
        body={"email": "nobody-{{acctEmail}}"}, tests=f"""{status(202)}
pm.collectionVariables.set("forgotUnknownBody", pm.response.text());
pm.test("generic answer", () => pm.expect(pm.response.json().message).to.eql("{FORGOT_BODY}"));"""),
    req("Forgot password, known address → 202 with the very same body (no enumeration)", "POST",
        f"{CORE}/api/auth/forgot-password", body={"email": "{{acctEmail}}"}, tests=f"""{status(202)}
pm.test("byte-for-byte the same answer", () => pm.expect(pm.response.text()).to.eql(pm.collectionVariables.get("forgotUnknownBody")));"""),
    req("Forgot password with a malformed address → 400", "POST", f"{CORE}/api/auth/forgot-password",
        body={"email": "not-an-address"}, tests=status(400)),
    req("Forgot password again through the gateway within 10 s → 429 (rate limit)", "POST",
        f"{GATEWAY}/api/auth/forgot-password", body={"email": "nobody-{{acctEmail}}"},
        pre='pm.request.headers.upsert({ key: "X-Real-IP", value: "198.51.100.91" });',
        tests="""pm.test("the first one passes", () => pm.expect(pm.response.code).to.eql(202));
pm.sendRequest({ url: pm.variables.replaceIn("{{baseUrlGateway}}/api/auth/forgot-password"), method: "POST",
    header: { "Content-Type": "application/json", "X-Real-IP": "198.51.100.91" },
    body: { mode: "raw", raw: JSON.stringify({ email: "nobody@wovely.test" }) } }, (err, res) => {
  pm.test("the next one from the same client is 429", () => pm.expect(res.code).to.eql(429));
});"""),
    req("The reset email arrived (Mailpit)", "GET", f"{MAILPIT}/api/v1/search?query=to:{{{{acctEmail}}}}",
        tests=mailed_token("acctEmail", "/reset-password", "resetToken", "a reset-password link with a 256-bit token")),
    req("Keep a session from before the reset", "POST", f"{CORE}/api/auth/signin",
        body={"username": "{{acctUser}}", "password": "secret123"}, tests=f"""{status(200)}
{SET_COOKIES}
pm.collectionVariables.set("acctRefresh", cookieValue("wovely_refresh"));
pm.collectionVariables.set("acctCsrf", cookieValue("XSRF-TOKEN"));"""),
    req("Reset with a too-short password → 400", "POST", f"{CORE}/api/auth/reset-password",
        body={"token": "{{resetToken}}", "password": "123"}, tests=status(400)),
    req("Reset the password from the link", "POST", f"{CORE}/api/auth/reset-password",
        body={"token": "{{resetToken}}", "password": "brand-new-1"}, tests=status(200)),
    req("The same reset link again → 400", "POST", f"{CORE}/api/auth/reset-password",
        body={"token": "{{resetToken}}", "password": "another-2"}, tests=status(400)),
    req("The old password no longer works → 401", "POST", f"{CORE}/api/auth/signin",
        body={"username": "{{acctUser}}", "password": "secret123"}, tests=status(401)),
    req("The session from before the reset is gone → 401", "POST", f"{CORE}/api/auth/refresh",
        headers=session_headers("acctRefresh", "acctCsrf"), tests=status(401)),
    req("The new password works", "POST", f"{CORE}/api/auth/signin",
        body={"username": "{{acctUser}}", "password": "brand-new-1"}, tests=f"""{status(200)}
pm.collectionVariables.set("acctToken", pm.response.json().accessToken);"""),
    req("Change of email without a session → 401", "POST", f"{CORE}/api/user/me/email",
        body={"newEmail": "{{acctNewEmail}}", "currentPassword": "brand-new-1"}, tests=status(401)),
    req("Change of email with a wrong password → 400", "POST", f"{CORE}/api/user/me/email", token="acctToken",
        body={"newEmail": "{{acctNewEmail}}", "currentPassword": "wrong"}, tests=status(400)),
    req("Change of email → 202, a link goes to the new address", "POST", f"{CORE}/api/user/me/email", token="acctToken",
        body={"newEmail": "{{acctNewEmail}}", "currentPassword": "brand-new-1"}, tests=status(202)),
    req("The confirmation email reached the new address (Mailpit)", "GET",
        f"{MAILPIT}/api/v1/search?query=to:{{{{acctNewEmail}}}}",
        tests=mailed_token("acctNewEmail", "/verify-email", "changeToken", "a verify-email link for the new address")),
    req("Until then the old address stays", "GET", f"{CORE}/api/user/profile/{{{{acctId}}}}", token="acctToken",
        pre='pm.collectionVariables.set("acctId", JSON.parse(atob(pm.collectionVariables.get("acctToken").split(".")[1].replace(/-/g, "+").replace(/_/g, "/"))).uid);',
        tests=f"""{status(200)}
pm.test("old address, new one pending", () => {{
  pm.expect(pm.response.json().email).to.eql(pm.collectionVariables.get("acctEmail"));
  pm.expect(pm.response.json().pendingEmail).to.eql(pm.collectionVariables.get("acctNewEmail"));
}});"""),
    req("Using the link switches the address", "POST", f"{CORE}/api/auth/verify-email", body={"token": "{{changeToken}}"},
        tests=f"""{status(200)}
pm.test("new address", () => pm.expect(pm.response.json().email).to.eql(pm.collectionVariables.get("acctNewEmail")));"""),
])

VARIABLES = [
    "cspNonce", "lookupPhotoId", "lookupPhotoUploadUrl", "makerToken", "listingPhotoId", "listingPhotoUploadUrl", "makerPhotoId", "makerPhotoUploadUrl", "newPhotoId", "newPhotoUploadUrl", "reviewPhotoId", "reviewPhotoUploadUrl", "workshopPhotoId", "workshopPhotoUploadUrl", "photoId", "photoUploadUrl", "photoThumb", "svgId", "svgUploadUrl", "refreshA", "refreshB", "refreshC", "refreshA2", "csrfA", "csrfB", "csrfC", "csrfA2",
    "orderTamperedId",
    "adminToken", "adminId", "sellerToken", "sellerId", "buyerToken", "buyerId",
    "newUsername", "newEmail", "newUserToken", "newUserId", "garbageToken",
    "rootCategoryId", "rootCategoryName", "productId", "productPrice",
    "notificationId", "newUserVerifyToken", "acctUser", "acctEmail", "acctNewEmail", "acctToken", "acctId", "acctRefresh", "acctCsrf", "verifyToken", "resetToken", "changeToken", "forgotUnknownBody", "orderAId", "orderBId", "orderBNumber", "chatMessageId", "returnId", "reportId", "productReportId", "orderBTracking", "addressId", "walletBefore",
]

def collection(name, description, items, pid):
    return {
        "info": {
            "_postman_id": pid,
            "name": name,
            "description": description,
            "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json",
        },
        "item": items,
        "variable": [{"key": k, "value": ""} for k in VARIABLES],
        # Requests carry session cookies explicitly (see SET_COOKIES); drop whatever the runner's jar kept from
        # earlier responses so a jar cookie can never stand in for, or shadow, the one a request names.
        "event": [{"listen": "prerequest", "script": {"type": "text/javascript", "exec": js("""
const jar = pm.cookies.jar();
const url = pm.variables.replaceIn(pm.request.url.toString());
["wovely_refresh", "XSRF-TOKEN"].forEach(name => jar.unset(url, name, err => err && console.warn("cookie jar", err)));
""")}}],
    }

media = folder("Media", "PLAN.md 8.1 — pre-signed uploads straight to Garage through nginx, validation and EXIF "
               "stripping on confirm, signed imgproxy renditions, ownership checks.", [
    req("Upload ticket without a token → 401", "POST", f"{MEDIA}/api/media/uploads",
        body={"purpose": "REVIEW", "contentType": "image/jpeg", "sizeBytes": 10}, tests=status(401)),
    req("A buyer cannot upload listing photos → 403", "POST", f"{MEDIA}/api/media/uploads", token="buyerToken",
        body={"purpose": "LISTING", "contentType": "image/jpeg", "sizeBytes": 10}, tests=status(403)),
    req("SVG is refused up front → 400", "POST", f"{MEDIA}/api/media/uploads", token="buyerToken",
        body={"purpose": "REVIEW", "contentType": "image/svg+xml", "sizeBytes": 10},
        tests=f"""{status(400)}
pm.test("names the accepted types", () => pm.expect(pm.response.json().message).to.include("JPEG, PNG and WebP"));"""),
    req("Over 8 MB is refused up front → 400", "POST", f"{MEDIA}/api/media/uploads", token="buyerToken",
        body={"purpose": "REVIEW", "contentType": "image/jpeg", "sizeBytes": 8 * 1024 * 1024 + 1}, tests=status(400)),
    req("Unknown purpose → 400", "POST", f"{MEDIA}/api/media/uploads", token="buyerToken",
        body={"purpose": "SELFIE", "contentType": "image/jpeg", "sizeBytes": 10}, tests=status(400)),
    ticket("Ticket for a phone photo (EXIF GPS, rotated)", "buyerToken", "REVIEW", "image/jpeg", PHOTO_SIZE, "photo"),
    req("Confirm before uploading → 409", "POST", f"{MEDIA}/api/media/{{{{photoId}}}}/confirm", token="buyerToken",
        tests=status(409)),
    upload("Upload with another Content-Type → 403 from the store (signed)", "photo", "image/png", PHOTO, expect=403),
    upload("Browser PUTs the photo straight to the store (via nginx)", "photo", "image/jpeg", PHOTO),
    req("Someone else cannot confirm it → 403 (IDOR)", "POST", f"{MEDIA}/api/media/{{{{photoId}}}}/confirm",
        token="newUserToken", tests=status(403)),
    req("Owner confirms → READY, upright, renditions", "POST", f"{MEDIA}/api/media/{{{{photoId}}}}/confirm",
        token="buyerToken",
        tests=f"""{status(200)}
{JSON_OK}
pm.test("validated and re-encoded", () => {{
  pm.expect(body.status).to.eql("READY");
  pm.expect(body.contentType).to.eql("image/jpeg");
}});
pm.test("EXIF orientation applied: 640×480 stored as 480×640", () => {{
  pm.expect(body.width).to.eql(480);
  pm.expect(body.height).to.eql(640);
}});
pm.test("signed same-origin renditions", () => {{
  pm.expect(Object.keys(body.urls)).to.have.members(["thumb", "card", "full"]);
  Object.values(body.urls).forEach(u => pm.expect(u).to.match(/^[/]img[/][A-Za-z0-9_-]{{43}}[/]/));
}});
pm.collectionVariables.set("photoThumb", body.urls.thumb);"""),
    req("Confirming again is harmless → 200", "POST", f"{MEDIA}/api/media/{{{{photoId}}}}/confirm", token="buyerToken",
        tests=f"""{status(200)}
pm.test("still READY", () => pm.expect(pm.response.json().status).to.eql("READY"));"""),
    req("Thumbnail through nginx → imgproxy, as WebP", "GET", "{{baseUrlWeb}}{{photoThumb}}",
        headers={"Accept": "image/webp,image/*"},
        tests=f"""{status(200)}
pm.test("WebP negotiated from Accept", () => pm.expect(pm.response.headers.get("Content-Type")).to.eql("image/webp"));
pm.test("no trace of the GPS position", () => pm.expect(pm.response.text()).to.not.include("GPS-SECRET"));"""),
    req("Thumbnail with a tampered size → 403", "GET", "{{baseUrlWeb}}{{photoThumb}}",
        pre='pm.request.url = pm.variables.replaceIn(pm.request.url.toString()).replace("rs:fill:320:320", "rs:fill:3200:3200");',
        tests=status(403)),
    req("The store cannot be read through nginx → 403", "GET", "{{baseUrlWeb}}/wovely-media/incoming/{{photoId}}",
        tests=status(403)),
    req("A ready review photo is public", "GET", f"{MEDIA}/api/media/{{{{photoId}}}}",
        tests=f"""{status(200)}
pm.test("READY with renditions", () => pm.expect(pm.response.json().urls.card).to.be.a("string"));"""),
    req("Media API is routed by the gateway", "GET", f"{GATEWAY}/api/media/{{{{photoId}}}}",
        tests=f"""{status(200)}
{ONE_CORRELATION_ID}"""),
    req("/internal/media is blocked at the gateway", "POST", f"{GATEWAY}/internal/media/attach",
        body={"ownerId": "x", "purpose": "LISTING", "ids": ["{{photoId}}"], "attachedTo": "listing:x"}, tests=status(403, 404)),
    ticket("Ticket for an SVG disguised as PNG", "buyerToken", "REVIEW", "image/png", SVG_SIZE, "svg"),
    upload("The store accepts the bytes (it can't tell)", "svg", "image/png", SVG),
    req("Confirm sniffs the content → 422, upload deleted", "POST", f"{MEDIA}/api/media/{{{{svgId}}}}/confirm",
        token="buyerToken",
        tests=f"""{status(422)}
pm.test("explains why", () => pm.expect(pm.response.json().message).to.eql("Only JPEG, PNG and WebP images are accepted"));"""),
    req("The rejected upload stays rejected → 409", "POST", f"{MEDIA}/api/media/{{{{svgId}}}}/confirm",
        token="buyerToken", tests=status(409)),
    req("Someone else cannot delete the photo → 403", "DELETE", f"{MEDIA}/api/media/{{{{photoId}}}}",
        token="newUserToken", tests=status(403)),
    req("Owner deletes the photo → 204", "DELETE", f"{MEDIA}/api/media/{{{{photoId}}}}", token="buyerToken",
        tests=status(204)),
    req("Deleted media is gone for everyone else → 404", "GET", f"{MEDIA}/api/media/{{{{photoId}}}}",
        tests=status(404)),
    req("…and its renditions are gone too", "GET", "{{baseUrlWeb}}{{photoThumb}}", tests=status(404)),
    *photo_upload("Workshop photo", "sellerToken", "AVATAR", "workshopPhoto"),
    req("The old workshopImageUrl field is refused → 400 (PLAN 7.2)", "PUT", f"{CORE}/api/user/profile/{{{{sellerId}}}}",
        token="sellerToken", body={"workshopImageUrl": "https://images.unsplash.com/photo-1"}, tests=status(400)),
    req("Someone else can't use the maker's workshop photo → 403", "PUT", f"{CORE}/api/user/profile/{{{{newUserId}}}}",
        token="newUserToken", body={"workshopImage": {"mediaId": "{{workshopPhotoId}}", "alt": "Not mine"}}, tests=status(403)),
    req("Maker sets the workshop photo", "PUT", f"{CORE}/api/user/profile/{{{{sellerId}}}}", token="sellerToken",
        body={"workshopImage": {"mediaId": "{{workshopPhotoId}}", "alt": "Looms by the workshop window"}}, tests=status(200)),
    req("The public maker profile shows it", "GET", f"{CORE}/api/public/users/seller/{{{{sellerId}}}}",
        tests=f"""{status(200)}
{JSON_OK}
pm.test("workshop photo with description and renditions", () => {{
  pm.expect(body.workshopImage.alt).to.eql("Looms by the workshop window");
  pm.expect(body.workshopImageUrl).to.eql(body.workshopImage.urls.card);
}});"""),
])

main = collection(
    "Wovely API",
    "End-to-end API scenario for the Wovely microservices (core :8081, products :8082, inventory :8083, "
    "media :8084, search :8085, notifications :8086, payments :8087; Mailpit :8025).\n"
    "Run the whole collection in order with an environment from postman/. Generated by "
    "scripts/postman/build_collection.py — edit that script, not this file.",
    [auth, gateway, web, media, products, search, inventory, orders_buyer, orders_seller, payments, admin, chat, reviews, returns, disputes, reports, notifications, account_emails, cleanup],
    "6f1e0a52-3c1b-4d47-9a8e-0b7a1c2d3e01",
)

# --------------------------------------------------------------------------- seed collection
# Replaces the former root scripts (inject_reviews*.ps1, p1-3.json, mock_products.json, ...).

SEED_PRODUCTS = [
    {"name": "Handcrafted Ceramic Mug", "description": "Solar-powered kiln fired mug.", "price": 24.5,
     "photo": ("postman/fixtures/seed-mug.jpg", "Indigo mug with a madder glaze"), "category": "Home & Living",
     "categoryPath": "Home & Living > Ceramics", "city": "Cluj-Napoca", "region": "Transylvania",
     "co2EmissionScore": "Low", "shippingMethod": "Carbon Neutral Courier", "stockQuantity": 15},
    {"name": "Woven Easter Basket", "description": "Purple hand-woven basket.", "price": 105.0,
     "photo": ("postman/fixtures/seed-basket.jpg", "Woven basket in weld yellow"), "category": "Art & Collectibles",
     "categoryPath": "Art & Collectibles", "city": "Sibiu", "region": "Sibiu", "latitude": 45.7983, "longitude": 24.1256,
     "co2EmissionScore": "Low", "shippingMethod": "Standard", "stockQuantity": 9},
    {"name": "Hand-thrown Vase", "description": "Stoneware vase with natural glaze.", "price": 68.0,
     "photo": ("postman/fixtures/seed-vase.jpg", "Moss-green stoneware vase"), "category": "Home & Living",
     "categoryPath": "Home & Living > Ceramics", "city": "Brașov", "region": "Brașov",
     "co2EmissionScore": "Medium", "shippingMethod": "Standard", "stockQuantity": 4},
]
SEED_REVIEWS = [
    ("Alice S.", 5, "Absolutely stunning! The quality is incredible."),
    ("Bob G.", 4, "Very durable and looks great."),
    ("Diana M.", 3, "It's okay, but the packaging was a bit thin."),
]

seed_items = [signin("seller", "seller", "seller123", "sellerToken", "sellerId"),
              signin("admin", "admin", "admin123", "adminToken", "adminId"),
              signin("buyer", "testuser", "user123", "buyerToken", "buyerId")]
for i, p in enumerate(SEED_PRODUCTS, 1):
    src, alt = p["photo"]
    seed_items.extend(photo_upload(f"Photo {i}", "sellerToken", "LISTING", f"seedPhoto{i}", src=src))
    body = {k: v for k, v in p.items() if k != "photo"}
    body.update(sellerId="{{sellerId}}", isHandmade=True, lowStockThreshold=5,
                images=[{"mediaId": "{{seedPhoto" + str(i) + "Id}}", "alt": alt}])
    seed_items.append(req(f"Create product {i}: {p['name']}", "POST", f"{PRODUCTS}/api/products", token="sellerToken",
        body=body, tests=f"""{status(201)}
pm.collectionVariables.set("seedProduct{i}", pm.response.json().id);"""))
    seed_items.append(req(f"Approve product {i}", "PUT", f"{PRODUCTS}/api/products/admin/{{{{seedProduct{i}}}}}/status",
        token="adminToken", body={"status": "APPROVED"}, tests=status(200)))
for j, (user, rating, comment) in enumerate(SEED_REVIEWS):
    # one buyer reviews each product once (one review per user and product, PLAN 1.7)
    pid = "{{seedProduct" + str(1 + j % len(SEED_PRODUCTS)) + "}}"
    seed_items.append(req(f"Review by {user}", "POST", f"{PRODUCTS}/api/reviews", token="buyerToken",
        body={"productId": pid, "userId": "{{buyerId}}", "username": user, "rating": rating,
              "comment": comment}, tests=status(201)))

seed = collection(
    "Wovely Seed Data",
    "Populates a fresh stack with demo products and reviews. Not part of the test run. "
    "Generated by scripts/postman/build_collection.py.",
    seed_items,
    "6f1e0a52-3c1b-4d47-9a8e-0b7a1c2d3e02",
)
seed["variable"] += [{"key": f"seedProduct{i}", "value": ""} for i in range(1, len(SEED_PRODUCTS) + 1)]

ENVS = {
    "local": ("http://localhost:8081", "http://localhost:8082", "http://localhost:8083", "http://localhost:8090",
              "http://localhost:4200", "http://localhost:8084", "http://localhost:8085", "http://localhost:8086",
              "http://localhost:8025", "http://localhost:8087"),
    "docker": ("http://wovely-backend:8081", "http://products:8082", "http://inventory:8083", "http://gateway:8090",
               "http://frontend:80", "http://media:8084", "http://search:8085", "http://notifications:8086",
               "http://mailpit:8025", "http://payments:8087"),
}

def env(name, urls):
    return {
        "id": str(uuid.uuid5(uuid.NAMESPACE_URL, "wovely-env-" + name)),
        "name": f"Wovely – {name}",
        "values": [
            {"key": "baseUrlCore", "value": urls[0], "type": "default", "enabled": True},
            {"key": "baseUrlProducts", "value": urls[1], "type": "default", "enabled": True},
            {"key": "baseUrlInventory", "value": urls[2], "type": "default", "enabled": True},
            {"key": "baseUrlGateway", "value": urls[3], "type": "default", "enabled": True},
            {"key": "baseUrlWeb", "value": urls[4], "type": "default", "enabled": True},
            {"key": "baseUrlMedia", "value": urls[5], "type": "default", "enabled": True},
            {"key": "baseUrlSearch", "value": urls[6], "type": "default", "enabled": True},
            {"key": "baseUrlNotifications", "value": urls[7], "type": "default", "enabled": True},
            {"key": "baseUrlMailpit", "value": urls[8], "type": "default", "enabled": True},
            {"key": "baseUrlPayments", "value": urls[9], "type": "default", "enabled": True},
        ],
        "_postman_variable_scope": "environment",
    }

os.makedirs(OUT_DIR, exist_ok=True)
def dump(obj, fname):
    with open(os.path.join(OUT_DIR, fname), "w", encoding="utf-8") as f:
        json.dump(obj, f, indent=2, ensure_ascii=False)
        f.write("\n")

dump(main, "Wovely.postman_collection.json")
dump(seed, "Wovely.seed.postman_collection.json")
for n, u in ENVS.items():
    dump(env(n, u), f"{n}.postman_environment.json")

count = sum(len(f["item"]) for f in main["item"])
print(f"main collection: {len(main['item'])} folders, {count} requests; seed: {len(seed_items)} requests")
