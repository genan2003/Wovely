import { DatePipe, DecimalPipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, OnInit, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { HttpErrorResponse } from '@angular/common/http';
import { FormControl, FormGroup, ReactiveFormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { Observable, catchError, forkJoin, of, throwError } from 'rxjs';
import { DecisionRequest, Dispute, DisputeAction, MAX_EVIDENCE_PHOTOS, OpenDisputeRequest, REASON_LABEL, STATE_LABEL, isDecided, ron, situation } from '../../models/dispute.model';
import { StoredImage, toRefs } from '../../models/media.model';
import { Order, OrderStatus } from '../../models/order.model';
import { AuthService } from '../../services/auth.service';
import { DialogService } from '../../services/dialog.service';
import { DisputeService } from '../../services/dispute.service';
import { isUnanswered } from '../../services/idempotent-http';
import { OrderService } from '../../services/order.service';
import { ToastService } from '../../services/toast.service';
import { EmptyStateComponent } from '../shared/empty-state/empty-state.component';
import { OrderTimelineComponent } from '../shared/order-timeline/order-timeline.component';
import { PhotoGalleryComponent } from '../shared/photo-gallery/photo-gallery.component';
import { PhotoUploaderComponent } from '../shared/photo-uploader/photo-uploader.component';
import { DecideDisputeComponent } from './decide-dispute.component';
import { ReportProblemComponent } from './report-problem.component';

const ROLE = { BUYER: 'buyer', SELLER: 'seller', ADMIN: 'Wovely' } as const;

/**
 * A problem with an order (PLAN.md 9.2), one page for the buyer, the seller and admins. The server's `actions` decide
 * what is offered. The conversation is drawn as one thread in two dyes; a decision finishes it with a selvedge.
 */
@Component({
  selector: 'app-dispute',
  imports: [DatePipe, DecimalPipe, RouterLink, ReactiveFormsModule, EmptyStateComponent, OrderTimelineComponent, PhotoGalleryComponent,
    PhotoUploaderComponent, DecideDisputeComponent, ReportProblemComponent],
  templateUrl: './dispute.component.html',
  styleUrl: './dispute.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DisputeComponent implements OnInit {
  private route = inject(ActivatedRoute);
  private disputes = inject(DisputeService);
  private orders = inject(OrderService);
  private auth = inject(AuthService);
  private dialog = inject(DialogService);
  private toast = inject(ToastService);
  private destroyRef = inject(DestroyRef);

  private orderId = '';
  /** Counts looks and changes: the answer to an older look is dropped. */
  private latest = 0;
  readonly page = signal<'loading' | 'ready' | 'missing' | 'failed'>('loading');
  readonly order = signal<Order | null>(null);
  readonly dispute = signal<Dispute | null>(null);
  readonly busy = signal(false);

  readonly text = new FormControl('', { nonNullable: true });
  protected readonly draft = new FormGroup({ text: this.text });
  readonly photos = signal<StoredImage[]>([]);
  readonly uploading = signal(false);
  readonly tried = signal(false);

  protected readonly maxPhotos = MAX_EVIDENCE_PHOTOS;
  protected readonly reasonLabel = REASON_LABEL;
  protected readonly stateLabel = STATE_LABEL;
  protected readonly role = ROLE;
  protected readonly ron = ron;

  readonly now = computed(() => { const d = this.dispute(); return d && situation(d); });
  readonly decided = computed(() => isDecided(this.dispute()?.state));
  readonly isBuyer = computed(() => this.order()?.buyerId === this.auth.user()?.id);
  readonly reasons = computed(() => this.order()?.dispute?.reasons ?? []);
  /** The earliest moment a parcel on its way counts as missing. */
  readonly missingFrom = computed(() => this.order()?.status === OrderStatus.SHIPPED ? this.order()?.dispute?.openableFrom ?? null : null);
  readonly back = computed(() => {
    const viewer = this.dispute()?.viewer ?? (this.isBuyer() ? 'BUYER' : this.auth.user()?.id === this.order()?.sellerId ? 'SELLER' : 'ADMIN');
    if (viewer === 'SELLER') return { label: 'Your orders', link: '/seller/orders', query: {} };
    if (viewer === 'ADMIN') return { label: 'Disputes', link: '/admin', query: { tab: 'disputes' } };
    const past = ['DELIVERED', 'COMPLETED', 'CANCELLED', 'REFUNDED'].includes(this.order()?.status ?? '');
    return { label: 'Your orders', link: '/cart', query: { tab: past ? 'history' : 'shipped' } };
  });

  ngOnInit(): void {
    // a notification can lead from one dispute to another without leaving the page
    this.route.paramMap.pipe(takeUntilDestroyed(this.destroyRef)).subscribe((params) => {
      this.orderId = params.get('id') ?? '';
      this.clearDraft();
      this.page.set('loading');
      this.load();
    });
  }

  can(action: DisputeAction): boolean {
    return this.dispute()?.actions.includes(action) ?? false;
  }

  /** Both at once: an order without a dispute answers 404 on the second and still has a page. */
  load(): void {
    const id = this.orderId;
    const look = ++this.latest;
    forkJoin({
      order: this.orders.getOrderById(id),
      dispute: this.disputes.get(id).pipe(catchError((e: unknown) => (status(e) === 404 ? of(null) : throwError(() => e)))),
    }).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: ({ order, dispute }) => {
        if (look !== this.latest) return;
        this.order.set(order);
        this.dispute.set(dispute);
        this.page.set('ready');
      },
      error: (e: unknown) => {
        if (look !== this.latest) return;
        if (this.page() === 'ready') this.toast.apiError(e, 'The latest messages couldn’t be loaded.');
        else this.page.set([403, 404].includes(status(e)) ? 'missing' : 'failed');
      },
    });
  }

  retry(): void {
    this.page.set('loading');
    this.load();
  }

  report(request: OpenDisputeRequest): void {
    this.run(this.disputes.open(this.orderId, request), 'Problem reported.', 'The problem wasn’t reported. Try again.');
  }

  send(contest: boolean): void {
    this.tried.set(true);
    const text = this.text.value.trim();
    if (this.busy() || this.uploading() || !text || this.photos().some((p) => !p.alt.trim())) return;
    const photos = toRefs(this.photos());
    if (contest) {
      this.run(this.disputes.contest(this.orderId, text, photos), 'Contested. Wovely decides now.', 'Your answer wasn’t sent. Try again.', true);
    } else {
      this.run(this.disputes.message(this.orderId, text, photos), 'Message sent.', 'Your message wasn’t sent. Try again.', true);
    }
  }

  async refund(): Promise<void> {
    const d = this.dispute();
    if (!d || !(await this.dialog.confirm({
      title: `Refund ${ron(d.refundableCents)}?`,
      message: `${d.buyerName} gets the money back and the dispute ends. You can’t undo this.${this.unsent()}`,
      confirmLabel: `Refund ${ron(d.refundableCents)}`, danger: true,
    }))) return;
    this.run(this.disputes.refund(this.orderId), 'Refunded.', 'The refund wasn’t made. Try again.');
  }

  async withdraw(): Promise<void> {
    const d = this.dispute();
    if (!d || !(await this.dialog.confirm({
      title: 'Withdraw the dispute?',
      message: `The order continues where it was, without a refund.${this.unsent()}`,
      confirmLabel: 'Withdraw', cancelLabel: 'Keep it open',
    }))) return;
    this.run(this.disputes.withdraw(this.orderId), 'Dispute withdrawn.', 'The dispute wasn’t withdrawn. Try again.');
  }

  async decide(decision: DecisionRequest): Promise<void> {
    const d = this.dispute();
    if (!d) return;
    const share = Math.round((decision.refundAmount ?? 0) * 100);
    const what = {
      REFUNDED: `${d.buyerName} gets ${ron(d.refundableCents)} back.`,
      SELLER_PAID: `${d.sellerName} is paid ${ron(d.refundableCents)}.`,
      SPLIT: `${d.buyerName} gets ${ron(share)} back and ${d.sellerName} is paid ${ron(d.refundableCents - share)}.`,
    }[decision.outcome];
    if (!(await this.dialog.confirm({ title: 'Make this decision?', message: `${what} This is final.`, confirmLabel: 'Decide' }))) return;
    this.run(this.disputes.decide(this.orderId, decision), 'Decided. Both sides are told.', 'The decision wasn’t saved. Try again.');
  }

  private run(change: Observable<Dispute>, done: string, failed: string, sendsDraft = false): void {
    const id = this.orderId;
    this.busy.set(true);
    change.subscribe({
      next: (dispute) => {
        this.busy.set(false);
        this.toast.success(done);
        if (id !== this.orderId) return;
        this.dispute.set(dispute);
        if (sendsDraft) this.clearDraft();
        this.load(); // the order moved too
      },
      error: (e: unknown) => {
        this.busy.set(false);
        if (isUnanswered(e)) this.toast.error('We lost the connection. Check below whether it went through before you try again.');
        else this.toast.apiError(e, failed);
        // whatever was refused was based on an old page; what you wrote stays
        if (id === this.orderId && (isUnanswered(e) || status(e) === 409)) this.load();
      },
    });
  }

  private unsent(): string {
    return this.text.value.trim() || this.photos().length ? ' The message you are writing won’t be sent.' : '';
  }

  private clearDraft(): void {
    this.text.reset();
    this.photos.set([]);
    this.tried.set(false);
  }
}

const status = (e: unknown): number => (e instanceof HttpErrorResponse ? e.status : 0);
