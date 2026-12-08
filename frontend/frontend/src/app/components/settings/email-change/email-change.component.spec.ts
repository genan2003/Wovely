import { TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { of, throwError } from 'rxjs';
import { provideTestDefaults } from '../../../../testing/test-providers';
import { AuthService } from '../../../services/auth.service';
import { ToastService } from '../../../services/toast.service';
import { EmailChangeComponent } from './email-change.component';

describe('EmailChangeComponent', () => {
  const auth = {
    user: signal({ id: 'u', username: 'mara', email: 'mara@w.ro', roles: [], emailVerified: true }),
    emailVerified: signal(true),
    changeEmail: vi.fn(),
  };
  const toast = { success: vi.fn(), apiError: vi.fn() };

  function setup() {
    TestBed.configureTestingModule({
      imports: [EmailChangeComponent],
      providers: [...provideTestDefaults(), { provide: AuthService, useValue: auth }, { provide: ToastService, useValue: toast }],
    });
    const fixture = TestBed.createComponent(EmailChangeComponent);
    fixture.detectChanges();
    return { fixture, el: fixture.nativeElement as HTMLElement };
  }

  function fill(el: HTMLElement, email: string, password: string) {
    for (const [id, v] of [['new-email', email], ['email-password', password]]) {
      const input = el.querySelector('#' + id) as HTMLInputElement;
      input.value = v;
      input.dispatchEvent(new Event('input'));
    }
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
  }

  beforeEach(() => {
    auth.changeEmail.mockReset();
    toast.apiError.mockReset();
  });

  it('shows the current address and whether it is confirmed', () => {
    const { el } = setup();
    expect(el.textContent).toContain('mara@w.ro');
    expect(el.textContent).toContain('Confirmed');
  });

  it('asks for the new address and the current password, then says where the link went', () => {
    auth.changeEmail.mockReturnValue(of({ message: 'ok' }));
    const { fixture, el } = setup();
    fill(el, 'new@w.ro', 'secret');
    fixture.detectChanges();
    expect(auth.changeEmail).toHaveBeenCalledWith('new@w.ro', 'secret');
    expect(el.querySelector('[role="status"]')?.textContent).toContain('new@w.ro');
    expect(el.textContent).toContain('Until then, mara@w.ro stays');
  });

  it('checks both fields first', () => {
    const { fixture, el } = setup();
    fill(el, 'nope', '');
    fixture.detectChanges();
    expect(auth.changeEmail).not.toHaveBeenCalled();
    expect(el.querySelectorAll('.field-error').length).toBe(2);
  });

  it('reports a wrong password from the server', () => {
    const err = new HttpErrorResponse({ status: 400, error: { message: 'Your current password is not correct' } });
    auth.changeEmail.mockReturnValue(throwError(() => err));
    const { fixture, el } = setup();
    fill(el, 'new@w.ro', 'wrong');
    fixture.detectChanges();
    expect(toast.apiError).toHaveBeenCalledWith(err, 'Your email address could not be changed');
  });
});
