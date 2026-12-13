import { aDispute } from '../../testing/fixtures';
import { atMoment, Dispute, situation } from './dispute.model';

/** PLAN.md 9.2: everybody reads whose turn it is, in words meant for them. */
describe('situation', () => {
  const by = atMoment('2026-12-17T12:20:00Z');
  const seen = (over: Partial<Dispute>) => { const s = situation(aDispute(over)); return `${s.title} | ${s.detail}`; };

  it('names the deadline while the seller can answer', () => {
    expect(seen({ viewer: 'SELLER' })).toContain(`Answer by ${by}`);
    expect(seen({ viewer: 'BUYER' })).toContain(`until ${by}`);
    expect(seen({ viewer: 'ADMIN' })).toContain(`after ${by}`);
  });

  it('tells an admin why it is theirs to decide', () => {
    expect(seen({ viewer: 'ADMIN', state: 'UNDER_REVIEW', sellerSilent: true })).toContain('didn’t answer in time');
    expect(seen({ viewer: 'ADMIN', state: 'UNDER_REVIEW' })).toContain('contests');
    expect(seen({ viewer: 'ADMIN', state: 'UNDER_REVIEW', openedBy: 'ADMIN' })).toContain('put this order on hold');
  });

  it('says who got what at the end', () => {
    expect(seen({ state: 'REFUNDED', refundCents: 4500, explanation: null })).toBe('The seller agreed to a refund | 45.00 RON went back to your wallet.');
    expect(seen({ state: 'REFUNDED', refundCents: 4500, explanation: 'Broken' })).toContain('Wovely decided on a refund');
    expect(seen({ viewer: 'SELLER', state: 'SPLIT', refundCents: 500 })).toContain('5.00 RON went back to the buyer, and you keep the rest');
    expect(seen({ viewer: 'SELLER', state: 'SELLER_PAID' })).toContain('You are paid');
  });
});
