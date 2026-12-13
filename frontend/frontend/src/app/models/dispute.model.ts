import { ImageRef, StoredImage } from './media.model';

export type DisputeState = 'OPEN' | 'UNDER_REVIEW' | 'REFUNDED' | 'SELLER_PAID' | 'SPLIT' | 'WITHDRAWN';
export type DisputeReason = 'NOT_RECEIVED' | 'NOT_AS_DESCRIBED' | 'RETURN_DENIED' | 'OTHER';
export type DisputeRole = 'BUYER' | 'SELLER' | 'ADMIN';
export type DisputeAction = 'MESSAGE' | 'WITHDRAW' | 'REFUND' | 'CONTEST' | 'DECIDE';
export type DisputeOutcome = 'REFUNDED' | 'SELLER_PAID' | 'SPLIT';

export interface DisputeMessage {
  author: DisputeRole;
  authorName: string;
  at: string;
  text: string;
  photos: StoredImage[];
}

/** A dispute as the server shows it to whoever asks (PLAN.md 9.2); `actions` is what they can do now. */
export interface Dispute {
  viewer: DisputeRole;
  orderId: string;
  orderNumber: string;
  buyerName: string;
  sellerName: string;
  state: DisputeState;
  reason: DisputeReason;
  openedBy: DisputeRole;
  openedAt: string;
  respondBy: string | null;
  sellerSilent: boolean;
  messages: DisputeMessage[];
  decidedAt: string | null;
  /** What the buyer got back, once it ended with a refund. */
  refundAmount: number | null;
  refundCents: number | null;
  /** The admin's words; absent when the seller refunded by themselves. */
  explanation: string | null;
  /** What can still be given back. */
  refundableAmount: number;
  refundableCents: number;
  actions: DisputeAction[];
}

/** The part order lists carry. The last three are only filled for the buyer. */
export interface DisputeSummary {
  state: DisputeState | null;
  reason: DisputeReason | null;
  respondBy: string | null;
  refundAmount: number | null;
  canOpen: boolean | null;
  openableFrom: string | null;
  reasons: DisputeReason[] | null;
}

export interface DisputePage {
  disputes: Dispute[];
  total: number;
  /** Disputes that wait for an admin's decision. */
  waiting: number;
}

export interface OpenDisputeRequest {
  reason: DisputeReason;
  text: string;
  photos: ImageRef[];
}

export interface DecisionRequest {
  outcome: DisputeOutcome;
  /** RON for the buyer, only for SPLIT. */
  refundAmount?: number;
  explanation: string;
}

export const MAX_EVIDENCE_PHOTOS = 5;

export const REASON_LABEL: Record<DisputeReason, string> = {
  NOT_RECEIVED: 'Not received',
  NOT_AS_DESCRIBED: 'Not as described',
  RETURN_DENIED: 'Return denied',
  OTHER: 'Put on hold by Wovely',
};

export const STATE_LABEL: Record<DisputeState, string> = {
  OPEN: 'Waiting for the seller',
  UNDER_REVIEW: 'With Wovely',
  REFUNDED: 'Refunded',
  SELLER_PAID: 'Seller paid',
  SPLIT: 'Partly refunded',
  WITHDRAWN: 'Withdrawn',
};

export const isActive = (state: DisputeState | null | undefined): boolean => state === 'OPEN' || state === 'UNDER_REVIEW';

/** Decided by the seller or by Wovely; a withdrawn dispute decided nothing. */
export const isDecided = (state: DisputeState | null | undefined): boolean =>
  state === 'REFUNDED' || state === 'SELLER_PAID' || state === 'SPLIT';

export const ron = (cents: number): string => `${(cents / 100).toFixed(2)} RON`;

const moment = new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
export const atMoment = (iso: string): string => moment.format(new Date(iso));

/** Whose turn it is and what it means for the person looking. */
export function situation(d: Dispute): { title: string; detail: string } {
  const back = ron(d.refundCents ?? 0);
  const buyerGot = d.viewer === 'BUYER' ? `${back} went back to your wallet` : `${back} went back to the buyer`;
  switch (d.state) {
    case 'OPEN': {
      const by = d.respondBy ? atMoment(d.respondBy) : '';
      if (d.viewer === 'SELLER') {
        return { title: `Answer by ${by}`, detail: 'Refund the buyer, or contest with your side of the story. If you don’t answer in time, Wovely decides.' };
      }
      return d.viewer === 'BUYER'
        ? { title: `Waiting for ${d.sellerName}`, detail: `They have until ${by} to refund you or contest. After that, Wovely decides.` }
        : { title: `Waiting for ${d.sellerName}`, detail: `You can decide once they contest, or after ${by}.` };
    }
    case 'UNDER_REVIEW':
      if (d.viewer === 'ADMIN') {
        const why = d.openedBy === 'ADMIN' ? 'An admin put this order on hold.'
          : d.sellerSilent ? 'The seller didn’t answer in time.' : 'The seller contests the report.';
        return { title: 'Ready for a decision', detail: why };
      }
      return {
        title: 'Wovely is deciding',
        detail: 'We read what both sides wrote. You can still add messages and photos'
          + (d.viewer === 'SELLER' ? ', or refund the buyer.' : '.'),
      };
    case 'REFUNDED':
      return { title: d.explanation ? 'Wovely decided on a refund' : 'The seller agreed to a refund', detail: `${buyerGot}.` };
    case 'SELLER_PAID':
      return { title: 'Wovely decided for the seller', detail: d.viewer === 'SELLER' ? 'You are paid for this order.' : 'The seller is paid for this order.' };
    case 'SPLIT':
      return { title: 'Wovely split the payment', detail: `${buyerGot}, and ${d.viewer === 'SELLER' ? 'you keep' : 'the seller keeps'} the rest.` };
    case 'WITHDRAWN':
      return { title: 'This dispute was withdrawn', detail: 'The order continues where it was.' };
  }
}
