import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { randomBytes } from 'node:crypto';
import { expect, Page, test } from '@playwright/test';
import { mainScreens, mockShop, seedCart, signIn } from './visual-fixtures';

/**
 * PLAN.md 11.3 — every screen runs under the production Content-Security-Policy without a single violation.
 * The headers come from security-headers.conf, the file nginx includes, so this spec and the server cannot drift.
 * The dev server sends no CSP, so the shell page is fetched through Playwright and served with nginx's headers and
 * a fresh nonce in place of the placeholder, the way nginx's sub_filter does it.
 */
interface Violation { directive: string; blocked: string; sample: string }

function nginxHeaders(nonce: string): Record<string, string> {
  const conf = readFileSync(join(test.info().config.rootDir, '..', 'security-headers.conf'), 'utf8');
  const headers: Record<string, string> = {};
  for (const [, name, quoted, bare] of conf.matchAll(/^add_header\s+(\S+)\s+(?:"([^"]*)"|(\S+))\s+always;/gm)) {
    const value = (quoted ?? bare).replaceAll('$request_id', nonce);
    if (!value.startsWith('$')) headers[name] = value; // $hsts: only over TLS
  }
  return headers;
}

async function underProductionPolicy(page: Page): Promise<{ nonce: string; violations: () => Promise<Violation[]> }> {
  const nonce = randomBytes(16).toString('hex');
  await page.addInitScript(() => {
    const seen: Violation[] = [];
    (window as unknown as { __csp: Violation[] }).__csp = seen;
    document.addEventListener('securitypolicyviolation', (e) =>
      seen.push({ directive: e.effectiveDirective, blocked: e.blockedURI, sample: e.sample }));
  });
  await page.route((url) => !url.pathname.startsWith('/api/'), async (route) => {
    if (route.request().resourceType() !== 'document') return route.fallback();
    const response = await route.fetch();
    const body = (await response.text()).replaceAll('__CSP_NONCE__', nonce);
    return route.fulfill({ response, body, headers: { ...response.headers(), ...nginxHeaders(nonce) } });
  });
  return { nonce, violations: () => page.evaluate(() => (window as unknown as { __csp: Violation[] }).__csp) };
}

test('the policy is strict where it matters', () => {
  const csp = nginxHeaders('n')['Content-Security-Policy'];
  const directives = Object.fromEntries(csp.split(';').map((d) => d.trim().split(/\s+/)).map(([k, ...v]) => [k, v]));
  expect(directives['default-src']).toEqual(["'self'"]);
  expect(directives['script-src']).toEqual(["'self'"]);
  expect(directives['style-src']).toEqual(["'self'", "'nonce-n'"]);
  expect(directives['connect-src']).toEqual(["'self'"]);
  // PLAN.md 7.2: photos only from our own origin (blob: = upload previews)
  expect(directives['img-src']).toEqual(["'self'", 'data:', 'blob:']);
  expect(directives['object-src']).toEqual(["'none'"]);
  expect(directives['frame-ancestors']).toEqual(["'none'"]);
  expect(directives['base-uri']).toEqual(["'self'"]);
  expect(csp).not.toMatch(/unsafe-eval|'unsafe-inline'.*script|\*/);
});

for (const [name, url, persona] of mainScreens) {
  test(`${name} runs under the CSP without violations`, async ({ page }) => {
    const { nonce, violations } = await underProductionPolicy(page);
    await signIn(page, persona);
    await seedCart(page, 'buyer-1');
    await mockShop(page);

    await page.goto(url);
    await page.waitForLoadState('networkidle');

    expect(await violations()).toEqual([]);
    // Angular put the nonce on every component stylesheet it inserted, and the app actually rendered.
    // (Browsers hide nonces from getAttribute; the .nonce property still has it.)
    const styleNonces = await page.locator('style').evaluateAll((els) => els.map((el) => (el as HTMLElement).nonce));
    expect(styleNonces.length).toBeGreaterThan(0);
    expect(new Set(styleNonces)).toEqual(new Set([nonce]));
    await expect(page.locator('main')).toBeVisible();
  });
}

test('injected inline script and style are refused', async ({ page }) => {
  const { violations } = await underProductionPolicy(page);
  await mockShop(page);
  await page.goto('/products');
  await page.waitForLoadState('networkidle');

  await page.evaluate(() => {
    const script = document.createElement('script');
    script.textContent = 'window.__pwned = true';
    document.body.append(script);
    const style = document.createElement('style');
    style.textContent = 'body { display: none }';
    document.head.append(style);
  });

  expect(await page.evaluate(() => (window as unknown as { __pwned?: boolean }).__pwned)).toBeUndefined();
  await expect(page.locator('main')).toBeVisible();
  await expect.poll(async () => (await violations()).map((v) => v.directive).sort()).toEqual(['script-src-elem', 'style-src-elem']);
});
