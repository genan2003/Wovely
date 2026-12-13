import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Order, OrderStatus } from '../../../models/order.model';
import { atMoment, isActive, isDecided } from '../../../models/dispute.model';

/**
 * The way from an order to its dispute (PLAN.md 9.2): report a problem, answer, follow or read the decision. Shows
 * nothing when there is none. The server decides when a problem can be reported.
 */
@Component({
  selector: 'app-dispute-link',
  imports: [RouterLink, DatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (text(); as link) {
      <a class="link" [class.link--due]="due()" [routerLink]="['/orders', order().id, 'dispute']">
        {{ link }}<span class="visually-hidden"> (order {{ order().orderNumber }})</span>
      </a>
    } @else if (laterFrom(); as from) {
      <span class="later">You can report a missing parcel from {{ from | date: 'd MMM' }}</span>
    }
  `,
  styles: `
    :host { display: block; font-size: var(--wv-text-sm); }
    :host:empty { display: none; }
    .link { display: inline-block; padding-block: var(--wv-space-1); font-weight: 600; color: var(--wv-primary); }
    .link--due { color: var(--wv-danger); }
    .link:focus-visible { outline: 3px solid var(--wv-focus); outline-offset: 2px; border-radius: var(--wv-radius-s); }
    .later { color: var(--wv-ink-soft); }
  `,
})
export class DisputeLinkComponent {
  readonly order = input.required<Order>();
  readonly viewer = input<'BUYER' | 'SELLER'>('BUYER');

  private readonly dispute = computed(() => this.order().dispute ?? null);
  readonly due = computed(() => this.viewer() === 'SELLER' && this.dispute()?.state === 'OPEN');

  readonly text = computed(() => {
    const d = this.dispute();
    if (!d) return null;
    if (this.due()) return d.respondBy ? `Answer by ${atMoment(d.respondBy)}` : 'Answer the buyer';
    if (isActive(d.state)) return 'Open the dispute';
    if (isDecided(d.state)) return 'See the decision';
    return d.canOpen ? 'Report a problem' : null;
  });

  /** Only a parcel on its way has a date in the future: the promised delivery. */
  readonly laterFrom = computed(() =>
    this.order().status === OrderStatus.SHIPPED && !this.dispute()?.canOpen ? this.dispute()?.openableFrom ?? null : null);
}
