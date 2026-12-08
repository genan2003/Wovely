import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { AuthService } from '../../../services/auth.service';
import { ToastService } from '../../../services/toast.service';

/** Under the header while the signed-in user's address is unconfirmed (PLAN.md 9.1). */
@Component({
  selector: 'app-verify-email-banner',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (show()) {
      <aside class="banner" aria-labelledby="verify-banner-text">
        <i class="bi bi-envelope-check banner__icon" aria-hidden="true"></i>
        <p id="verify-banner-text" class="banner__text">
          Confirm <strong>{{ email() }}</strong> to check out and publish listings. The link is in your inbox.
        </p>
        <button type="button" class="btn btn-sm btn-outline-primary banner__action" [disabled]="sent() || sending()"
                (click)="resend()">
          {{ sent() ? 'Link sent' : sending() ? 'Sending…' : 'Send the link again' }}
        </button>
      </aside>
    }
  `,
  styles: `
    .banner {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      gap: var(--wv-space-2) var(--wv-space-4);
      max-width: var(--wv-page-width);
      margin: var(--wv-space-3) auto 0;
      padding: var(--wv-space-3) var(--wv-space-4);
      border: 2px dashed var(--wv-warning);
      border-radius: var(--wv-radius-l);
      background: var(--wv-warning-bg);
      color: var(--wv-ink);
    }
    .banner__icon { font-size: 1.3rem; color: var(--wv-warning); }
    .banner__text { flex: 1 1 16rem; margin: 0; }
    .banner__action { white-space: nowrap; }
    @media (max-width: 40rem) { .banner { margin-inline: var(--wv-space-3); } }
  `,
})
export class VerifyEmailBannerComponent {
  private auth = inject(AuthService);
  private toast = inject(ToastService);

  protected readonly show = computed(() => this.auth.isLoggedIn() && !this.auth.emailVerified());
  protected readonly email = computed(() => this.auth.user()?.email ?? 'your email address');
  protected readonly sending = signal(false);
  protected readonly sent = signal(false);

  protected resend(): void {
    this.sending.set(true);
    this.auth.resendVerification().subscribe({
      next: () => {
        this.sending.set(false);
        this.sent.set(true);
        this.toast.success(`We sent a new link to ${this.email()}`);
      },
      error: (err) => {
        this.sending.set(false);
        this.toast.apiError(err, 'The link could not be sent. Try again in a minute.');
      },
    });
  }
}
