import { DOCUMENT, Injectable, computed, inject, signal } from '@angular/core';
import { HttpClient, HttpHeaders } from '@angular/common/http';
import { Observable, of } from 'rxjs';
import { catchError, finalize, map, shareReplay, switchMap, tap } from 'rxjs/operators';
import { environment } from '../../environments/environment';
import { AuthResponse, AuthUser, MessageResponse, Role, VerifyEmailResponse } from '../models/auth.model';
import { readCookie } from './cookies';

const AUTH_API = environment.apiUrl + '/auth/';

/** Readable cookie set next to the HttpOnly refresh cookie; echoed in a header on refresh and sign-out. */
export const CSRF_COOKIE = 'XSRF-TOKEN';
export const CSRF_HEADER = 'X-XSRF-TOKEN';

/** Keys the SPA used before PLAN.md 11.2, when tokens lived in sessionStorage. */
const LEGACY_SESSION_KEYS = ['auth-token', 'auth-refresh', 'auth-user'];

/**
 * The session (PLAN.md 2.9, 11.2). Nothing that grants access is stored by scripts:
 * - the refresh token is an HttpOnly cookie the server sets and the browser sends only to /api/auth;
 * - the access token lives in memory, so a reload starts without one and {@link restoreSession}
 *   gets a fresh one from the cookie before the first route renders.
 */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private http = inject(HttpClient);
  private document = inject(DOCUMENT);

  /** The signed-in user. Everything that depends on who is signed in reads this signal. */
  readonly user = signal<AuthUser | null>(null);
  readonly isLoggedIn = computed(() => this.user() !== null);
  readonly isAdmin = computed(() => this.hasRole('ROLE_ADMIN'));
  readonly isSeller = computed(() => this.hasRole('ROLE_SELLER'));
  /** PLAN.md 9.1: guests and accounts from older servers count as verified (nothing to ask). */
  readonly emailVerified = computed(() => this.user()?.emailVerified !== false);

  private readonly token = signal<string | null>(null);

  /** In-flight refresh shared by all requests that hit a 401 at the same time. */
  private refresh$: Observable<string> | null = null;

  constructor() {
    this.dropLegacyStorage();
  }

  /** The current access token, in memory only. */
  accessToken(): string | null {
    return this.token();
  }

  /** Whether the browser holds session cookies, i.e. whether a refresh can succeed. */
  hasSessionCookie(): boolean {
    return readCookie(this.document, CSRF_COOKIE) !== null;
  }

  hasRole(...roles: Role[]): boolean {
    const held = this.user()?.roles ?? [];
    return roles.some((role) => held.includes(role));
  }

  login(username: string, password: string): Observable<AuthResponse> {
    return this.http
      .post<AuthResponse>(AUTH_API + 'signin', { username, password }, { withCredentials: true })
      .pipe(tap((data) => this.startSession(data)));
  }

  /**
   * Runs once at start-up: turns the refresh cookie into an access token, so a reload keeps the session.
   * Guests have no cookie and cost no request. Never fails; resolves to the user or null.
   */
  restoreSession(): Observable<AuthUser | null> {
    if (!this.hasSessionCookie()) {
      return of(null);
    }
    return this.refreshAccessToken().pipe(
      map(() => this.user()),
      catchError(() => {
        this.clearSession();
        return of(null);
      })
    );
  }

  /**
   * Exchanges the refresh cookie for a new (short-lived) access token; the server rotates the cookies.
   * Concurrent callers share one request. Errors propagate; the caller decides to sign out.
   */
  refreshAccessToken(): Observable<string> {
    if (!this.refresh$) {
      this.refresh$ = this.http
        .post<AuthResponse>(AUTH_API + 'refresh', null, { headers: this.csrfHeaders(), withCredentials: true })
        .pipe(
          tap((data) => this.startSession(data)),
          map((data) => data.accessToken),
          finalize(() => (this.refresh$ = null)),
          shareReplay(1)
        );
    }
    return this.refresh$;
  }

  /** Drops the in-memory session without calling the server (used when refreshing fails). */
  clearSession(): void {
    this.token.set(null);
    this.user.set(null);
  }

  /** {@code sell}: also open a maker account (listings still need a moderator's approval). */
  /**
   * Confirms an address from its emailed link (PLAN.md 9.1). When this browser is signed in, the access token is
   * renewed so checkout and listings unlock at once; the link also works signed out, on any device.
   */
  verifyEmail(token: string): Observable<VerifyEmailResponse> {
    return this.http.post<VerifyEmailResponse>(AUTH_API + 'verify-email', { token }).pipe(
      switchMap((res) => {
        if (!this.isLoggedIn()) return of(res);
        this.user.update((u) => (u ? { ...u, email: res.email, emailVerified: true } : u));
        return this.refreshAccessToken().pipe(map(() => res), catchError(() => of(res)));
      }),
    );
  }

  /** Always answers the same way, whether or not the address has an account. */
  forgotPassword(email: string): Observable<MessageResponse> {
    return this.http.post<MessageResponse>(AUTH_API + 'forgot-password', { email });
  }

  resetPassword(token: string, password: string): Observable<MessageResponse> {
    return this.http.post<MessageResponse>(AUTH_API + 'reset-password', { token, password });
  }

  resendVerification(): Observable<{ message: string }> {
    return this.http.post<{ message: string }>(environment.apiUrl + '/user/me/verification-email', null);
  }

  /** Sends a link to `newEmail`; the account keeps its address until that link is used. */
  changeEmail(newEmail: string, currentPassword: string): Observable<{ message: string }> {
    return this.http.post<{ message: string }>(environment.apiUrl + '/user/me/email', { newEmail, currentPassword });
  }

  register(username: string, email: string, password: string, sell = false): Observable<MessageResponse> {
    return this.http.post<MessageResponse>(AUTH_API + 'signup', {
      username,
      email,
      password,
      roles: sell ? ['seller'] : ['user'],
    });
  }

  /** Revokes the session on the server, which also clears the cookies (best effort), then forgets it here. */
  logout(): Observable<unknown> {
    const revoke = this.hasSessionCookie()
      ? this.http
          .post(AUTH_API + 'signout', null, { headers: this.csrfHeaders(), withCredentials: true })
          .pipe(catchError(() => of(null)))
      : of(null);
    return revoke.pipe(finalize(() => this.clearSession()));
  }

  private startSession(data: AuthResponse): void {
    if (!data?.accessToken) {
      return;
    }
    const { accessToken, id, username, email, roles } = data;
    this.token.set(accessToken);
    this.user.set({ id, username, email, roles: roles ?? [], emailVerified: data.emailVerified !== false });
  }

  private csrfHeaders(): HttpHeaders {
    const csrf = readCookie(this.document, CSRF_COOKIE);
    return csrf ? new HttpHeaders({ [CSRF_HEADER]: csrf }) : new HttpHeaders();
  }

  /** Tokens left in sessionStorage by an older version of the SPA must not outlive the upgrade. */
  private dropLegacyStorage(): void {
    try {
      LEGACY_SESSION_KEYS.forEach((key) => globalThis.sessionStorage?.removeItem(key));
    } catch {
      // storage can be blocked; nothing to clean then
    }
  }
}
