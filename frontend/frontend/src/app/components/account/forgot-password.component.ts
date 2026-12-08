import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { AuthService } from '../../services/auth.service';

/**
 * "Forgot your password?" (PLAN.md 9.1). The answer is the same whether or not the address has an account, so the page
 * never tells anyone who is registered.
 */
@Component({
  selector: 'app-forgot-password',
  imports: [ReactiveFormsModule, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  styleUrl: './account-page.css',
  template: `
    <div class="auth">
      <h1>Forgot your password?</h1>
      <p class="lede">We’ll email you a link to choose a new one.</p>

      @if (sentTo(); as address) {
        <div class="alert alert-success" role="status">
          If an account uses {{ address }}, we have sent it a link. It works once, for 30 minutes.
          Nothing there? Check the spam folder, or try again in a minute.
        </div>
      } @else {
        <form [formGroup]="form" (ngSubmit)="submit()" novalidate>
          <div class="field">
            <label for="forgot-email" class="form-label">Email address</label>
            <input type="email" class="form-control" id="forgot-email" formControlName="email" autocomplete="email"
                   [attr.aria-invalid]="showError()" [attr.aria-describedby]="showError() ? 'forgot-email-error' : null" />
            @if (showError()) {
              <p class="field-error" id="forgot-email-error">Enter the email address of your account.</p>
            }
          </div>
          <button class="btn btn-primary" [disabled]="sending()">{{ sending() ? 'Sending…' : 'Email me a link' }}</button>
        </form>
      }
      <p class="switch">Remembered it? <a routerLink="/login">Log in</a></p>
    </div>
  `,
})
export class ForgotPasswordComponent {
  private auth = inject(AuthService);
  protected readonly form = inject(NonNullableFormBuilder).group({
    email: ['', [Validators.required, Validators.email]],
  });
  protected readonly sending = signal(false);
  protected readonly sentTo = signal<string | null>(null);
  private readonly submitted = signal(false);

  protected showError(): boolean {
    return this.submitted() && this.form.invalid;
  }

  protected submit(): void {
    this.submitted.set(true);
    if (this.form.invalid) return;
    const email = this.form.getRawValue().email.trim();
    this.sending.set(true);
    // Errors (rate limit, network) get the same message: the page must not reveal anything either way
    const done = () => {
      this.sending.set(false);
      this.sentTo.set(email);
    };
    this.auth.forgotPassword(email).subscribe({ next: done, error: done });
  }
}
