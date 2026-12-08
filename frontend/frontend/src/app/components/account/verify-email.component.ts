import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { AuthService } from '../../services/auth.service';
import { apiErrorMessage } from '../../services/toast.service';

type State = 'checking' | 'done' | 'failed';

/** Opens from the emailed link `/verify-email?token=…` (PLAN.md 9.1) and confirms the address straight away. */
@Component({
  selector: 'app-verify-email',
  imports: [RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  styleUrl: './account-page.css',
  template: `
    <div class="auth" aria-live="polite">
      @switch (state()) {
        @case ('checking') {
          <h1>Confirming your address…</h1>
        }
        @case ('done') {
          <span class="seal" aria-hidden="true"><i class="bi bi-check2"></i></span>
          <h1>Your email address is confirmed</h1>
          <p class="lede">You can now check out and publish listings with {{ email() }}.</p>
          <a class="btn btn-primary" [routerLink]="auth.isLoggedIn() ? '/products' : '/login'">
            {{ auth.isLoggedIn() ? 'Back to the shop' : 'Log in' }}
          </a>
        }
        @case ('failed') {
          <span class="seal seal--problem" aria-hidden="true"><i class="bi bi-x-lg"></i></span>
          <h1>We couldn’t confirm this address</h1>
          <p class="lede" role="alert">{{ error() }}</p>
          <p class="hint">Signed in? The banner at the top of the page sends a new link.</p>
          <a class="btn btn-outline-primary" routerLink="/login">Log in</a>
        }
      }
    </div>
  `,
})
export class VerifyEmailComponent {
  protected readonly auth = inject(AuthService);
  protected readonly state = signal<State>('checking');
  protected readonly email = signal('');
  protected readonly error = signal('');

  constructor() {
    const token = inject(ActivatedRoute).snapshot.queryParamMap.get('token');
    if (!token) {
      this.fail('This link is incomplete. Open it again from the email, or ask for a new one.');
      return;
    }
    this.auth.verifyEmail(token).subscribe({
      next: (res) => {
        this.email.set(res.email);
        this.state.set('done');
      },
      error: (err) => this.fail(apiErrorMessage(err, 'This link is invalid or has expired. Ask for a new one.')),
    });
  }

  private fail(message: string): void {
    this.error.set(message);
    this.state.set('failed');
  }
}
