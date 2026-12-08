import { TestBed } from '@angular/core/testing';
import { HttpClient, HttpErrorResponse, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router, provideRouter } from '@angular/router';
import { vi } from 'vitest';

import { authInterceptor } from './auth.interceptor';
import { AuthService } from '../services/auth.service';
import { ToastService } from '../services/toast.service';
import { clearSessionCookie, setSessionCookie } from '../../testing/session-cookie';

const API = '/api/orders/buyer/b-1';
const REFRESH = '/api/auth/refresh';
const SIGNIN = '/api/auth/signin';

describe('authInterceptor (PLAN.md 2.9, 11.2)', () => {
  let http: HttpClient;
  let backend: HttpTestingController;
  let auth: AuthService;
  let router: Router;

  beforeEach(() => {
    clearSessionCookie();
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([authInterceptor])),
        provideHttpClientTesting(),
        provideRouter([]),
      ],
    });
    http = TestBed.inject(HttpClient);
    backend = TestBed.inject(HttpTestingController);
    auth = TestBed.inject(AuthService);
    router = TestBed.inject(Router);
    vi.spyOn(router, 'navigate').mockResolvedValue(true);
    // signed in: the access token in memory, the server's cookies in the browser
    auth.login('testuser', 'pw').subscribe();
    backend.expectOne(SIGNIN).flush({ id: 'b-1', username: 'testuser', email: 't@w.ro', roles: ['ROLE_USER'], accessToken: 'old-access' });
    setSessionCookie('csrf-1');
  });

  afterEach(() => {
    backend.verify();
    clearSessionCookie();
  });

  it('adds the bearer token', () => {
    http.get(API).subscribe();
    const req = backend.expectOne(API);
    expect(req.request.headers.get('Authorization')).toBe('Bearer old-access');
    req.flush([]);
  });

  it('refreshes once on 401 from the cookie and retries with the new token', () => {
    let result: unknown;
    http.get(API).subscribe((r) => (result = r));

    backend.expectOne(API).flush(null, { status: 401, statusText: 'Unauthorized' });
    const refresh = backend.expectOne(REFRESH);
    expect(refresh.request.body).toBeNull();
    expect(refresh.request.headers.get('X-XSRF-TOKEN')).toBe('csrf-1');
    expect(refresh.request.withCredentials).toBe(true);
    refresh.flush({ accessToken: 'new-access', id: 'b-1', username: 'testuser', email: 't@w.ro', roles: [] });

    const retry = backend.expectOne(API);
    expect(retry.request.headers.get('Authorization')).toBe('Bearer new-access');
    retry.flush(['ok']);

    expect(result).toEqual(['ok']);
    expect(auth.accessToken()).toBe('new-access');
    expect(auth.user()).toEqual({ id: 'b-1', username: 'testuser', email: 't@w.ro', roles: [], emailVerified: true });
  });

  it('shares one refresh between concurrent 401s', () => {
    http.get(API).subscribe();
    http.get(API + '?again').subscribe();
    backend.match((r) => r.url.startsWith(API)).forEach((r) => r.flush(null, { status: 401, statusText: 'Unauthorized' }));

    const refreshes = backend.match(REFRESH);
    expect(refreshes.length).toBe(1);
    refreshes[0].flush({ accessToken: 'new-access', id: 'b-1', username: 'testuser', email: 't@w.ro', roles: [] });

    backend.match((r) => r.url.startsWith(API)).forEach((r) => {
      expect(r.request.headers.get('Authorization')).toBe('Bearer new-access');
      r.flush([]);
    });
  });

  it('signs out and redirects to /login when the refresh fails', () => {
    let error: any;
    http.get(API).subscribe({ error: (e) => (error = e) });
    backend.expectOne(API).flush(null, { status: 401, statusText: 'Unauthorized' });
    backend.expectOne(REFRESH).flush({ message: 'Invalid refresh token' }, { status: 401, statusText: 'Unauthorized' });

    expect(error.status).toBe(401);
    expect(auth.accessToken()).toBeNull();
    expect(auth.isLoggedIn()).toBe(false);
    expect(router.navigate).toHaveBeenCalledWith(['/login'], { queryParams: { returnUrl: '/' } });
  });

  it('signs out when the server refuses the CSRF token', () => {
    http.get(API).subscribe({ error: () => undefined });
    backend.expectOne(API).flush(null, { status: 401, statusText: 'Unauthorized' });
    backend.expectOne(REFRESH).flush({ message: 'CSRF token missing or invalid' }, { status: 403, statusText: 'Forbidden' });

    expect(auth.isLoggedIn()).toBe(false);
    expect(router.navigate).toHaveBeenCalledWith(['/login'], { queryParams: { returnUrl: '/' } });
  });

  it('does not try to refresh without session cookies or for auth calls', () => {
    clearSessionCookie();
    http.get(API).subscribe({ error: () => undefined });
    backend.expectOne(API).flush(null, { status: 401, statusText: 'Unauthorized' });
    backend.expectNone(REFRESH);

    setSessionCookie('csrf-1');
    http.post(SIGNIN, {}).subscribe({ error: () => undefined });
    backend.expectOne(SIGNIN).flush(null, { status: 401, statusText: 'Unauthorized' });
    backend.expectNone(REFRESH);
  });

  it('ends the session on a 401 when there is no refresh cookie to try (PLAN.md 5.1)', () => {
    clearSessionCookie();
    http.get(API).subscribe({ error: () => undefined });
    backend.expectOne(API).flush(null, { status: 401, statusText: 'Unauthorized' });

    expect(auth.accessToken()).toBeNull();
    expect(auth.isLoggedIn()).toBe(false);
    expect(router.navigate).toHaveBeenCalledWith(['/login'], { queryParams: { returnUrl: '/' } });
    expect(TestBed.inject(ToastService).toasts().map((t) => t.message)).toEqual([
      'Your session has expired. Log in to continue.',
    ]);
  });

  it('leaves anonymous 401s alone: there is no session to end', () => {
    auth.clearSession();
    clearSessionCookie();
    http.get(API).subscribe({ error: () => undefined });
    backend.expectOne(API).flush(null, { status: 401, statusText: 'Unauthorized' });

    expect(router.navigate).not.toHaveBeenCalled();
    expect(TestBed.inject(ToastService).toasts()).toEqual([]);
  });

  it('announces a 403 with the server message and passes the error on (PLAN.md 5.1)', () => {
    let error: unknown;
    http.get(API).subscribe({ error: (e) => (error = e) });
    backend.expectOne(API).flush({ message: 'Not your order' }, { status: 403, statusText: 'Forbidden' });
    backend.expectNone(REFRESH);

    const toast = TestBed.inject(ToastService);
    expect(toast.toasts().map((t) => t.message)).toEqual(['Not your order']);
    expect((error as HttpErrorResponse).status).toBe(403);

    // A component handling the same failure must not show a second notification
    toast.apiError(error, 'fallback');
    expect(toast.toasts().length).toBe(1);
  });

  it('passes other errors through without a notification', () => {
    let error: unknown;
    http.get(API).subscribe({ error: (e) => (error = e) });
    backend.expectOne(API).flush(null, { status: 500, statusText: 'Server Error' });

    expect((error as HttpErrorResponse).status).toBe(500);
    expect(TestBed.inject(ToastService).toasts()).toEqual([]);
  });
});
