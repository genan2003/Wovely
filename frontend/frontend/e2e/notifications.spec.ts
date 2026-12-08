import AxeBuilder from '@axe-core/playwright';
import { expect, test } from '@playwright/test';
import { inbox, mockShop, signIn, sse } from './visual-fixtures';

/** PLAN.md 8.3 — the bell, the inbox and the settings, with the stream mocked. */
test('a live notification rings the bell and opens where it points', async ({ page }) => {
  await signIn(page, 'buyer');
  await mockShop(page);
  const live = { id: 'n-9', type: 'RETURN_UPDATE', title: 'Your return for order ORD-1001 was refunded', body: 'The money is back in your wallet.', link: '/cart?tab=shipped', read: false, createdAt: new Date().toISOString() };
  let streamHeaders: Record<string, string> = {};
  await page.route('**/api/notifications/stream', (route) => {
    streamHeaders = route.request().headers();
    return sse(route, [{ event: 'notification', data: live }, { event: 'unread', data: { count: 2 } }]);
  });
  const reads: string[] = [];
  await page.route('**/api/notifications/*/read', (route) => {
    reads.push(new URL(route.request().url()).pathname);
    return route.fulfill({ status: 204 });
  });
  await page.goto('/products');

  const bell = page.getByRole('button', { name: 'Notifications, 2 unread' });
  await expect(bell).toBeVisible();
  expect(streamHeaders['authorization']).toBe('Bearer e2e'); // the token goes in a header, never in the URL
  await expect(page.locator('[aria-live="polite"]').filter({ hasText: 'New notification' })).toContainText(live.title);

  await bell.click();
  const panel = page.getByRole('region', { name: 'Latest notifications' });
  await expect(panel.getByRole('button')).toContainText([live.title, inbox[0].title, inbox[1].title]);
  const { violations } = await new AxeBuilder({ page }).include('#bell-panel').withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze();
  expect(violations.map((v) => v.id)).toEqual([]);

  await panel.getByRole('button', { name: new RegExp(live.title) }).click();
  await expect(page).toHaveURL(/\/cart\?tab=shipped/);
  expect(reads).toEqual(['/api/notifications/n-9/read']);
  await expect(page.getByRole('button', { name: 'Notifications, 1 unread' })).toBeVisible();
});

test('Escape closes the panel and puts focus back on the bell', async ({ page }) => {
  await signIn(page, 'buyer');
  await mockShop(page);
  await page.goto('/products');
  const bell = page.getByRole('button', { name: /^Notifications/ });
  await bell.click();
  await expect(page.getByRole('region', { name: 'Latest notifications' })).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(page.getByRole('region', { name: 'Latest notifications' })).toHaveCount(0);
  await expect(bell).toBeFocused();
});

test('the inbox groups by day and marks everything read', async ({ page }) => {
  await signIn(page, 'seller');
  await mockShop(page);
  await page.route('**/api/notifications/read-all', (route) => route.fulfill({ json: { updated: 1 } }));
  await page.goto('/notifications');

  await expect(page.getByRole('heading', { level: 1, name: 'Notifications' })).toBeVisible();
  await expect(page.getByRole('heading', { level: 2, name: 'Today' })).toBeVisible();
  await expect(page.locator('.note--unread')).toHaveCount(1);
  await page.getByRole('button', { name: 'Mark all as read' }).click();
  await expect(page.locator('.note--unread')).toHaveCount(0);
  await expect(page.getByText('All notifications marked as read')).toBeVisible();
});

test('notification settings save the channels and the language', async ({ page }) => {
  await signIn(page, 'seller');
  await mockShop(page);
  let saved: unknown;
  await page.route('**/api/notifications/preferences', (route) => {
    if (route.request().method() === 'PUT') {
      saved = route.request().postDataJSON();
      return route.fulfill({ json: { ...(saved as object), lockedEmail: ['ACCOUNT'] } });
    }
    return route.fallback();
  });
  await page.goto('/settings#notifications');

  const orderEmail = page.getByRole('checkbox', { name: 'Orders by email' });
  await expect(orderEmail).toBeChecked();
  await expect(page.getByRole('checkbox', { name: 'Account notices by email' })).toBeDisabled();
  await orderEmail.uncheck();
  await page.getByLabel('Email and notification language').selectOption('ro');
  await page.getByRole('button', { name: 'Save notification settings' }).click();

  await expect(page.getByText('Notification settings saved')).toBeVisible();
  expect(saved).toMatchObject({ language: 'ro', channels: { ORDER_UPDATE: ['IN_APP'], ACCOUNT: ['IN_APP', 'EMAIL'] } });
});
