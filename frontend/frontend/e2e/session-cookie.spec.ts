import { expect, Page, Request, test } from '@playwright/test';
import { mockShop } from './visual-fixtures';

/**
 * PLAN.md 11.2 — the refresh token is an HttpOnly cookie. Sign-in and refresh are answered here with the same
 * Set-Cookie headers the core service sends, so the browser applies the real cookie rules.
 */
const user = { id: 'buyer-1', username: 'mara', email: 'm@w.ro', roles: ['ROLE_USER'], tokenType: 'Bearer', expiresInMs: 900000 };

const sessionCookies = (refresh: string, csrf: string, maxAge = 604800) => [
  `wovely_refresh=${refresh}; Path=/api/auth; Max-Age=${maxAge}; Secure; HttpOnly; SameSite=Strict`,
  `XSRF-TOKEN=${csrf}; Path=/; Max-Age=${maxAge}; Secure; SameSite=Strict`,
];

/** Playwright joins several Set-Cookie headers with newlines. */
const setCookie = (cookies: string[]) => ({ 'set-cookie': cookies.join('\n') });

async function mockAuth(page: Page) {
  const refreshes: Request[] = [];
  let generation = 1;
  await page.route(/\/api\/auth\/signin$/, (route) =>
    route.fulfill({ json: { ...user, accessToken: 'jwt-1' }, headers: setCookie(sessionCookies('rt-secret-1', 'c-1')) }));
  await page.route(/\/api\/auth\/refresh$/, (route) => {
    refreshes.push(route.request());
    const cookie = route.request().headers()['cookie'] ?? '';
    const csrf = route.request().headers()['x-xsrf-token'];
    if (!cookie.includes(`wovely_refresh=rt-secret-${generation}`) || csrf !== `c-${generation}`) {
      return route.fulfill({ status: 401, json: { message: 'Invalid refresh token' }, headers: setCookie(sessionCookies('', '', 0)) });
    }
    generation++;
    return route.fulfill({
      json: { ...user, accessToken: `jwt-${generation}` },
      headers: setCookie(sessionCookies(`rt-secret-${generation}`, `c-${generation}`)),
    });
  });
  await page.route(/\/api\/auth\/signout$/, (route) =>
    route.fulfill({ json: { message: 'Signed out' }, headers: setCookie(sessionCookies('', '', 0)) }));
  return refreshes;
}

async function logIn(page: Page) {
  await page.goto('/login');
  await page.getByLabel('Username').fill('mara');
  await page.getByLabel('Password').fill('secret1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await expect(page.getByRole('button', { name: /mara/ })).toBeVisible();
}

const webStorage = (page: Page) =>
  page.evaluate(() => JSON.stringify({ session: { ...sessionStorage }, local: { ...localStorage } }));

test('the refresh token is out of reach of scripts and never stored by the app', async ({ page, context }) => {
  await mockShop(page);
  await mockAuth(page);
  await logIn(page);

  const cookies = await context.cookies();
  expect(cookies.find((c) => c.name === 'wovely_refresh')).toMatchObject({
    value: 'rt-secret-1', httpOnly: true, secure: true, sameSite: 'Strict', path: '/api/auth',
  });
  expect(cookies.find((c) => c.name === 'XSRF-TOKEN')).toMatchObject({ httpOnly: false, path: '/' });

  const visible = await page.evaluate(() => document.cookie);
  expect(visible).toContain('XSRF-TOKEN=c-1');
  expect(visible).not.toContain('wovely_refresh');
  expect(visible).not.toContain('rt-secret');
  const stored = await webStorage(page);
  expect(stored).not.toContain('jwt-1');
  expect(stored).not.toContain('rt-secret');
});

test('a reload keeps the session through the cookie', async ({ page }) => {
  await mockShop(page);
  const refreshes = await mockAuth(page);
  await logIn(page);
  expect(refreshes).toHaveLength(0);

  await page.goto('/settings');

  await expect(page).toHaveURL(/\/settings$/);
  await expect(page.getByRole('button', { name: /mara/ })).toBeVisible();
  expect(refreshes).toHaveLength(1);
  expect(refreshes[0].headers()['x-xsrf-token']).toBe('c-1');
  expect(await page.evaluate(() => document.cookie)).toContain('XSRF-TOKEN=c-2'); // rotated
});

test('logging out clears the cookies, so a reload stays signed out', async ({ page, context }) => {
  await mockShop(page);
  const refreshes = await mockAuth(page);
  await logIn(page);

  await page.getByRole('button', { name: /mara/ }).click();
  await page.getByRole('button', { name: 'Log out' }).click();
  await expect(page.getByText('You’re logged out.')).toBeVisible();
  expect((await context.cookies()).map((c) => c.name)).not.toContain('wovely_refresh');

  await page.goto('/settings');

  await expect(page).toHaveURL(/\/login/);
  expect(refreshes).toHaveLength(0); // no cookie, no pointless refresh call
});

test('a guest never calls refresh on page load', async ({ page }) => {
  await mockShop(page);
  const refreshes = await mockAuth(page);

  await page.goto('/products');
  await expect(page.getByRole('link', { name: 'Log in' })).toBeVisible();
  expect(refreshes).toHaveLength(0);
});
