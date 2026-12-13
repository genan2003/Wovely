import { deliveryOptions, searchResult } from './fixtures';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { Page } from '@playwright/test';
import { fulfillAuth, restoreSession } from './session';

/** Realistic catalog used by the accessibility and screen-review specs. */
/** Renditions as the media service signs them; mockShop answers /img/ with a real image (PLAN.md 7.2). */
export const photo = (id: string, alt: string) => ({
  mediaId: id, alt, width: 800, height: 600,
  urls: { thumb: `/img/t/${id}`, card: `/img/c/${id}`, full: `/img/f/${id}` },
});

export const catalog = [
  ['p-1', 'Woven willow basket', 42.5, 'ZERO', 'Sibiu'],
  ['p-2', 'Indigo linen table runner', 118, 'LOW', 'Cluj-Napoca'],
  ['p-3', 'Speckled stoneware mug', 64, 'STANDARD', 'Horezu'],
  ['p-4', 'Beeswax taper candles, set of four', 36, 'LOW', 'Brașov'],
  ['p-5', 'Hand-felted wool slippers', 149, 'ZERO', 'Sibiu'],
  ['p-6', 'Oak serving board', 95, 'STANDARD', 'Suceava'],
].map(([id, name, price, deliveryEmission, city]) => ({
  id, name, price, deliveryEmission, city,
  description: 'Made in small batches in the maker’s own workshop. Each one differs slightly from the last.',
  sellerId: 's-1', sellerName: 'Ana Pop', category: 'Home', categoryPath: 'Home', region: city,
  images: id === 'p-1'
    ? [photo('m-p1a', 'Woven willow basket on a linen cloth'), photo('m-p1b', 'The basket handle, close up')]
    : [photo(`m-${id}`, `${name}, front`)],
  imageUrl: `/img/c/m-${id === 'p-1' ? 'p1a' : id}`,
  co2EmissionScore: 'Low', shippingMethod: 'Bicycle', isHandmade: true, stockQuantity: 5, lowStockThreshold: 2,
  status: 'APPROVED', localPickup: deliveryEmission === 'ZERO',
}));

export const orders = (['PENDING', 'SHIPPED', 'DELIVERED', 'COMPLETED', 'CANCELLED'] as const).map((status, i) => ({
  id: `o-${i}`, orderNumber: `WV-20${i}`, buyerId: 'buyer-1', buyerName: 'testuser', sellerId: 's-1', sellerName: 'Ana Pop',
  status, totalAmount: 42.5, createdAt: '2026-11-01T10:00:00Z', updatedAt: '2026-11-01T10:00:00Z', shippingAddress: 'Str. Florilor 3, Sibiu',
  items: [{ productId: 'p-1', productName: 'Woven willow basket', quantity: 1, price: 42.5, imageUrl: '' }],
  timeline: [
    { from: null, status: 'PENDING', at: '2026-11-01T10:00:00Z', actor: 'BUYER', reason: null, inferred: false },
    ...(status === 'PENDING' ? [] : [{
      from: 'PENDING', status, at: '2026-11-03T15:20:00Z', actor: status === 'COMPLETED' ? 'SYSTEM' : 'SELLER',
      reason: status === 'CANCELLED' ? 'Out of willow until spring' : null, inferred: false,
    }]),
  ],
}));

export const inventoryItems = catalog.map((p, i) => ({
  productId: p.id, sellerId: 's-1', productName: p.name, description: p.description, imageUrl: '', category: 'Home',
  price: p.price, stockQuantity: [5, 1, 0, 12, 3, 8][i], lowStockThreshold: 2, isLowStock: i === 1, isOutOfStock: i === 2,
  co2EmissionScore: 'Low', shippingMethod: 'Bicycle', deliveryEmission: p.deliveryEmission,
  status: (['APPROVED', 'NEEDS_CHANGES', 'APPROVED', 'PENDING', 'APPROVED', 'APPROVED'] as const)[i],
}));

/**
 * Disputes (PLAN.md 9.2), one per situation: d-open waits for the seller, d-review for an admin, d-split was decided. `/orders/d-new`
 * has none yet. The viewer follows from who is signed in, like on the server.
 */
