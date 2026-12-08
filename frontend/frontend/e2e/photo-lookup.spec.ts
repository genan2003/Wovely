import AxeBuilder from '@axe-core/playwright';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test } from '@playwright/test';
import { inventoryItems, mockShop, photo, signIn } from './visual-fixtures';

/** Story 2 / PLAN.md 7.3 — recording a sale at a craft fair: find the item by snapping a photo of it. */
const JPEG = readFileSync(join(__dirname, '..', '..', '..', 'postman', 'fixtures', 'seed-basket.jpg'));

test('a seller finds their listing by photo and adds it to the sale', async ({ page }) => {
  await signIn(page, 'seller');
  await mockShop(page);
  const listing = inventoryItems[0];
  let purpose = '';
  let lookedUpWith = '';
  await page.route(/\/api\/media\/uploads$/, (route) => {
    purpose = route.request().postDataJSON().purpose;
    return route.fulfill({ status: 201, json: {
      id: 'm-q', method: 'PUT', headers: { 'Content-Type': 'image/jpeg' },
      uploadUrl: '/wovely-media/incoming/m-q?X-Amz-Signature=abc', urlExpiresAt: '2026-12-08T10:15:00Z', confirmBy: '2026-12-08T11:00:00Z',
    } });
  });
  await page.route(/\/wovely-media\/incoming\/m-q/, (route) => route.fulfill({ status: 200, body: '' }));
  await page.route(/\/api\/media\/m-q\/confirm$/, (route) =>
    route.fulfill({ json: { id: 'm-q', status: 'READY', width: 960, height: 720, urls: photo('m-q', '').urls } }));
  await page.route(/\/api\/search\/photo-lookup$/, (route) => {
    lookedUpWith = route.request().postDataJSON().mediaId;
    return route.fulfill({ json: { method: 'EMBEDDING', matches: [
      { productId: listing.productId, name: listing.productName, price: listing.price, priceCents: Math.round(listing.price * 100),
        images: [photo(listing.productId, 'Cover')], stockQuantity: 4, status: 'APPROVED', similarity: 0.97 },
    ] } });
  });

  await page.goto('/seller/manual-order');
  await expect(page.getByRole('button', { name: new RegExp(listing.productName) }).first()).toBeVisible();

  // by name first: the list narrows as the seller types
  await page.getByLabel('Find by name').fill(listing.productName.slice(0, 5));
  await page.getByLabel('Find by name').fill('');

  await page.locator('#find-by-photo').setInputFiles({ name: 'snap.jpg', mimeType: 'image/jpeg', buffer: JPEG });
  const panel = page.locator('.lookup');
  await expect(panel.getByRole('status')).toHaveText(/1 listing looks like it/);
  expect(purpose).toBe('LOOKUP');
  expect(lookedUpWith).toBe('m-q');
  await expect(panel.getByText('97% alike')).toBeVisible();

  const { violations } = await new AxeBuilder({ page }).include('.lookup').withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze();
  expect(violations.map((v) => v.id)).toEqual([]);

  await panel.getByRole('button', { name: 'Add to sale' }).click();
  await expect(panel.getByRole('button', { name: 'In the sale' })).toBeDisabled();
  await expect(page.locator('.cart-summary-pill')).toContainText('1 items');
});

test('when photo search is resting the seller is pointed to the name search', async ({ page }) => {
  await signIn(page, 'seller');
  await mockShop(page);
  await page.route(/\/api\/media\/uploads$/, (route) => route.fulfill({ status: 201, json: {
    id: 'm-q', method: 'PUT', headers: { 'Content-Type': 'image/jpeg' }, uploadUrl: '/wovely-media/incoming/m-q?s=1',
    urlExpiresAt: '2026-12-08T10:15:00Z', confirmBy: '2026-12-08T11:00:00Z' } }));
  await page.route(/\/wovely-media\/incoming\/m-q/, (route) => route.fulfill({ status: 200, body: '' }));
  await page.route(/\/api\/media\/m-q\/confirm$/, (route) =>
    route.fulfill({ json: { id: 'm-q', status: 'READY', width: 960, height: 720, urls: photo('m-q', '').urls } }));
  await page.route(/\/api\/search\/photo-lookup$/, (route) => route.fulfill({ status: 503, json: { message: 'Photo search is temporarily unavailable' } }));

  await page.goto('/seller/manual-order');
  await page.locator('#find-by-photo').setInputFiles({ name: 'snap.jpg', mimeType: 'image/jpeg', buffer: JPEG });
  await expect(page.locator('.lookup').getByRole('status')).toHaveText(/Find the item by name meanwhile/);
  await page.getByRole('button', { name: 'Clear' }).click();
  await expect(page.locator('.lookup')).toHaveCount(0);
});
