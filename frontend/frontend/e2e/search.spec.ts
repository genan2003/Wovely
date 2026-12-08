import { expect, test } from '@playwright/test';
import { mockBackend, sampleProducts, searchResult, searchUnavailable } from './fixtures';

/** PLAN.md 8.2 — the catalog searches through the search service: typos, facets, near me, fallback. */
const basket = { ...sampleProducts[0], id: 'p-basket', name: 'Woven Willow Basket', materials: ['willow'], deliveryEmission: 'LOW' };
const jumper = { ...sampleProducts[0], id: 'p-jumper', name: 'Wool Pulover', category: 'Clothing', materials: ['wool'], price: 150, deliveryEmission: 'ZERO' };
const scarf = { ...sampleProducts[0], id: 'p-scarf', name: 'Linen Scarf', category: 'Clothing', materials: ['linen'], price: 60, deliveryEmission: 'STANDARD' };

test('typing suggests listings; a typo still finds them; facets narrow and show as removable labels', async ({ page }) => {
  const seen: URLSearchParams[] = [];
  await mockBackend(page);
  await page.route(/\/api\/search\/suggest/, (route) => route.fulfill({ json: [{ id: 'p-jumper', name: 'Wool Pulover' }] }));
  await page.route(/\/api\/search(\?.*)?$/, (route) => {
    const params = new URL(route.request().url()).searchParams;
    seen.push(params);
    const materials = params.getAll('material');
    const list = [basket, jumper, scarf].filter((p) => !materials.length || p.materials.some((m) => materials.includes(m)));
    const q = params.get('q');
    const hits = q ? list.filter((p) => p.name.toLowerCase().includes('pulover')) : list;
    const body = searchResult(hits);
    // disjunctive counts: the materials facet ignores its own filter
    body.facets.materials = [{ value: 'willow', count: 1 }, { value: 'wool', count: 1 }, { value: 'linen', count: 1 }];
    return route.fulfill({ json: body });
  });

  await page.goto('/products');
  await expect(page.locator('.product-card')).toHaveCount(3);
  await expect(page.getByRole('status').filter({ hasText: '3 pieces' })).toBeVisible();

  const box = page.getByRole('combobox', { name: 'Search the catalog' });
  await box.fill('pulovr');
  await expect(page.getByRole('option', { name: 'Wool Pulover' })).toBeVisible();
  await box.press('Enter');
  await expect(page).toHaveURL(/q=pulovr/);
  await expect(page.locator('.product-card')).toHaveCount(1);
  await expect(page.getByText('1 piece for “pulovr”')).toBeVisible();

  await page.getByRole('button', { name: 'Remove filter: “pulovr”' }).click();
  await expect(page.locator('.product-card')).toHaveCount(3);

  await page.getByRole('checkbox', { name: 'wool' }).check();
  await expect(page).toHaveURL(/material=wool/);
  await expect(page.locator('.product-card')).toHaveCount(1);
  await expect(page.getByRole('checkbox', { name: 'linen' })).toBeVisible(); // other values stay pickable
  await page.getByRole('checkbox', { name: 'linen' }).check();
  await expect(page.locator('.product-card')).toHaveCount(2);
  expect(seen.at(-1)!.getAll('material')).toEqual(['wool', 'linen']);

  await page.getByRole('button', { name: 'Clear all' }).click();
  await expect(page).toHaveURL(/\/products$/);
  await expect(page.locator('.sewn-label')).toHaveCount(0);
});

test('a shared search URL restores the filters, and the suggestion opens the listing', async ({ page }) => {
  await mockBackend(page, { '^/api/products/p-jumper$': { ...jumper, description: 'Hand-knitted.' } });
  await page.route(/\/api\/search\/suggest/, (route) => route.fulfill({ json: [{ id: 'p-jumper', name: 'Wool Pulover' }] }));
  await page.route(/\/api\/search(\?.*)?$/, (route) => route.fulfill({ json: searchResult([jumper]) }));

  await page.goto('/products?q=wool&deliveryEmission=ZERO&handmade=true');
  await expect(page.getByRole('combobox', { name: 'Search the catalog' })).toHaveValue('wool');
  await expect(page.getByRole('radio', { name: /Zero-emission only/ })).toBeChecked();
  await expect(page.getByRole('checkbox', { name: 'Handcrafted only' })).toBeChecked();
  await expect(page.locator('.sewn-label')).toHaveCount(3);

  const box = page.getByRole('combobox', { name: 'Search the catalog' });
  await box.fill('wo');
  await expect(page.getByRole('option', { name: 'Wool Pulover' })).toBeVisible();
  await box.press('ArrowDown');
  await expect(box).toHaveAttribute('aria-activedescendant', 'suggestion-0');
  await box.press('Enter');
  await expect(page).toHaveURL(/\/products\/p-jumper$/);
});

test('near me asks for the location and sorts by distance', async ({ page, context }) => {
  await context.grantPermissions(['geolocation']);
  await context.setGeolocation({ latitude: 45.7983, longitude: 24.1256 });
  const seen: URLSearchParams[] = [];
  await mockBackend(page);
  await page.route(/\/api\/search(\?.*)?$/, (route) => {
    const params = new URL(route.request().url()).searchParams;
    seen.push(params);
    const near = params.has('near');
    return route.fulfill({ json: searchResult([{ ...basket, hit: { distanceKm: near ? 1.2 : null } }]) });
  });

  await page.goto('/products');
  await page.getByRole('button', { name: 'Near me' }).click();
  await expect(page.getByText('1.2 km away')).toBeVisible();
  const last = seen.at(-1)!;
  expect(last.get('near')).toBe('45.798,24.126');
  expect(last.get('radiusKm')).toBe('50');
  expect(last.get('sort')).toBe('distance');
  await expect(page.getByRole('button', { name: 'Remove filter: Within 50 km of you' })).toBeVisible();
});

test('when search is down the catalog falls back to products and says so', async ({ page }) => {
  const productQueries: string[] = [];
  await mockBackend(page);
  await page.route(/\/api\/search(\?.*)?$/, searchUnavailable);
  await page.route(/\/api\/products(\?.*)?$/, (route) => {
    productQueries.push(new URL(route.request().url()).search);
    return route.fulfill({ json: [basket] });
  });

  await page.goto('/products?q=basket');
  await expect(page.locator('.product-card')).toHaveCount(1);
  await expect(page.getByText(/Showing plain matches for now/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Near me' })).toBeDisabled();
  expect(productQueries.some((q) => q.includes('q=basket'))).toBe(true);
});
