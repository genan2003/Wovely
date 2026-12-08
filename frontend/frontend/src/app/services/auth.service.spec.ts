import { TestBed } from '@angular/core/testing';
import { HttpTestingController } from '@angular/common/http/testing';
import { firstValueFrom } from 'rxjs';

import { AuthService } from './auth.service';
import { provideTestDefaults } from '../../testing/test-providers';
import { clearSessionCookie, setSessionCookie } from '../../testing/session-cookie';

const SIGNIN = '/api/auth/signin';
const REFRESH = '/api/auth/refresh';
const SIGNOUT = '/api/auth/signout';
const session = { id: 'b-1', username: 'mara', email: 'm@w.ro', roles: ['ROLE_USER'], accessToken: 'jwt-1', expiresInMs: 900000 };

/** PLAN.md 11.2 — no credential in web storage; the HttpOnly cookie restores the session after a reload. */
describe('AuthService', () => {
  let http: HttpTestingController;

  function setup(): AuthService {
    TestBed.configureTestingModule({ providers: provideTestDefaults() });
    http = TestBed.inject(HttpTestingController);
    return TestBed.inject(AuthService);
  }

  beforeEach(() => {
    clearSessionCookie();
    sessionStorage.clear();
    localStorage.clear();
  });

  afterEach(() => {
    http.verify();
    clearSessionCookie();
  });

  it('keeps the access token in memory only after login', () => {
    const auth = setup();
    auth.login('mara', 'pw').subscribe();
    const req = http.expectOne(SIGNIN);
    expect(req.request.withCredentials).toBe(true);
    req.flush(session);

    expect(auth.accessToken()).toBe('jwt-1');
    expect(auth.user()).toEqual({ id: 'b-1', username: 'mara', email: 'm@w.ro', roles: ['ROLE_USER'], emailVerified: true });
    const stored = JSON.stringify({ ...sessionStorage }) + JSON.stringify({ ...localStorage });
    expect(stored).not.toContain('jwt-1');
    expect(sessionStorage.length + localStorage.length).toBe(0);
  });

  it('does not call the server on start-up for a guest', async () => {
    const auth = setup();
    await expect(firstValueFrom(auth.restoreSession())).resolves.toBeNull();
    http.expectNone(REFRESH);
  });

  it('restores the session from the cookie on start-up, sending the CSRF token', async () => {
    setSessionCookie('csrf-9');
    const auth = setup();
    const restored = firstValueFrom(auth.restoreSession());

    const req = http.expectOne(REFRESH);
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toBeNull();
    expect(req.request.headers.get('X-XSRF-TOKEN')).toBe('csrf-9');
    expect(req.request.withCredentials).toBe(true);
    req.flush({ ...session, accessToken: 'jwt-2' });

    await expect(restored).resolves.toMatchObject({ id: 'b-1', username: 'mara' });
    expect(auth.accessToken()).toBe('jwt-2');
    expect(auth.isLoggedIn()).toBe(true);
  });

  it('starts signed out, without failing the app, when the cookie is no longer valid', async () => {
    setSessionCookie();
    const auth = setup();
    const restored = firstValueFrom(auth.restoreSession());
    http.expectOne(REFRESH).flush({ message: 'Invalid refresh token' }, { status: 401, statusText: 'Unauthorized' });

    await expect(restored).resolves.toBeNull();
    expect(auth.isLoggedIn()).toBe(false);
    expect(auth.accessToken()).toBeNull();
  });

  it('signs out on the server with the CSRF token and forgets the session', () => {
    const auth = setup();
    auth.login('mara', 'pw').subscribe();
    http.expectOne(SIGNIN).flush(session);
    setSessionCookie('csrf-3');

    auth.logout().subscribe();
    const req = http.expectOne(SIGNOUT);
    expect(req.request.headers.get('X-XSRF-TOKEN')).toBe('csrf-3');
    expect(req.request.withCredentials).toBe(true);
    req.flush({ message: 'Signed out' });

    expect(auth.isLoggedIn()).toBe(false);
    expect(auth.accessToken()).toBeNull();
  });

  it('still signs out locally when the server is unreachable', () => {
    setSessionCookie();
    const auth = setup();
    auth.logout().subscribe();
    http.expectOne(SIGNOUT).flush(null, { status: 0, statusText: 'Unknown Error' });
    expect(auth.isLoggedIn()).toBe(false);
  });

  it('skips the server call when there are no session cookies to revoke', () => {
    const auth = setup();
    auth.logout().subscribe();
    http.expectNone(SIGNOUT);
    expect(auth.isLoggedIn()).toBe(false);
  });

  it('wipes tokens an older version left in sessionStorage', () => {
    sessionStorage.setItem('auth-token', 'old-jwt');
    sessionStorage.setItem('auth-refresh', 'old-refresh');
    sessionStorage.setItem('auth-user', '{"id":"b-1"}');
    sessionStorage.setItem('unrelated', 'kept');
    const auth = setup();

    expect(sessionStorage.getItem('auth-token')).toBeNull();
    expect(sessionStorage.getItem('auth-refresh')).toBeNull();
    expect(sessionStorage.getItem('auth-user')).toBeNull();
    expect(sessionStorage.getItem('unrelated')).toBe('kept');
    expect(auth.isLoggedIn()).toBe(false);
  });

  // ------------------------------------------------------------------ PLAN.md 9.1

  it('knows when the signed-in email address is not confirmed yet', () => {
    const auth = setup();
    auth.login('mara', 'pw').subscribe();
    http.expectOne(SIGNIN).flush({ ...session, emailVerified: false });
    expect(auth.emailVerified()).toBe(false);
  });

  it('counts guests and older servers as verified (nothing to nag about)', () => {
    const auth = setup();
    expect(auth.emailVerified()).toBe(true);
    auth.login('mara', 'pw').subscribe();
    http.expectOne(SIGNIN).flush(session);
    expect(auth.emailVerified()).toBe(true);
  });

  it('confirms an address and, when signed in, renews the token so the new state counts at once', async () => {
    setSessionCookie();
    const auth = setup();
    auth.login('mara', 'pw').subscribe();
    http.expectOne(SIGNIN).flush({ ...session, emailVerified: false });

    const done = firstValueFrom(auth.verifyEmail('tok'));
    const verify = http.expectOne('/api/auth/verify-email');
    expect(verify.request.body).toEqual({ token: 'tok' });
    verify.flush({ message: 'ok', emailVerified: true, email: 'm@w.ro' });
    http.expectOne(REFRESH).flush({ ...session, accessToken: 'jwt-2', emailVerified: true });
    await done;

    expect(auth.emailVerified()).toBe(true);
    expect(auth.accessToken()).toBe('jwt-2');
  });

  it('confirms an address without a session too (the link may open on another device)', async () => {
    const auth = setup();
    const done = firstValueFrom(auth.verifyEmail('tok'));
    http.expectOne('/api/auth/verify-email').flush({ message: 'ok', emailVerified: true, email: 'm@w.ro' });
    await done;
    http.expectNone(REFRESH);
  });

  it('asks for a reset link, resets, resends and changes the address on the right endpoints', () => {
    const auth = setup();
    auth.forgotPassword('m@w.ro').subscribe();
    expect(http.expectOne('/api/auth/forgot-password').request.body).toEqual({ email: 'm@w.ro' });
    auth.resetPassword('tok', 'new-secret').subscribe();
    expect(http.expectOne('/api/auth/reset-password').request.body).toEqual({ token: 'tok', password: 'new-secret' });
    auth.resendVerification().subscribe();
    expect(http.expectOne('/api/user/me/verification-email').request.method).toBe('POST');
    auth.changeEmail('new@w.ro', 'pw').subscribe();
    expect(http.expectOne('/api/user/me/email').request.body).toEqual({ newEmail: 'new@w.ro', currentPassword: 'pw' });
  });
});
