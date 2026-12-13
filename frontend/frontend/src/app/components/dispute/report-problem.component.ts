import { ChangeDetectionStrategy, Component, OnInit, input, output, signal } from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { DisputeReason, MAX_EVIDENCE_PHOTOS, OpenDisputeRequest } from '../../models/dispute.model';
import { StoredImage, toRefs } from '../../models/media.model';
import { PhotoUploaderComponent } from '../shared/photo-uploader/photo-uploader.component';

const CHOICE: Record<DisputeReason, { label: string; hint: string }> = {
  NOT_RECEIVED: { label: 'It never arrived', hint: 'The parcel is late, or marked as delivered and you don’t have it.' },
  NOT_AS_DESCRIBED: { label: 'It’s not as described', hint: 'It’s broken, or different from the listing.' },
  RETURN_DENIED: { label: 'My return was denied', hint: 'You sent it back and the maker refused the refund.' },
  OTHER: { label: 'Something else', hint: '' },
};

/** "Report a problem" (PLAN.md 9.2): what is wrong, in the buyer's words, with photos. Offers only the reasons the server allows now. */
@Component({
  selector: 'app-report-problem',
  imports: [ReactiveFormsModule, PhotoUploaderComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <form [formGroup]="form" (ngSubmit)="submit()" novalidate>
      <fieldset class="reasons" [attr.aria-describedby]="missing('reason') ? 'reason-error' : null">
        <legend>What is wrong?</legend>
        @for (r of reasons(); track r) {
          <label class="reason">
            <input type="radio" class="form-check-input" formControlName="reason" [value]="r" />
            <span><strong>{{ choice[r].label }}</strong><small>{{ choice[r].hint }}</small></span>
          </label>
        }
        @if (missing('reason')) { <p class="error" id="reason-error">Choose what is wrong.</p> }
      </fieldset>

      <div>
        <label class="form-label" for="problem">Describe the problem</label>
        <textarea id="problem" class="form-control" rows="5" maxlength="2000" formControlName="text"
          [attr.aria-invalid]="missing('text') ? 'true' : null" [attr.aria-describedby]="missing('text') ? 'problem-error' : 'problem-hint'"></textarea>
        @if (missing('text')) { <p class="error" id="problem-error">Describe the problem, so that {{ sellerName() }} can answer.</p> }
        @else { <p class="hint" id="problem-hint">{{ sellerName() }} and Wovely read this.</p> }
      </div>

      <app-photo-uploader purpose="DISPUTE" label="Photos, if they help" [max]="maxPhotos" [cover]="false"
        hint="Date and location are removed from every photo, so write them down if they matter." example="e.g. The torn seam next to a ruler"
        [showErrors]="tried()" [(images)]="photos" (busyChange)="uploading.set($event)" />

      <p class="hint">{{ sellerName() }} is asked to refund you or to answer. If they don’t do it in time, Wovely decides.</p>
      <button type="submit" class="btn btn-primary" [disabled]="busy() || uploading()">
        {{ uploading() ? 'Waiting for the photos…' : 'Report the problem' }}
      </button>
    </form>
  `,
  styles: `
    form { display: grid; gap: var(--wv-space-5); max-width: 42rem; justify-items: start; }
    form > * { width: 100%; margin: 0; }
    form > button { width: auto; }
    .reasons { border: 0; padding: 0; margin: 0; display: grid; gap: var(--wv-space-2); min-width: 0; }
    .reasons legend { float: none; font-size: var(--wv-text-md); font-weight: 600; margin-bottom: var(--wv-space-2); }
    .reason {
      display: flex; gap: var(--wv-space-3); align-items: flex-start; padding: var(--wv-space-3) var(--wv-space-4);
      background: var(--wv-surface); border: 1px solid var(--wv-line); border-radius: var(--wv-radius-m); cursor: pointer;
    }
    .reason:has(input:checked) { border-color: var(--wv-primary); background: var(--wv-surface-raised); }
    .reason input { flex: none; margin-top: 0.3rem; }
    .reason small { display: block; font-size: var(--wv-text-sm); color: var(--wv-ink-soft); }
    .hint { margin: var(--wv-space-1) 0 0; font-size: var(--wv-text-sm); color: var(--wv-ink-soft); }
    .error { margin: var(--wv-space-1) 0 0; font-size: var(--wv-text-sm); color: var(--wv-danger); }
  `,
})
export class ReportProblemComponent implements OnInit {
  readonly reasons = input.required<DisputeReason[]>();
  readonly sellerName = input.required<string>();
  readonly busy = input(false);
  readonly report = output<OpenDisputeRequest>();

  protected readonly choice = CHOICE;
  protected readonly maxPhotos = MAX_EVIDENCE_PHOTOS;
  readonly form = new FormGroup({
    reason: new FormControl<DisputeReason | null>(null, Validators.required),
    text: new FormControl('', { nonNullable: true, validators: [Validators.required, Validators.pattern(/\S/)] }),
  });
  readonly photos = signal<StoredImage[]>([]);
  readonly uploading = signal(false);
  readonly tried = signal(false);

  ngOnInit(): void {
    if (this.reasons().length === 1) this.form.controls.reason.setValue(this.reasons()[0]);
  }

  protected missing(field: 'reason' | 'text'): boolean {
    return this.tried() && this.form.controls[field].invalid;
  }

  submit(): void {
    this.tried.set(true);
    const { reason, text } = this.form.getRawValue();
    if (this.busy() || this.uploading() || this.form.invalid || !reason || this.photos().some((p) => !p.alt.trim())) return;
    this.report.emit({ reason, text: text.trim(), photos: toRefs(this.photos()) });
  }
}