export const disputeOrders = (['d-open', 'd-review', 'd-split', 'd-new'] as const).map((id, i) => ({
  ...orders[2], id, orderNumber: `WV-30${i}`, status: ['DISPUTED', 'DISPUTED', 'COMPLETED', 'DELIVERED'][i], totalAmount: 45,
  dispute: {
    state: ['OPEN', 'UNDER_REVIEW', 'SPLIT', null][i], reason: id === 'd-new' ? null : 'NOT_AS_DESCRIBED', respondBy: '2026-12-17T12:20:00Z',
    refundAmount: id === 'd-split' ? 12.5 : null, canOpen: id === 'd-new', openableFrom: null,
    reasons: id === 'd-new' ? ['NOT_RECEIVED', 'NOT_AS_DESCRIBED'] : [],
  },
}));

export function disputeFor(id: string, viewer: 'BUYER' | 'SELLER' | 'ADMIN') {
  const order = disputeOrders.find((o) => o.id === id);
  if (!order?.dispute.state) return null;
  const state = order.dispute.state;
  const actions = state === 'SPLIT' ? [] : {
    BUYER: ['MESSAGE', 'WITHDRAW'],
    SELLER: ['MESSAGE', 'REFUND', ...(state === 'OPEN' ? ['CONTEST'] : [])],
    ADMIN: ['MESSAGE', ...(state === 'UNDER_REVIEW' ? ['DECIDE'] : [])],
  }[viewer];
  return {
    viewer, orderId: id, orderNumber: order.orderNumber, buyerName: 'Mara Ionescu', sellerName: 'Ana Pop', state, reason: 'NOT_AS_DESCRIBED',
    openedBy: 'BUYER', openedAt: '2026-12-14T12:20:00Z', respondBy: '2026-12-17T12:20:00Z', sellerSilent: false,
    messages: [
      { author: 'BUYER', authorName: 'Mara Ionescu', at: '2026-12-14T12:20:00Z', photos: [photo('e-1', 'The basket next to a ruler'), photo('e-2', 'The loose handle')],
        text: 'The basket is 20 cm wide. The listing says 30.\nThe handle is loose too.' },
      ...(state === 'OPEN' ? [] : [
        { author: 'SELLER', authorName: 'Ana Pop', at: '2026-12-15T09:05:00Z', photos: [photo('e-3', 'The label with the size')], text: 'The size is on the label and in the listing. The handle was fine when I packed it.' },
        { author: 'ADMIN', authorName: 'Wovely', at: '2026-12-15T11:40:00Z', photos: [], text: 'Mara, could you add a photo of the label you received?' },
      ]),
    ],
    decidedAt: state === 'SPLIT' ? '2026-12-16T10:00:00Z' : null, refundAmount: order.dispute.refundAmount, refundCents: state === 'SPLIT' ? 1250 : null,
    explanation: state === 'SPLIT' ? 'The size was in the listing, but the handle arrived damaged. Mara gets part of the price back for the repair.' : null,
    refundableAmount: 45, refundableCents: 4500, actions,
  };
}

export type Persona = 'guest' | 'buyer' | 'seller' | 'admin';

const roles: Record<Exclude<Persona, 'guest'>, string[]> = {
  buyer: ['ROLE_USER'], seller: ['ROLE_USER', 'ROLE_SELLER'], admin: ['ROLE_ADMIN'],
};

/** Every main screen with the persona that sees it; shared by the AXE, phone-width and CSP specs. */
export const mainScreens: [string, string, Persona][] = [
  ['catalog', '/products', 'guest'],
  ['product', '/products/p-1', 'guest'],
  ['login', '/login', 'guest'],
  ['register', '/register', 'guest'],
  ['cart', '/cart', 'buyer'],
  ['orders', '/cart?tab=shipped', 'buyer'],
  ['history', '/cart?tab=history', 'buyer'],
  ['settings', '/settings', 'buyer'],
  ['messages', '/messages', 'buyer'],
  ['notifications', '/notifications', 'buyer'],
  ['forgot password', '/forgot-password', 'guest'],
  ['reset password', '/reset-password?token=e2e', 'guest'],
  ['maker', '/seller-profile/s-1', 'guest'],
  ['inventory', '/seller/inventory', 'seller'],
  ['seller orders', '/seller/orders', 'seller'],
  ['record a sale', '/seller/manual-order', 'seller'],
  ['review an order', '/review-order/o-2', 'buyer'],
  ['admin approvals', '/admin', 'admin'],
  ['admin users', '/admin?tab=users', 'admin'],
  ['admin orders', '/admin?tab=orders', 'admin'],
  ['report a problem', '/orders/d-new/dispute', 'buyer'],
  ['dispute, buyer', '/orders/d-open/dispute', 'buyer'],
  ['dispute, seller', '/orders/d-open/dispute', 'seller'],
  ['dispute, admin', '/orders/d-review/dispute', 'admin'],
  ['dispute, decided', '/orders/d-split/dispute', 'buyer'],
  ['admin disputes', '/admin?tab=disputes', 'admin'],
];

