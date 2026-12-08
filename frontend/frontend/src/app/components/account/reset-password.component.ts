import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { AuthService } from '../../services/auth.service';
import { apiErrorMessage } from '../../services/toast.service';

/** Opens from the emailed link `/reset-password?token=…` (PLAN.md 9.1). */
@Component({
  selector: 'app-reset-password',
  imports: [ReactiveFormsModule, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  styleUrl: './account-page.css',
  template: `
    <div class="auth">
      <h1>Choose a new password</h1>
      @if (done()) {
        <div class="alert alert-success" role="status">
          Your password is changed, and every device that was signed in has been signed out.
        </div>
        <a class="btn btn-primary" routerLink="/login">Log in</a>
      } @else {
        <p class="lede">This signs you out everywhere else.</p>
        @if (error(); as message) {
          <div class="alert alert-danger" role="alert">
            {{ message }} <a routerLink="/forgot-password">Ask for a new link</a>
          </div>
        }
        <form [formGroup]="form" (ngSubmit)="submit()" novalidate>
          <div class="field">
            <label for="new-password" class="form-label">New password</label>
            <input type="password" class="form-control" id="new-password" formControlName="password"
                   autocomplete="new-password" aria-describedby="new-password-hint"
                   [attr.aria-invalid]="submitted() && form.controls.password.invalid" />
            <p class="hint" id="new-password-hint">At least 6 characters.</p>
            @if (submitted() && form.controls.password.invalid) {
              <p class="field-error">Use at least 6 characters (40 at most).</p>
            }
          </div>
          <div class="field">
            <label for="confirm-password" class="form-label">Type it again</label>
            <input type="password" class="form-control" id="confirm-password" formControlName="confirm"
                   autocomplete="new-password" [attr.aria-invalid]="submitted() && mismatch()" />
            @if (submitted() && mismatch()) {
              <p class="field-error">The passwords don’t match.</p>
            }
          </div>
          <button class="btn btn-primary" [disabled]="saving() || !token">{{ saving() ? 'Saving…' : 'Save the new password' }}</button>
        </form>
      }
    </div>
  `,
})
export class ResetPasswordComponent {
  private auth = inject(AuthService);
  protected readonly token = inject(ActivatedRoute).snapshot.queryParamMap.get('token');
  protected readonly form = inject(NonNullableFormBuilder).group({
    password: ['', [Validators.required, Validators.minLength(6), Validators.maxLength(40)]],
    confirm: [''],
  });
  protected readonly submitted = signal(false);
  protected readonly saving = signal(false);
  protected readonly done = signal(false);
  protected readonly error = signal<string | null>(this.token ? null : 'This link is incomplete.');

  protected mismatch(): boolean {
    const { password, confirm } = this.form.getRawValue();
    return password !== confirm;
  }

  protected submit(): void {
    this.submitted.set(true);
    if (this.form.invalid || this.mismatch() || !this.token) return;
    this.saving.set(true);
    this.auth.resetPassword(this.token, this.form.getRawValue().password).subscribe({
      next: () => {
        this.saving.set(false);
        this.done.set(true);
      },
      error: (err) => {
        this.saving.set(false);
        this.error.set(apiErrorMessage(err, 'This link is invalid or has expired.'));
      },
    });
  }
}
