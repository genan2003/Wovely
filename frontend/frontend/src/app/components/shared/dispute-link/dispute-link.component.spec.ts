import { TestBed } from '@angular/core/testing';
import { DisputeLinkComponent } from './dispute-link.component';
import { provideTestDefaults } from '../../../../testing/test-providers';
import { aDisputeSummary, anOrder } from '../../../../testing/fixtures';
import { DisputeSummary, atMoment } from '../../../models/dispute.model';
import { OrderStatus } from '../../../models/order.model';

describe('DisputeLinkComponent', () => {
  function text(summary: Partial<DisputeSummary> | null, viewer: 'BUYER' | 'SELLER' = 'BUYER', status = OrderStatus.SHIPPED) {
    TestBed.configureTestingModule({ imports: [DisputeLinkComponent], providers: provideTestDefaults() });
    const fixture = TestBed.createComponent(DisputeLinkComponent);
    fixture.componentRef.setInput('order', anOrder({ status, dispute: summary && aDisputeSummary(summary) }));
    fixture.componentRef.setInput('viewer', viewer);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    return { text: root.textContent!.trim(), href: root.querySelector('a')?.getAttribute('href') ?? null };
  }

  it('leads to the form when a problem can be reported', () => {
    expect(text({ canOpen: true })).toEqual({ text: 'Report a problem (order ORD-1)', href: '/orders/o-1/dispute' });
  });

  it('says from when a missing parcel can be reported', () => {
    expect(text({ canOpen: false, openableFrom: '2026-12-18T10:00:00Z' })).toEqual({ text: 'You can report a missing parcel from 18 Dec', href: null });
  });

  it('gives the seller the deadline', () => {
    const respondBy = '2026-12-17T12:20:00Z';
    expect(text({ state: 'OPEN', respondBy, canOpen: null }, 'SELLER').text).toContain(`Answer by ${atMoment(respondBy)}`);
    TestBed.resetTestingModule();
    expect(text({ state: 'UNDER_REVIEW', canOpen: null }, 'SELLER').text).toContain('Open the dispute');
  });

  it('keeps the decision within reach, and is silent when there is nothing to say', () => {
    expect(text({ state: 'SPLIT' }, 'BUYER', OrderStatus.COMPLETED).text).toContain('See the decision');
    TestBed.resetTestingModule();
    expect(text({ canOpen: false }, 'BUYER', OrderStatus.CANCELLED).text).toBe('');
    TestBed.resetTestingModule();
    expect(text(null, 'SELLER').text).toBe('');
  });
});
