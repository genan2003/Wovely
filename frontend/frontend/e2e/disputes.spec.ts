import { expect, test } from '@playwright/test';
import { disputeFor, disputeOrders, mockShop, orders, photo, signIn } from './visual-fixtures';

/** PLAN.md 9.2 — from the order list to the decision, through the screens each role uses. */
test('a buyer finds the way from the order to the form and reports a problem', async ({ page }) => {
  await signIn(page, 'buyer');
  await mockShop(page);
  await page.route(/\/api\/orders\/buyer\//, (route) => route.fulfill({ json: [disputeOrders[3], disputeOrders[2], { ...orders[1], dispute: { ...disputeOrders[3].dispute, canOpen: false, reasons: [], openableFrom: '2026-12-18T10:00:00Z' } }] }));
  let sent: unknown;
  await page.route(/\/api\/orders\/d-new\/dispute$/, (route) => {
    if (route.request().method() !== 'POST') {
      return sent ? route.fulfill({ json: disputeFor('d-open', 'BUYER') }) : route.fulfill({ status: 404, json: { message: 'This order has no dispute' } });
    }
    sent = route.request().postDataJSON();
    return route.fulfill({ status: 201, json: disputeFor('d-open', 'BUYER') });
  });

  await page.goto('/cart?tab=shipped');
  await expect(page.getByText('You can report a missing parcel from 18 Dec')).toBeVisible();
  await page.goto('/cart?tab=history');
  await expect(page.getByRole('link', { name: /See the decision/ })).toBeVisible(); // a COMPLETED order
  await page.getByRole('link', { name: 'Report a problem (order WV-303)' }).click();

  await page.getByRole('button', { name: 'Report the problem' }).click();
  await expect(page.getByText('Choose what is wrong.')).toBeVisible();
  await page.getByRole('radio', { name: /not as described/ }).check();
  await page.getByLabel('Describe the problem').fill('Smaller than described');
  await page.getByRole('button', { name: 'Report the problem' }).click();
  await expect(page.getByRole('heading', { name: 'Waiting for Ana Pop' })).toBeVisible();
  expect(sent).toEqual({ reason: 'NOT_AS_DESCRIBED', text: 'Smaller than described', photos: [] });
});

test('a seller contests with a photo', async ({ page }) => {
  await signIn(page, 'seller');
  await mockShop(page);
  await page.route(/\/api\/media\/uploads$/, (route) => route.fulfill({ status: 201, json: { id: 'e-9', uploadUrl: '/storage/e-9', method: 'PUT', headers: {}, urlExpiresAt: '', confirmBy: '' } }));
  await page.route(/\/storage\//, (route) => route.fulfill({ status: 200, body: '' }));
  await page.route(/\/api\/media\/e-9\/confirm$/, (route) => route.fulfill({ json: { id: 'e-9', purpose: 'DISPUTE', status: 'READY', ...photo('e-9', '') } }));
  let sent: unknown;
  await page.route(/\/dispute\/response$/, (route) => {
    sent = route.request().postDataJSON();
    return route.fulfill({ json: disputeFor('d-review', 'SELLER') });
  });

  await page.goto('/orders/d-open/dispute');
  await page.getByLabel('Your answer').fill('The size is in the listing');
  await page.getByText('Add photos').click();
  await page.locator('input[type=file]').setInputFiles({ name: 'label.jpg', mimeType: 'image/jpeg', buffer: Buffer.from('photo') });
  await page.getByLabel('Describe this photo').fill('The label');
  await page.getByRole('button', { name: 'Contest', exact: true }).click();
  await expect(page.getByText('Contested. Wovely decides now.')).toBeVisible();
  expect(sent).toEqual({ action: 'CONTEST', text: 'The size is in the listing', photos: [{ mediaId: 'e-9', alt: 'The label' }] });
});

test('an admin goes from the queue to a split that is confirmed with both amounts', async ({ page }) => {
  await signIn(page, 'admin');
  await mockShop(page);
  let sent: unknown;
  await page.route(/\/api\/admin\/disputes\/d-review\/decision$/, (route) => {
    sent = route.request().postDataJSON();
    return route.fulfill({ json: disputeFor('d-split', 'ADMIN') });
  });
  await page.route(/\/api\/orders\/d-review\/dispute$/, (route) => route.fulfill({ json: disputeFor(sent ? 'd-split' : 'd-review', 'ADMIN') }));

  await page.goto('/admin');
  await page.getByRole('button', { name: 'Disputes (1) waiting for a decision' }).click();
  await page.getByRole('link', { name: 'Order WV-301' }).click();
  await page.getByRole('radio', { name: 'Split it' }).check();
  await page.getByLabel('For the buyer, in RON').fill('12.50');
  await expect(page.getByText('The seller gets 32.50 RON.')).toBeVisible();
  await page.getByLabel('Explain it to both sides').fill('The handle was damaged');
  await page.getByRole('button', { name: 'Decide' }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toContainText('Mara Ionescu gets 12.50 RON back and Ana Pop is paid 32.50 RON. This is final.');
  await dialog.getByRole('button', { name: 'Decide' }).click();
  await expect(page.getByRole('heading', { name: 'Wovely’s decision' })).toBeVisible();
  expect(sent).toEqual({ outcome: 'SPLIT', refundAmount: 12.5, explanation: 'The handle was damaged' });
});

test('an evidence photo opens large and closes with Esc', async ({ page }) => {
  await signIn(page, 'buyer');
  await mockShop(page);
  await page.goto('/orders/d-split/dispute');
  await page.getByRole('button', { name: 'Enlarge photo 2 of 2: The loose handle' }).click();
  await expect(page.getByRole('dialog').getByRole('img', { name: 'The loose handle' })).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(page.getByRole('dialog')).toBeHidden();
});
