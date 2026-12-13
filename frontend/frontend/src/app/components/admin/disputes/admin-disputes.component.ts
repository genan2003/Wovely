import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, OnInit, inject, output, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Dispute, DisputeState, REASON_LABEL, STATE_LABEL, atMoment, ron } from '../../../models/dispute.model';
import { DisputeService } from '../../../services/dispute.service';
import { EmptyStateComponent } from '../../shared/empty-state/empty-state.component';

/** The admins' queue (PLAN.md 9.2): what waits for a decision first, oldest first. Decisions are made on the dispute's page. */
@Component({
  selector: 'app-admin-disputes',
  imports: [DatePipe, RouterLink, EmptyStateComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="filter">
      <label class="form-label" for="dispute-state">Show</label>
      <select id="dispute-state" class="form-select" (change)="show($any($event.target).value)">
        <option value="">All that are running</option>
        @for (s of states; track s) { <option [value]="s">{{ stateLabel[s] }}</option> }
      </select>
    </div>

    @if (failed()) {
      <app-empty-state icon="bi-cloud-slash" title="Disputes couldn’t be loaded" message="Check your connection and try again.">
        <button type="button" class="btn btn-primary" (click)="load(0)">Try again</button>
      </app-empty-state>
    } @else if (loaded() && disputes().length === 0) {
      <app-empty-state icon="bi-check2-circle" title="No disputes here" message="Problems that buyers report appear here." />
    } @else {
      <ul class="queue">
        @for (d of disputes(); track d.orderId) {
          <li class="case" [class.case--ready]="d.state === 'UNDER_REVIEW'">
            <div>
              <a [routerLink]="['/orders', d.orderId, 'dispute']">Order {{ d.orderNumber }}</a>
              <p>{{ d.buyerName }} and {{ d.sellerName }}. {{ reasonLabel[d.reason] }}, opened {{ d.openedAt | date: 'd MMM' }}.</p>
            </div>
            <span class="case__money">{{ ron(d.refundCents ?? d.refundableCents) }}</span>
            <span class="case__state">
              <span class="wv-tag">{{ stateLabel[d.state] }}</span>
              @if (d.state === 'OPEN' && d.respondBy) { <small>until {{ at(d.respondBy) }}</small> }
              @if (d.state === 'UNDER_REVIEW' && d.sellerSilent) { <small>seller didn’t answer</small> }
            </span>
          </li>
        }
      </ul>
      @if (disputes().length < total()) {
        <button type="button" class="btn btn-outline-primary" [disabled]="!loaded()" (click)="load(page + 1)">Show more</button>
      }
    }
  `,
  styles: `
    .filter { max-width: 18rem; margin-bottom: var(--wv-space-5); }
    .queue { list-style: none; margin: 0 0 var(--wv-space-4); padding: 0; display: grid; gap: var(--wv-space-2); }
    .case {
      display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: var(--wv-space-1) var(--wv-space-4); align-items: baseline;
      padding: var(--wv-space-4); background: var(--wv-surface); border-left: 4px solid var(--wv-line-strong);
    }
    .case--ready { border-left-color: var(--wv-primary); }
    .case a { font-weight: 650; color: var(--wv-primary); overflow-wrap: anywhere; }
    .case a:focus-visible { outline: 3px solid var(--wv-focus); outline-offset: 2px; }
    .case p { margin: 0; color: var(--wv-ink-soft); font-size: var(--wv-text-sm); }
    .case__money { font-variant-numeric: tabular-nums; font-weight: 600; white-space: nowrap; }
    .case__state { grid-column: 1 / -1; display: flex; flex-wrap: wrap; gap: var(--wv-space-2); align-items: baseline; }
    .case__state small { color: var(--wv-ink-soft); }
    @media (min-width: 48rem) {
      .case { grid-template-columns: minmax(0, 1fr) 8rem 19rem; }
      .case__money { text-align: right; }
      .case__state { grid-column: auto; }
    }
  `,
})
export class AdminDisputesComponent implements OnInit {
  private service = inject(DisputeService);

  /** How many wait for a decision, for the section's tab. */
  readonly waiting = output<number>();
  readonly disputes = signal<Dispute[]>([]);
  readonly total = signal(0);
  readonly loaded = signal(false);
  readonly failed = signal(false);
  private state: DisputeState | null = null;
  protected page = 0;

  protected readonly states: DisputeState[] = ['UNDER_REVIEW', 'OPEN', 'REFUNDED', 'SPLIT', 'SELLER_PAID', 'WITHDRAWN'];
  protected readonly stateLabel = STATE_LABEL;
  protected readonly reasonLabel = REASON_LABEL;
  protected readonly ron = ron;
  protected readonly at = atMoment;

  ngOnInit(): void {
    this.load(0);
  }

  show(state: DisputeState | ''): void {
    this.state = state || null;
    this.load(0);
  }

  load(page: number): void {
    const state = this.state;
    this.loaded.set(false);
    this.failed.set(false);
    this.service.list(state, page).subscribe({
      next: (r) => {
        this.waiting.emit(r.waiting);
        if (state !== this.state) return;
        this.page = page;
        const known = page === 0 ? [] : this.disputes();
        this.disputes.set([...known, ...r.disputes.filter((d) => !known.some((k) => k.orderId === d.orderId))]);
        this.total.set(r.total);
        this.loaded.set(true);
      },
      error: () => {
        if (state !== this.state) return;
        this.failed.set(true);
        this.loaded.set(true);
      },
    });
  }
}
