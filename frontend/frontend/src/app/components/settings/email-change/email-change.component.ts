import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { AuthService } from '../../../services/auth.service';
import { ToastService } from '../../../services/toast.service';

/** Change of email in Settings (PLAN.md 9.1): the new address gets a link; the old one stays until it is used. */
@Component({
  selector: 'app-email-change',
  imports: [ReactiveFormsModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h2 id="email-title">Email address</h2>
    <p class="current">
      {{ email() }}
      @if (auth.emailVerified()) {
        <span class="badge-state badge-state--ok"><i class="bi bi-check2" aria-hidden="true"></i> Confirmed</span>
      } @else {
        <span class="badge-state badge-state--wait">Not confirmed yet</span>
      }
    </p>

    @if (pendingTo(); as address) {
      <div class="alert alert-info" role="status">
        We sent a link to {{ address }}. Your address changes when you open it. Until then, {{ email() }} stays.
      </div>
    }

    <form [formGroup]="form" (ngSubmit)="submit()" aria-labelledby="email-title" novalidate>
      <div class="row g-3">
        <div class="col-md-6">
          <label for="new-email" class="form-label">New email address</label>
          <input id="new-email" type="email" class="form-control" formControlName="newEmail" autocomplete="email"
                 [attr.aria-invalid]="error('newEmail')" [attr.aria-describedby]="error('newEmail') ? 'new-email-error' : null">
          @if (error('newEmail')) {
            <p class="field-error" id="new-email-error">Enter a valid email address.</p>
          }
        </div>
        <div class="col-md-6">
          <label for="email-password" class="form-label">Current password</label>
          <input id="email-password" type="password" class="form-control" formControlName="currentPassword"
                 autocomplete="current-password" [attr.aria-invalid]="error('currentPassword')"
                 [attr.aria-describedby]="error('currentPassword') ? 'email-password-error' : null">
          @if (error('currentPassword')) {
            <p class="field-error" id="email-password-error">Enter your current password.</p>
          }
        </div>
      </div>
      <div class="settings-actions">
        <button type="submit" class="btn btn-outline-primary" [disabled]="sending()">
          {{ sending() ? 'Sending…' : 'Send a confirmation link' }}
        </button>
      </div>
    </form>
  `,
  styles: `
    .current { display: flex; flex-wrap: wrap; align-items: center; gap: var(--wv-space-2); font-weight: 600; }
    .badge-state { padding: 0.1rem 0.6rem; border-radius: var(--wv-radius-pill); font-size: var(--wv-text-xs); font-weight: 600; }
    .badge-state--ok { background: var(--wv-eco-bg); color: var(--wv-eco); }
    .badge-state--wait { background: var(--wv-warning-bg); color: var(--wv-warning); }
    .field-error { margin: var(--wv-space-1) 0 0; font-size: var(--wv-text-sm); color: var(--wv-danger); }
    .settings-actions { display: flex; justify-content: flex-end; margin-top: var(--wv-space-4); }
  `,
})
export class EmailChangeComponent {
  protected readonly auth = inject(AuthService);
  private toast = inject(ToastService);

  protected readonly email = computed(() => this.auth.user()?.email ?? '');
  protected readonly form = inject(NonNullableFormBuilder).group({
    newEmail: ['', [Validators.required, Validators.email, Validators.maxLength(50)]],
    currentPassword: ['', Validators.required],
  });
  protected readonly sending = signal(false);
  protected readonly pendingTo = signal<string | null>(null);
  private readonly submitted = signal(false);

  protected error(field: 'newEmail' | 'currentPassword'): boolean {
    return this.submitted() && this.form.controls[field].invalid;
  }

  protected submit(): void {
    this.submitted.set(true);
    if (this.form.invalid) return;
    const { newEmail, currentPassword } = this.form.getRawValue();
    this.sending.set(true);
    this.auth.changeEmail(newEmail.trim(), currentPassword).subscribe({
      next: () => {
        this.sending.set(false);
        this.pendingTo.set(newEmail.trim());
        this.form.reset();
        this.submitted.set(false);
      },
      error: (err) => {
        this.sending.set(false);
        this.toast.apiError(err, 'Your email address could not be changed');
      },
    });
  }
}
