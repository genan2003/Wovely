import AxeBuilder from '@axe-core/playwright';
import { expect, test } from '@playwright/test';
import { restoreSession, updateSession } from './session';
import { mockShop, seedCart } from './visual-fixtures';

/** PLAN.md 9.1 — confirm the address, forgot / reset password, with the backend mocked. */
const unverified = { id: 'buyer-1', username: 'mara', email: 'mara@wovely.test', roles: ['ROLE_USER'], accessToken: 'e2e', emailVerified: false };

test('an unconfirmed buyer is asked to confirm and cannot check out yet', async ({ page }) => {
  await restoreSession(page, unverified);
  await seedCart(page, 'buyer-1');
  await mockShop(page);
  let resent = 0;
  await page.route('**/api/user/me/verification-email', (route) => {
    resent++;
    return route.fulfill({ status: 202, json: { message: 'We have sent you a new link' } });
  });
  await page.goto('/cart');

  const banner = page.getByRole('complementary').filter({ hasText: 'Confirm mara@wovely.test' });
  await expect(banner).toBeVisible();
  await expect(page.getByRole('button', { name: /Checkout for this Shop/ }).first()).toBeDisabled();
  await expect(page.getByText('Confirm your email address to check out').first()).toBeVisible();

  await banner.getByRole('button', { name: 'Send the link again' }).click();
  await expect(page.getByText('We sent a new link to mara@wovely.test')).toBeVisible();
  await expect(banner.getByRole('button', { name: 'Link sent' })).toBeDisabled();
  expect(resent).toBe(1);

  const { violations } = await new AxeBuilder({ page }).include('app-verify-email-banner').withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze();
  expect(violations.map((v) => v.id)).toEqual([]);
});

test('the emailed link confirms the address and the banner goes away', async ({ page }) => {
  await restoreSession(page, unverified);
  await mockShop(page);
  let token = '';
  await page.route('**/api/auth/verify-email', (route) => {
    token = route.request().postDataJSON().token;
    updateSession(page, { emailVerified: true }); // what the server's next refresh says
    return route.fulfill({ json: { message: 'ok', emailVerified: true, email: 'mara@wovely.test' } });
  });
  await page.goto('/verify-email?token=abc123');

  await expect(page.getByRole('heading', { name: 'Your email address is confirmed' })).toBeVisible();
  expect(token).toBe('abc123');
  await expect(page.getByRole('complementary').filter({ hasText: 'Confirm mara' })).toHaveCount(0);
});

test('an expired link says so and how to get a new one', async ({ page }) => {
  await mockShop(page);
  await page.route('**/api/auth/verify-email', (route) =>
    route.fulfill({ status: 400, json: { message: 'This link is invalid or has expired. Ask for a new one.' } }));
  await page.goto('/verify-email?token=old');
  await expect(page.locator('.auth').getByRole('alert')).toContainText('invalid or has expired');
});

test('forgot password answers the same way for any address', async ({ page }) => {
  await mockShop(page);
  const asked: string[] = [];
  await page.route('**/api/auth/forgot-password', (route) => {
    asked.push(route.request().postDataJSON().email);
    return route.fulfill({ status: 202, json: { message: 'x' } });
  });
  await page.goto('/login');
  await page.getByRole('link', { name: 'Forgot your password?' }).click();
  await expect(page).toHaveURL(/\/forgot-password$/);
  await page.getByLabel('Email address').fill('mara@wovely.test');
  await page.getByRole('button', { name: 'Email me a link' }).click();
  await expect(page.locator('.auth').getByRole('status')).toContainText('If an account uses mara@wovely.test');
  expect(asked).toEqual(['mara@wovely.test']);
});

test('a reset link sets a new password, checking both entries first', async ({ page }) => {
  await mockShop(page);
  let body: unknown;
  await page.route('**/api/auth/reset-password', (route) => {
    body = route.request().postDataJSON();
    return route.fulfill({ json: { message: 'ok' } });
  });
  await page.goto('/reset-password?token=r-1');
  await page.getByLabel('New password').fill('secret123');
  await page.getByLabel('Type it again').fill('secret12');
  await page.getByRole('button', { name: 'Save the new password' }).click();
  await expect(page.getByText('The passwords don’t match.')).toBeVisible();
  expect(body).toBeUndefined();

  await page.getByLabel('Type it again').fill('secret123');
  await page.getByRole('button', { name: 'Save the new password' }).click();
  await expect(page.locator('.auth').getByRole('status')).toContainText('Your password is changed');
  expect(body).toEqual({ token: 'r-1', password: 'secret123' });
  await page.locator('.auth').getByRole('link', { name: 'Log in' }).click();
  await expect(page).toHaveURL(/\/login/);
});
