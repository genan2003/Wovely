import { TestBed } from '@angular/core/testing';
import { HttpTestingController } from '@angular/common/http/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { BehaviorSubject } from 'rxjs';
import { vi } from 'vitest';

import { DisputeComponent } from './dispute.component';
import { provideTestDefaults } from '../../../testing/test-providers';
import { aDispute, aDisputeSummary, aStoredImage, anAuthUser, anOrder } from '../../../testing/fixtures';
import { Dispute } from '../../models/dispute.model';
import { OrderStatus } from '../../models/order.model';
import { AuthService } from '../../services/auth.service';
import { DialogService } from '../../services/dialog.service';
import { ToastService } from '../../services/toast.service';

/** PLAN.md 9.2 — one page for the buyer, the seller and admins. */
describe('DisputeComponent', () => {
  let http: HttpTestingController;
  let params: BehaviorSubject<ReturnType<typeof convertToParamMap>>;
  const disputed = (over = {}) => anOrder({ status: OrderStatus.DISPUTED, dispute: aDisputeSummary({ state: 'OPEN' }), ...over });

  function create(userId = 'buyer-1') {
    params = new BehaviorSubject(convertToParamMap({ id: 'o-1' }));
    TestBed.configureTestingModule({
      imports: [DisputeComponent],
      providers: [...provideTestDefaults(), { provide: ActivatedRoute, useValue: { paramMap: params, snapshot: {} } }],
    });
    TestBed.inject(AuthService).user.set(anAuthUser({ id: userId }));
    http = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(DisputeComponent);
    fixture.detectChanges();
    return fixture;
  }

  function answer(dispute: Dispute | null, order = disputed(), id = 'o-1') {
    http.expectOne((r) => r.method === 'GET' && r.url.endsWith(`/orders/${id}`)).flush(order);
    const d = http.expectOne((r) => r.method === 'GET' && r.url.endsWith(`/orders/${id}/dispute`));
    if (dispute) d.flush(dispute);
    else d.flush({ message: 'This order has no dispute' }, { status: 404, statusText: 'Not Found' });
  }

  function show(dispute: Dispute | null, order = disputed(), userId = 'buyer-1') {
    const fixture = create(userId);
    answer(dispute, order);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    const button = (name: string) => Array.from(root.querySelectorAll('button')).find((b) => b.textContent?.trim() === name);
    return { fixture, root, button, page: fixture.componentInstance };
  }

  const seller = (over: Partial<Dispute> = {}) => aDispute({ viewer: 'SELLER', actions: ['MESSAGE', 'REFUND', 'CONTEST'], ...over });

  afterEach(() => http.verify());

  it('offers each side only what the server allows', () => {
    const { button } = show(aDispute());
    expect(button('Withdraw the dispute')).toBeDefined();
    expect(button('Send')).toBeDefined();
    expect(button('Refund 45.00 RON')).toBeUndefined();
    expect(button('Decide')).toBeUndefined();
  });

  it('is read-only once decided, and shows the reasons', () => {
    const { root, button } = show(aDispute({ state: 'SPLIT', refundCents: 500, explanation: 'Both have a point', decidedAt: '2026-12-16T10:00:00Z', actions: [] }));
    expect(root.querySelector('textarea')).toBeNull();
    expect(button('Withdraw the dispute')).toBeUndefined();
    expect(root.querySelector('.decision')?.textContent).toContain('Both have a point');
  });

  it('contests with words and photos, then empties the form', () => {
    const { page, root, button, fixture } = show(seller(), disputed(), 'seller-1');
    button('Contest')!.click();
    fixture.detectChanges();
    expect(root.textContent).toContain('Write something first.');

    page.text.setValue('  As in the listing ');
    page.photos.set([aStoredImage({ mediaId: 'm-9', alt: 'Label' })]);
    page.send(true);
    const req = http.expectOne((r) => r.url.endsWith('/orders/o-1/dispute/response'));
    expect(req.request.body).toEqual({ action: 'CONTEST', text: 'As in the listing', photos: [{ mediaId: 'm-9', alt: 'Label' }] });
    const after = seller({ state: 'UNDER_REVIEW', actions: ['MESSAGE', 'REFUND'] });
    req.flush(after);
    answer(after);
    expect(page.text.value).toBe('');
    expect(page.photos()).toEqual([]);
  });

  it('refunds only after a confirmation that names the amount', async () => {
    const { page } = show(seller(), disputed(), 'seller-1');
    const confirm = vi.spyOn(TestBed.inject(DialogService), 'confirm').mockResolvedValue(false);
    await page.refund();
    expect(confirm.mock.calls[0][0].title).toBe('Refund 45.00 RON?');
    confirm.mockResolvedValue(true);
    await page.refund();
    const req = http.expectOne((r) => r.url.endsWith('/dispute/response'));
    expect(req.request.body).toEqual({ action: 'REFUND' });
    const after = seller({ state: 'REFUNDED', refundCents: 4500, actions: [] });
    req.flush(after);
    answer(after);
  });

  it('spells out a split before it is final', async () => {
    const { page } = show(aDispute({ viewer: 'ADMIN', state: 'UNDER_REVIEW', actions: ['MESSAGE', 'DECIDE'] }), disputed(), 'admin-1');
    const confirm = vi.spyOn(TestBed.inject(DialogService), 'confirm').mockResolvedValue(false);
    await page.decide({ outcome: 'SPLIT', refundAmount: 12.35, explanation: 'x' });
    expect(confirm.mock.calls[0][0].message).toBe('Mara gets 12.35 RON back and Ana is paid 32.65 RON. This is final.');
  });

  it('keeps what you wrote and looks again when the connection is lost', () => {
    const { page } = show(aDispute());
    const error = vi.spyOn(TestBed.inject(ToastService), 'error');
    page.text.setValue('Hello');
    page.send(false);
    http.expectOne((r) => r.url.endsWith('/dispute/messages')).error(new ProgressEvent('error'));
    expect(error.mock.calls[0][0]).toContain('Check below whether it went through');
    answer(aDispute({ messages: [] }));
    expect(page.text.value).toBe('Hello');
    expect(page.dispute()!.messages).toEqual([]);
  });

  it('doesn’t let an older look at the dispute undo what you just did', () => {
    const { page } = show(aDispute());
    page.load();
    const old = http.match((r) => r.method === 'GET');
    page.text.setValue('Hello');
    page.send(false);
    const after = aDispute({ messages: [...aDispute().messages, { author: 'BUYER', authorName: 'Mara', at: '2026-12-14T13:00:00Z', text: 'Hello', photos: [] }] });
    http.expectOne((r) => r.url.endsWith('/dispute/messages')).flush(after);
    old.filter((r) => !r.cancelled).forEach((r) => r.flush(r.request.url.endsWith('/dispute') ? aDispute() : disputed()));
    expect(page.dispute()!.messages).toHaveLength(2);
    answer(after);
    expect(page.dispute()!.messages).toHaveLength(2);
  });

  it('loads the dispute again when it changed under your hands (409)', () => {
    const { page } = show(aDispute());
    page.text.setValue('Hello');
    page.send(false);
    http.expectOne((r) => r.url.endsWith('/dispute/messages')).flush({ message: 'This dispute has ended' }, { status: 409, statusText: 'Conflict' });
    answer(aDispute({ state: 'REFUNDED', refundCents: 4500, actions: [] }));
    expect(page.dispute()!.state).toBe('REFUNDED');
  });

  it('opens the form with the reasons the server allows when there is no dispute', () => {
    const { page, root } = show(null, anOrder({ status: OrderStatus.DELIVERED, dispute: aDisputeSummary({ canOpen: true, reasons: ['NOT_RECEIVED', 'NOT_AS_DESCRIBED'] }) }));
    expect(root.querySelectorAll('input[type=radio]')).toHaveLength(2);
    page.report({ reason: 'NOT_RECEIVED', text: 'Nothing came', photos: [] });
    const req = http.expectOne((r) => r.method === 'POST' && r.url.endsWith('/orders/o-1/dispute'));
    expect(req.request.body).toEqual({ reason: 'NOT_RECEIVED', text: 'Nothing came', photos: [] });
    req.flush(aDispute());
    answer(aDispute());
  });

  it('says from when a parcel can be reported missing', () => {
    const { root } = show(null, anOrder({ status: OrderStatus.SHIPPED, dispute: aDisputeSummary({ openableFrom: '2026-12-18T10:00:00Z' }) }));
    expect(root.textContent).toContain('You can report it missing from 18 Dec');
  });

  it('doesn’t confuse somebody else’s order with a failure', () => {
    const fixture = create();
    http.expectOne((r) => r.url.endsWith('/orders/o-1')).flush({}, { status: 403, statusText: 'Forbidden' });
    http.match((r) => r.url.endsWith('/orders/o-1/dispute'));
    expect(fixture.componentInstance.page()).toBe('missing');
  });

  it('follows a notification to another dispute and leaves the draft behind', () => {
    const { page } = show(aDispute());
    page.text.setValue('For the first one');
    params.next(convertToParamMap({ id: 'o-2' }));
    expect(page.page()).toBe('loading');
    answer(aDispute({ orderId: 'o-2' }), disputed({ id: 'o-2' }), 'o-2');
    expect(page.text.value).toBe('');
    expect(page.dispute()!.orderId).toBe('o-2');
  });
});