const personas = new WeakMap<Page, Persona>();

export async function signIn(page: Page, persona: Persona): Promise<void> {
  personas.set(page, persona);
  if (persona === 'guest') return;
  const id = persona === 'seller' ? 's-1' : `${persona}-1`;
  await restoreSession(page, { id, username: id, roles: roles[persona], accessToken: 'e2e' });
}

/** Demo inbox (PLAN.md 8.3): one unread order update, one read listing decision. */
export const inbox = [
  { id: 'n-1', type: 'ORDER_UPDATE', title: 'Order ORD-1002 is on its way', body: 'Your order has been shipped. You can follow it from your orders.', link: '/cart?tab=shipped', read: false, createdAt: new Date().toISOString() },
  { id: 'n-2', type: 'LISTING_MODERATION', title: '\u201cWillow basket\u201d is live', body: 'Your listing was approved and buyers can now find it.', link: '/seller/inventory', read: true, createdAt: '2026-11-01T10:00:00Z' },
];
export const notificationPreferences = {
  language: 'en', chatDigest: true, lockedEmail: ['ACCOUNT'],
  channels: { ORDER_UPDATE: ['EMAIL', 'IN_APP'], RETURN_UPDATE: ['EMAIL', 'IN_APP'], DISPUTE_UPDATE: ['EMAIL', 'IN_APP'], LISTING_MODERATION: ['EMAIL', 'IN_APP'], ACCOUNT: ['EMAIL', 'IN_APP'], CHAT: ['IN_APP'] },
};

/** An SSE response that sends `events` and ends (the SPA reconnects later, with back-off). */
export function sse(route: import('@playwright/test').Route, events: { event: string; data: unknown }[] = []) {
  return route.fulfill({
    status: 200,
    contentType: 'text/event-stream',
    body: events.map((e) => `event:${e.event}\ndata:${JSON.stringify(e.data)}\n\n`).join(''),
  });
}

