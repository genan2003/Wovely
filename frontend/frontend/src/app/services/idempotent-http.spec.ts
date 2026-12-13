import { TestBed } from '@angular/core/testing';
import { HttpTestingController, TestRequest } from '@angular/common/http/testing';

import { IdempotentHttp } from './idempotent-http';
import { OrderService } from './order.service';
import { ReturnRequest, ReturnService } from './return.service';
import { WalletService } from './wallet.service';
import { provideTestDefaults } from '../../testing/test-providers';

const URL = '/api/wallet/top-up';

/** PLAN.md 10.4 — a retry after a lost answer carries the same key; a new intention gets a new one. */
describe('IdempotentHttp', () => {
  let http: HttpTestingController;
  let idempotent: IdempotentHttp;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: provideTestDefaults() });
    http = TestBed.inject(HttpTestingController);
    idempotent = TestBed.inject(IdempotentHttp);
  });

  afterEach(() => http.verify());

  const keyOf = (req: TestRequest) => req.request.headers.get('Idempotency-Key');

  function send(body: unknown = { amount: 10 }): TestRequest {
    idempotent.post(URL, body).subscribe({ error: () => undefined });
    return http.expectOne(URL);
  }

  it('sends a key the server accepts', () => {
    const req = send();
    expect(keyOf(req)).toMatch(/^[A-Za-z0-9_-]{16,128}$/);
    req.flush({});
  });

  it('uses a new key once the request was answered', () => {
    const first = send();
    first.flush({});
    const second = send();
    expect(keyOf(second)).not.toBe(keyOf(first));
    second.flush({});
  });

  it('keeps the key when no answer arrived', () => {
    const first = send();
    first.error(new ProgressEvent('error'));
    const retry = send();
    expect(keyOf(retry)).toBe(keyOf(first));
    retry.flush({});
  });

  it.each([502, 503, 504])('keeps the key after a %i', (status) => {
    const first = send();
    first.flush(null, { status, statusText: 'x' });
    const retry = send();
    expect(keyOf(retry)).toBe(keyOf(first));
    retry.flush({});
  });

  it('keeps the key while the first request is still being processed', () => {
    const first = send();
    first.flush(null, { status: 409, statusText: 'Conflict', headers: { 'Retry-After': '2' } });
    const retry = send();
    expect(keyOf(retry)).toBe(keyOf(first));
    retry.flush({});
  });

  it.each([400, 409, 422, 500])('drops the key after a definite %i', (status) => {
    const first = send();
    first.flush(null, { status, statusText: 'x' });
    const next = send();
    expect(keyOf(next)).not.toBe(keyOf(first));
    next.flush({});
  });

  it('never shares a key between different requests', () => {
    const first = send({ amount: 10 });
    first.error(new ProgressEvent('error'));
    const other = send({ amount: 20 });
    expect(keyOf(other)).not.toBe(keyOf(first));
    other.flush({});
  });

  it('covers checkout, top-up and returns', () => {
    const order = { items: [{ productId: 'p-1', quantity: 1 }], deliveryOption: 'BICYCLE' as const };
    TestBed.inject(OrderService).createOrder(order).subscribe();
    TestBed.inject(WalletService).topUp(10).subscribe();
    TestBed.inject(ReturnService).createReturn({ orderId: 'o-1', items: [], reason: '' } as unknown as ReturnRequest).subscribe();
    for (const path of ['/api/orders', '/api/wallet/top-up', '/api/returns']) {
      const req = http.expectOne((r) => r.url.endsWith(path));
      expect(keyOf(req), path).toBeTruthy();
      req.flush({});
    }
  });

  it('sends the same return body on a retry: only what the server reads, no timestamps', () => {
    const request = {
      orderId: 'o-1', orderNumber: 'ORD-1', buyerId: 'b-1', sellerId: 's-1', sellerName: 'seller', status: 'PICKED_UP',
      items: [{ productId: 'p-1', productName: 'Basket', quantity: 1, price: 10, returnQuantity: 1 }],
      reason: 'Too small', totalAmount: 10, createdAt: new Date(),
    } as ReturnRequest;
    TestBed.inject(ReturnService).createReturn(request).subscribe();
    const req = http.expectOne((r) => r.url.endsWith('/api/returns'));
    expect(req.request.body).toEqual({ orderId: 'o-1', items: [{ productId: 'p-1' }], reason: 'Too small' });
    req.flush({});
  });
});
