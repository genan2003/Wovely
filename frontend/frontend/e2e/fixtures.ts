import { Page, Route } from '@playwright/test';
import { fulfillAuth } from './session';

/** Product shape as returned by GET /api/products (only fields the UI reads). */
export const sampleProducts = [
  {
    id: 'p-1',
    name: 'Woven Willow Basket',
    description: 'Hand-woven in Sibiu.',
    price: 42.5,
    sellerId: 's-1',
    imageUrl: '',
    category: 'Home & Living',
    categoryPath: 'Home & Living',
    city: 'Sibiu',
    region: 'Sibiu',
    co2EmissionScore: 'Low',
    shippingMethod: 'Carbon Neutral Courier',
    isHandmade: true,
    stockQuantity: 5,
    lowStockThreshold: 2,
    status: 'APPROVED',
  },
];

/**
 * Stubs every backend call (relative /api, normally proxied to the gateway) so E2E tests run
 * without the Java services. Unmatched API calls get an empty JSON array.
 */
/** The server's delivery price list (core EDeliveryOption). */
export const deliveryOptions = [
  { id: 'BICYCLE', label: 'Bicycle delivery', fee: 10, feeCents: 1000, co2Kg: 0.1, estimatedDays: 2 },
  { id: 'ELECTRIC_VAN', label: 'Electric van', fee: 15, feeCents: 1500, co2Kg: 0.5, estimatedDays: 3 },
  { id: 'CARBON_NEUTRAL_COURIER', label: 'Carbon-neutral courier', fee: 25, feeCents: 2500, co2Kg: 1.2, estimatedDays: 2 },
];

type CatalogProduct = Record<string, unknown> & { id: string; name: string; price: number };

/** GET /api/search's answer for some listings (PLAN.md 8.2), with facet counts derived from them. */
export function searchResult(products: CatalogProduct[], extra: Record<string, unknown> = {}) {
  const count = (key: string) => {
    const counts = new Map<string, number>();
    products.forEach((p) => {
      const v = p[key];
      (Array.isArray(v) ? v : v ? [v] : []).forEach((x) => counts.set(String(x), (counts.get(String(x)) ?? 0) + 1));
    });
    return [...counts].map(([value, n]) => ({ value, count: n }));
  };
  return {
    total: products.length, page: 0, size: 24, sort: 'newest',
    items: products.map((p) => ({
      id: p.id, name: p.name, sellerId: p['sellerId'] ?? 's-1', price: p.price, priceCents: Math.round(p.price * 100),
      images: (p['images'] as unknown[] | undefined)?.slice(0, 1) ?? [], city: p['city'] ?? null, region: p['region'] ?? null,
      category: p['category'] ?? null, categoryPath: p['categoryPath'] ?? null,
      deliveryEmission: p['deliveryEmission'] ?? 'LOW', localPickup: !!p['localPickup'], handmade: !!p['isHandmade'],
      averageRating: p['averageRating'] ?? 0, totalReviews: p['totalReviews'] ?? 0, inStock: true, distanceKm: null,
      ...((p['hit'] as object) ?? {}),
    })),
    facets: {
      category: count('category'), materials: count('materials'),
      deliveryEmission: count('deliveryEmission').length ? count('deliveryEmission') : [{ value: 'LOW', count: products.length }],
      price: [
        { key: '0-50', from: 0, to: 50, count: products.filter((p) => p.price < 50).length },
        { key: '50-100', from: 50, to: 100, count: products.filter((p) => p.price >= 50 && p.price < 100).length },
        { key: '100+', from: 100, to: null, count: products.filter((p) => p.price >= 100).length },
      ],
      rating: [{ key: '4+', from: 4, to: null, count: 0 }],
    },
    ...extra,
  };
}

/** What the gateway answers while the search service is down (PLAN.md 8.2): the SPA falls back to /api/products. */
export function searchUnavailable(route: Route) {
  return route.fulfill({
    status: 503,
    headers: { 'X-Search-Fallback': 'products', 'Content-Type': 'application/json' },
    body: JSON.stringify({ status: 503, message: 'Search is temporarily unavailable' }),
  });
}

/**
 * Unless overridden, /api/search answers like a gateway whose search service is down, so specs that stub
 * /api/products keep exercising the catalog through the fallback.
 */
export async function mockBackend(page: Page, overrides: Record<string, unknown> = {}): Promise<void> {
  await page.route(/\/api\//, (route: Route) => {
    const auth = fulfillAuth(page, route);
    if (auth) return auth;
    const url = new URL(route.request().url());
    if (url.pathname === '/api/notifications/stream' && !Object.keys(overrides).some((k) => k.includes('notifications/stream'))) {
      return route.fulfill({ status: 200, contentType: 'text/event-stream', body: 'event:unread\ndata:{"count":0}\n\n' });
    }
    const all: Record<string, unknown> = {
      '/api/public/delivery-options$': deliveryOptions,
      '/api/notifications$': { items: [], page: 0, size: 20, total: 0, unread: 0 },
      ...overrides,
    };
    for (const [pattern, body] of Object.entries(all)) {
      if (url.pathname.match(pattern)) {
        return route.fulfill({ json: body });
      }
    }
    if (url.pathname === '/api/search') {
      return searchUnavailable(route);
    }
    return route.fulfill({ json: [] });
  });
}
