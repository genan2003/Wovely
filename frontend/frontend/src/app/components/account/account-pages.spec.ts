import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { of, throwError } from 'rxjs';
import { HttpErrorResponse } from '@angular/common/http';
import { signal, Type } from '@angular/core';
import { provideTestDefaults } from '../../../testing/test-providers';
import { AuthService } from '../../services/auth.service';
import { VerifyEmailComponent } from './verify-email.component';
import { ForgotPasswordComponent } from './forgot-password.component';
import { ResetPasswordComponent } from './reset-password.component';

const auth = {
  verifyEmail: vi.fn(), forgotPassword: vi.fn(), resetPassword: vi.fn(),
  isLoggedIn: signal(false), user: signal(null), accessToken: () => null,
};

function mount<T>(component: Type<T>, token: string | null = 'tok') {
  TestBed.configureTestingModule({
    imports: [component],
    providers: [
      ...provideTestDefaults(),
      { provide: AuthService, useValue: auth },
      { provide: ActivatedRoute, useValue: { snapshot: { queryParamMap: convertToParamMap(token ? { token } : {}) } } },
    ],
  });
  const fixture = TestBed.createComponent(component);
  fixture.detectChanges();
  return { fixture, el: fixture.nativeElement as HTMLElement };
}

const bad = new HttpErrorResponse({ status: 400, error: { message: 'This link is invalid or has expired. Ask for a new one.' } });

describe('VerifyEmailComponent', () => {
  beforeEach(() => auth.verifyEmail.mockReset());

  it('confirms the address from the link and says so', () => {
    auth.verifyEmail.mockReturnValue(of({ emailVerified: true, email: 'm@w.ro' }));
    const { el } = mount(VerifyEmailComponent);
    expect(auth.verifyEmail).toHaveBeenCalledWith('tok');
    expect(el.querySelector('h1')?.textContent).toContain('Your email address is confirmed');
    expect(el.textContent).toContain('m@w.ro');
  });

  it('explains an expired or used link and how to get a new one', () => {
    auth.verifyEmail.mockReturnValue(throwError(() => bad));
    const { el } = mount(VerifyEmailComponent);
    expect(el.querySelector('[role="alert"]')?.textContent).toContain('invalid or has expired');
  });

  it('without a token asks for nothing', () => {
    const { el } = mount(VerifyEmailComponent, null);
    expect(auth.verifyEmail).not.toHaveBeenCalled();
    expect(el.querySelector('[role="alert"]')?.textContent).toContain('This link is incomplete');
  });
});

describe('ForgotPasswordComponent', () => {
  beforeEach(() => auth.forgotPassword.mockReset());

  it('sends the address and shows the same answer whatever it was', () => {
    auth.forgotPassword.mockReturnValue(of({ message: 'x' }));
    const { fixture, el } = mount(ForgotPasswordComponent, null);
    const input = el.querySelector('#forgot-email') as HTMLInputElement;
    input.value = 'm@w.ro';
    input.dispatchEvent(new Event('input'));
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    fixture.detectChanges();
    expect(auth.forgotPassword).toHaveBeenCalledWith('m@w.ro');
    expect(el.querySelector('[role="status"]')?.textContent).toContain('If an account uses m@w.ro');
  });

  it('checks the address before sending', () => {
    const { fixture, el } = mount(ForgotPasswordComponent, null);
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    fixture.detectChanges();
    expect(auth.forgotPassword).not.toHaveBeenCalled();
    expect(el.querySelector('.field-error')?.textContent).toContain('Enter the email address');
  });
});

describe('ResetPasswordComponent', () => {
  beforeEach(() => auth.resetPassword.mockReset());

  function fill(el: HTMLElement, a: string, b: string) {
    for (const [id, v] of [['new-password', a], ['confirm-password', b]]) {
      const input = el.querySelector('#' + id) as HTMLInputElement;
      input.value = v;
      input.dispatchEvent(new Event('input'));
    }
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
  }

  it('needs two matching passwords of at least 6 characters', () => {
    const { fixture, el } = mount(ResetPasswordComponent);
    fill(el, 'abc', 'abc');
    fixture.detectChanges();
    expect(el.textContent).toContain('at least 6 characters');
    fill(el, 'secret123', 'secret124');
    fixture.detectChanges();
    expect(el.textContent).toContain('The passwords don’t match');
    expect(auth.resetPassword).not.toHaveBeenCalled();
  });

  it('sets the new password and points to the login', () => {
    auth.resetPassword.mockReturnValue(of({ message: 'ok' }));
    const { fixture, el } = mount(ResetPasswordComponent);
    fill(el, 'secret123', 'secret123');
    fixture.detectChanges();
    expect(auth.resetPassword).toHaveBeenCalledWith('tok', 'secret123');
    expect(el.querySelector('[role="status"]')?.textContent).toContain('Your password is changed');
    expect(el.querySelector('a[href="/login"]')).not.toBeNull();
  });

  it('shows why a link no longer works, with a way to ask again', () => {
    auth.resetPassword.mockReturnValue(throwError(() => bad));
    const { fixture, el } = mount(ResetPasswordComponent);
    fill(el, 'secret123', 'secret123');
    fixture.detectChanges();
    expect(el.querySelector('[role="alert"]')?.textContent).toContain('invalid or has expired');
    expect(el.querySelector('a[href="/forgot-password"]')).not.toBeNull();
  });
});
