import AxeBuilder from '@axe-core/playwright';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, Page, Request, test } from '@playwright/test';
import { catalog, inventoryItems, mockShop, photo, signIn } from './visual-fixtures';

/** PLAN.md 7.2 — photos are uploaded straight to storage, described, ordered and shown in a gallery. */
const JPEG = readFileSync(join(__dirname, '..', '..', '..', 'postman', 'fixtures', 'photo-gps.jpg'));

async function axe(page: Page, include: string) {
  const { violations } = await new AxeBuilder({ page }).include(include).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze();
  expect(violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(' | ')}`)).toEqual([]);
}

/** The media API and the store, as the browser sees them. */
async function mockMedia(page: Page) {
  const puts: Request[] = [];
  await page.route(/\/api\/media\/uploads$/, (route) => {
    const { purpose, contentType, sizeBytes } = route.request().postDataJSON();
    expect({ purpose, contentType, sizeBytes }).toEqual({ purpose: 'LISTING', contentType: 'image/jpeg', sizeBytes: JPEG.length });
    return route.fulfill({
      status: 201,
      json: {
        id: 'm-new', method: 'PUT', headers: { 'Content-Type': 'image/jpeg' },
        uploadUrl: '/wovely-media/incoming/m-new?X-Amz-Signature=abc', urlExpiresAt: '2026-11-16T10:15:00Z', confirmBy: '2026-11-16T11:00:00Z',
      },
    });
  });
  await page.route(/\/wovely-media\/incoming\/m-new/, (route) => {
    puts.push(route.request());
    return route.fulfill({ status: 200, body: '' });
  });
  await page.route(/\/api\/media\/m-new\/confirm$/, (route) =>
    route.fulfill({ json: { id: 'm-new', status: 'READY', width: 480, height: 640, urls: photo('m-new', '').urls } }));
  return puts;
}

test('a seller adds a described photo to a listing; the file goes straight to storage', async ({ page }) => {
  await signIn(page, 'seller');
  await mockShop(page);
  const puts = await mockMedia(page);
  const listing = inventoryItems[0];
  const sent: Record<string, unknown>[] = [];
  await page.route(new RegExp(`/api/products/seller/s-1/product/${listing.productId}$`), (route) => {
    if (route.request().method() === 'PUT') sent.push(route.request().postDataJSON());
    return route.fulfill({ json: { ...listing, status: 'PENDING' } });
  });

  await page.goto('/seller/inventory');
  await page.locator('.inventory-card').filter({ hasText: listing.productName })
    .getByRole('button', { name: `Edit ${listing.productName}` }).click();
  await page.locator('input[type=file]').setInputFiles({ name: 'basket.jpg', mimeType: 'image/jpeg', buffer: JPEG });

  const description = page.getByLabel('Describe this photo');
  await expect(description).toBeVisible();
  await expect(page.getByText('basket.jpg uploaded. Add a description.')).toBeAttached();

  // the PUT carries the file, its type, and no session token
  expect(puts).toHaveLength(1);
  expect(puts[0].method()).toBe('PUT');
  expect(puts[0].headers()['content-type']).toBe('image/jpeg');
  expect(puts[0].headers()['authorization']).toBeUndefined();
  expect(puts[0].postDataBuffer()?.length).toBe(JPEG.length);

  // a photo without a description can't be saved
  await page.getByRole('button', { name: /Save Changes/ }).click();
  await expect(page.getByText('Describe each photo for people who can’t see it.').first()).toBeVisible();
  await expect(description).toHaveAttribute('aria-invalid', 'true');
  expect(sent).toHaveLength(0);
  await axe(page, '.modal-content');

  await description.fill('Willow basket by the window');
  await page.getByRole('button', { name: /Save Changes/ }).click();
  await expect(page.getByText(/Changes saved/)).toBeVisible();

  expect(sent).toHaveLength(1);
  expect(sent[0]['images']).toEqual([{ mediaId: 'm-new', alt: 'Willow basket by the window' }]);
  expect(sent[0]).not.toHaveProperty('imageUrl');
});

test('a refused photo explains why and nothing is kept', async ({ page }) => {
  await signIn(page, 'seller');
  await mockShop(page);
  await mockMedia(page);
  await page.route(/\/api\/media\/m-new\/confirm$/, (route) =>
    route.fulfill({ status: 422, json: { message: 'The image is too small (32×200); at least 64 px a side' } }));

  await page.goto('/seller/inventory');
  await page.getByRole('button', { name: `Edit ${inventoryItems[0].productName}` }).click();
  await page.locator('input[type=file]').setInputFiles({ name: 'basket.jpg', mimeType: 'image/jpeg', buffer: JPEG });

  await expect(page.getByRole('alert').filter({ hasText: 'at least 64 px a side' })).toBeVisible();
  await expect(page.getByLabel('Describe this photo')).toHaveCount(0);
});

test('photos are ordered with buttons and the cover moves with them', async ({ page }) => {
  await signIn(page, 'seller');
  await mockShop(page);
  const listing = { ...inventoryItems[0], images: [photo('m-a', 'Front'), photo('m-b', 'Handle')] };
  await page.route(/\/api\/products\/seller\/[^/]+$/, (route) =>
    route.fulfill({ json: { items: [listing, ...inventoryItems.slice(1)], totalItems: 6, lowStockCount: 1, outOfStockCount: 1 } }));

  await page.goto('/seller/inventory');
  await page.getByRole('button', { name: `Edit ${listing.productName}` }).click();
  const tiles = page.locator('li.tile');
  await expect(tiles.first()).toContainText('Cover');
  await expect(tiles.first().getByLabel('Describe this photo')).toHaveValue('Front');

  await page.getByRole('button', { name: 'Move photo 2 earlier' }).click();

  await expect(tiles.first().getByLabel('Describe this photo')).toHaveValue('Handle');
  await expect(tiles.first()).toContainText('Cover');
  await expect(page.getByText('Photo moved to position 1 of 2, now the cover.')).toBeAttached();
});

test('the product page shows every photo and zooms in', async ({ page }) => {
  await mockShop(page);
  await page.goto('/products/p-1');

  const main = page.getByRole('button', { name: /^Enlarge photo/ });
  await expect(main).toHaveAccessibleName('Enlarge photo: Woven willow basket on a linen cloth');
  await page.getByRole('button', { name: 'Photo 2 of 2: The basket handle, close up' }).click();
  await expect(main).toHaveAccessibleName('Enlarge photo: The basket handle, close up');
  await expect(main.locator('img')).toHaveAttribute('srcset', '/img/c/m-p1b 640w, /img/f/m-p1b 1600w');

  await main.click();
  const zoom = page.getByRole('dialog', { name: 'Photo 2 of 2' });
  await expect(zoom).toBeVisible();
  await expect(zoom.locator('img')).toHaveAttribute('src', '/img/f/m-p1b');
  await axe(page, 'dialog');
  await page.keyboard.press('ArrowRight');
  await expect(page.getByRole('dialog', { name: 'Photo 1 of 2' })).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(page.getByRole('dialog')).toBeHidden();
  await expect(main).toBeFocused(); // the native dialog hands focus back
});

test('the catalog loads the cover rendition that fits the card', async ({ page }) => {
  await mockShop(page);
  await page.goto('/products');
  const cover = page.locator('.product-card').filter({ hasText: catalog[1].name }).locator('img').first();
  await expect(cover).toHaveAttribute('srcset', `/img/c/m-${catalog[1].id} 640w, /img/f/m-${catalog[1].id} 1600w`);
});
