import { TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';
import { of } from 'rxjs';
import { provideTestDefaults } from '../../../../testing/test-providers';
import { AuthService } from '../../../services/auth.service';
import { ToastService } from '../../../services/toast.service';
import { VerifyEmailBannerComponent } from './verify-email-banner.component';

describe('VerifyEmailBannerComponent', () => {
  const emailVerified = signal(false);
  const isLoggedIn = signal(true);
  const user = signal({ id: 'u', username: 'u', email: 'mara@w.ro', roles: [], emailVerified: false });
  const auth = { emailVerified, isLoggedIn, user, resendVerification: vi.fn(() => of({ message: 'ok' })) };
  const toast = { success: vi.fn(), apiError: vi.fn() };

  function setup() {
    TestBed.configureTestingModule({
      imports: [VerifyEmailBannerComponent],
      providers: [...provideTestDefaults(), { provide: AuthService, useValue: auth }, { provide: ToastService, useValue: toast }],
    });
    const fixture = TestBed.createComponent(VerifyEmailBannerComponent);
    fixture.detectChanges();
    return { fixture, el: fixture.nativeElement as HTMLElement };
  }

  it('asks a signed-in, unconfirmed user to confirm, naming the address', () => {
    const { el } = setup();
    expect(el.textContent).toContain('mara@w.ro');
    expect(el.textContent).toContain('to check out and publish listings');
  });

  it('sends the link again on request and stops double sends', () => {
    const { fixture, el } = setup();
    const button = el.querySelector('button') as HTMLButtonElement;
    button.click();
    fixture.detectChanges();
    expect(auth.resendVerification).toHaveBeenCalledTimes(1);
    expect(toast.success).toHaveBeenCalledWith('We sent a new link to mara@w.ro');
    expect((el.querySelector('button') as HTMLButtonElement).disabled).toBe(true);
  });

  it('is gone once the address is confirmed', () => {
    const { fixture, el } = setup();
    emailVerified.set(true);
    fixture.detectChanges();
    expect(el.querySelector('aside')).toBeNull();
    emailVerified.set(false);
  });
});
