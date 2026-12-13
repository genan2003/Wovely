import { ChangeDetectionStrategy, Component, computed, input, output, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { FormControl, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { DecisionRequest, DisputeOutcome, ron } from '../../models/dispute.model';
import { centsOf } from '../../models/money';

/** An admin's decision (PLAN.md 9.2): who gets how much, and why. Emits only complete decisions; the page asks to confirm. */
@Component({
  selector: 'app-decide-dispute',
  imports: [ReactiveFormsModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <form [formGroup]="form" (ngSubmit)="submit()" novalidate>
      <fieldset [attr.aria-describedby]="tried() && !outcome() ? 'outcome-error' : null">
        <legend>Who gets the {{ all() }}?</legend>
        <label><input type="radio" class="form-check-input" formControlName="outcome" value="REFUNDED" /> Refund the buyer</label>
        <label><input type="radio" class="form-check-input" formControlName="outcome" value="SELLER_PAID" /> Pay the seller</label>
        @if (refundableCents() > 1) {
          <label><input type="radio" class="form-check-input" formControlName="outcome" value="SPLIT" /> Split it</label>
        }
        @if (tried() && !outcome()) { <p class="error" id="outcome-error">Choose who gets the money.</p> }
      </fieldset>

      @if (outcome() === 'SPLIT') {
        <div>
          <label class="form-label" for="share">For the buyer, in RON</label>
          <input id="share" class="form-control share" inputmode="decimal" autocomplete="off" formControlName="share"
            [attr.aria-invalid]="tried() && shareError() ? 'true' : null" aria-describedby="share-note" />
          <p id="share-note" [class]="tried() && shareError() ? 'error' : 'hint'">
            {{ shareError() ? (tried() ? shareError() : 'The seller gets the rest.') : 'The seller gets ' + rest() + '.' }}
          </p>
        </div>
      }

      <div>
        <label class="form-label" for="explanation">Explain it to both sides</label>
        <textarea id="explanation" class="form-control" rows="4" maxlength="2000" formControlName="explanation"
          [attr.aria-invalid]="unexplained() ? 'true' : null" [attr.aria-describedby]="unexplained() ? 'explanation-error' : null"></textarea>
        @if (unexplained()) { <p class="error" id="explanation-error">Both sides need to know why.</p> }
      </div>
      <button type="submit" class="btn btn-primary" [disabled]="busy()">Decide</button>
    </form>
  `,
  styles: `
    form { display: grid; gap: var(--wv-space-4); }
    fieldset { border: 0; padding: 0; margin: 0; display: grid; gap: var(--wv-space-2); min-width: 0; }
    legend { float: none; font-size: var(--wv-text-md); font-weight: 600; margin-bottom: var(--wv-space-1); }
    fieldset label { display: flex; gap: var(--wv-space-2); align-items: center; min-height: 2rem; cursor: pointer; }
    fieldset label input { margin: 0; }
    .share { max-width: 10rem; }
    .hint, .error { margin: var(--wv-space-1) 0 0; font-size: var(--wv-text-sm); color: var(--wv-ink-soft); }
    .error { color: var(--wv-danger); }
    button { justify-self: start; }
  `,
})
export class DecideDisputeComponent {
  readonly refundableCents = input.required<number>();
  readonly busy = input(false);
  readonly decided = output<DecisionRequest>();

  readonly form = new FormGroup({
    outcome: new FormControl<DisputeOutcome | null>(null),
    share: new FormControl('', { nonNullable: true }),
    explanation: new FormControl('', { nonNullable: true, validators: Validators.pattern(/\S/) }),
  });
  readonly tried = signal(false);
  private readonly value = toSignal(this.form.valueChanges, { initialValue: this.form.value });

  protected readonly all = computed(() => ron(this.refundableCents()));
  readonly outcome = computed(() => this.value().outcome ?? null);
  private readonly shareCents = computed(() => centsOf(this.value().share));
  protected readonly rest = computed(() => ron(this.refundableCents() - (this.shareCents() ?? 0)));
  protected readonly shareError = computed(() => {
    const cents = this.shareCents();
    if (cents === null) return 'Enter an amount with at most two decimals, for example 12.50.';
    return cents <= 0 || cents >= this.refundableCents() ? `Enter more than 0 and less than ${this.all()}.` : null;
  });
  protected readonly unexplained = computed(() => this.tried() && !this.value().explanation?.trim());

  submit(): void {
    this.tried.set(true);
    const outcome = this.outcome();
    const explanation = this.form.getRawValue().explanation.trim();
    if (this.busy() || !outcome || !explanation || (outcome === 'SPLIT' && this.shareError())) return;
    this.decided.emit(outcome === 'SPLIT' ? { outcome, refundAmount: this.shareCents()! / 100, explanation } : { outcome, explanation });
  }
}