/** Answers every API call with demo data; the catch-all is an empty list. */
export async function mockShop(page: Page): Promise<void> {
  const conversation = { id: 'm1', senderId: 's-1', receiverId: 'buyer-1', content: 'The basket ships tomorrow.', timestamp: '2026-11-01T10:00:00Z', isRead: false };
  const routes: [RegExp, unknown][] = [
    [/^\/api\/public\/delivery-options$/, deliveryOptions],
    [/^\/api\/orders\/o-2$/, orders[2]], // DELIVERED, for the review page
    [/^\/api\/products$/, catalog],
    [/^\/api\/search$/, searchResult(catalog as never)],
    [/^\/api\/products\/p-\d$/, catalog[0]],
    [/^\/api\/products\/seller\/[^/]+$/, { items: inventoryItems, totalItems: 6, lowStockCount: 1, outOfStockCount: 1 }],
    [/^\/api\/products\/seller\/[^/]+\/dashboard$/, { totalProducts: 6, inStock: 5, lowStock: 1, outOfStock: 1, categoryBreakdown: { Home: 6 }, lowStockPreview: [inventoryItems[1]] }],
    [/^\/api\/products\/admin\/pending$/, catalog.slice(0, 2).map((p) => ({ ...p, status: 'PENDING' }))],
    [/^\/api\/reviews\/product\//, { averageRating: 4.5, totalReviews: 2, reviews: [
      { id: 'r1', productId: 'p-1', userId: 'b1', username: 'mara', rating: 5, comment: 'Sturdy, and smells of willow.', verifiedPurchase: true },
      { id: 'r2', productId: 'p-1', userId: 'b2', username: 'dan', rating: 4, comment: 'Lovely weave.', verifiedPurchase: false },
    ] }],
    [/^\/api\/public\/users\/seller\/[^/]+$/, { id: 's-1', username: 'anapop', fullName: 'Ana Pop', city: 'Sibiu', makerStory: 'I weave willow from the Olt river banks, the way my grandmother did.' }],
    [/^\/api\/public\/users\/seller\/[^/]+\/reviews$/, []],
    [/^\/api\/categories\/roots$/, [{ id: 'c1', name: 'Home & Living', parentId: null, slug: 'home', level: 0 }, { id: 'c2', name: 'Clothing', parentId: null, slug: 'clothing', level: 0 }]],
    [/^\/api\/categories\/children\//, [{ id: 'c3', name: 'Ceramics', parentId: 'c1', slug: 'ceramics', level: 1 }, { id: 'c4', name: 'Textiles', parentId: 'c1', slug: 'textiles', level: 1 }]],
    [/^\/api\/orders\/buyer\//, orders],
    [/^\/api\/seller\/orders\/seller\//, { orders, totalOrders: orders.length }],
    [/^\/api\/admin\/orders$/, orders],
    [/^\/api\/admin\/disputes$/, { disputes: [disputeFor('d-review', 'ADMIN'), disputeFor('d-open', 'ADMIN')], total: 2, waiting: 1 }],
    [/^\/api\/admin\/users$/, [{ id: 'u1', username: 'anapop', fullName: 'Ana Pop', email: 'ana@wovely.test', roles: ['ROLE_SELLER'], strikes: 1, accountStatus: 'ACTIVE' }]],
    [/^\/api\/wallet$/, { balanceCents: 25000, balance: 250, currency: 'RON' }],
    [/^\/api\/user\/addresses$/, [{ id: 'home', label: 'Home', recipientName: 'Mara Ionescu', street: 'Str. Florilor 3', city: 'Sibiu', postalCode: '550000', country: 'Romania', default: true }]],
    [/^\/api\/user\/profile\//, { username: 'anapop', fullName: 'Ana Pop', city: 'Sibiu', makerStory: 'I weave willow.', workshopImageUrl: '' }],
    [/^\/api\/chat\/conversations\//, [conversation]],
    [/^\/api\/chat\/unread\//, [conversation]],
    [/^\/api\/notifications$/, { items: inbox, page: 0, size: 20, total: inbox.length, unread: 1 }],
    [/^\/api\/notifications\/preferences$/, notificationPreferences],
    [/^\/api\/notifications\/unread-count$/, { count: 1 }],
  ];
  await page.route(/\/api\//, (route) => {
    const auth = fulfillAuth(page, route);
    if (auth) return auth;
    const path = new URL(route.request().url()).pathname;
    if (path === '/api/notifications/stream') return sse(route, [{ event: 'unread', data: { count: 1 } }]);
    const disputed = /^\/api\/orders\/(d-\w+)(\/dispute)?$/.exec(path);
    if (disputed && route.request().method() === 'GET') {
      const viewer = personas.get(page) === 'seller' ? 'SELLER' : personas.get(page) === 'admin' ? 'ADMIN' : 'BUYER';
      const json = disputed[2] ? disputeFor(disputed[1], viewer) : disputeOrders.find((o) => o.id === disputed[1]);
      return json ? route.fulfill({ json }) : route.fulfill({ status: 404, json: { message: 'This order has no dispute' } });
    }
    const match = routes.find(([pattern]) => pattern.test(path));
    return route.fulfill({ json: match ? match[1] : [] });
  });
  await page.routeWebSocket(/\/ws/, () => undefined);
  await mockRenditions(page);
}

const RENDITION = readFileSync(join(__dirname, '..', 'public', 'placeholder-product.svg'));

/** imgproxy isn't behind `ng serve`: every /img/ rendition is answered with a real image. */
export async function mockRenditions(page: Page): Promise<void> {
  await page.route(/\/img\//, (route) => route.fulfill({ body: RENDITION, contentType: 'image/svg+xml' }));
}

export async function seedCart(page: Page, userId: string): Promise<void> {
  await page.addInitScript(([key, items]) => localStorage.setItem(key as string, items as string), [
    `wovely_cart_${userId}`,
    JSON.stringify([{ ...catalog[0], quantity: 2 }, { ...catalog[1], sellerId: 's-2', sellerName: 'Ioana Vlad', quantity: 1 }]),
  ]);
}
