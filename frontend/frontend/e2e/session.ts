import { Page, Route } from '@playwright/test';

/**
 * Signed-in sessions for mocked E2E runs (PLAN.md 11.2). The SPA keeps no token in web storage: at start-up it
 * sees the readable XSRF-TOKEN cookie and calls POST /api/auth/refresh, which the real server answers from the
 * HttpOnly refresh cookie. Here the cookie is planted and the mocks answer that refresh for the page's user.
 */
export interface SessionUser {
  id: string;
  username: string;
  email?: string;
  roles: string[];
  accessToken?: string;
  /** PLAN.md 9.1; omitted = verified, like accounts from before 9.1. */
  emailVerified?: boolean;
}

const sessions = new WeakMap<Page, SessionUser>();

export const E2E_CSRF = 'e2e-csrf';

export async function restoreSession(page: Page, user: SessionUser): Promise<void> {
  sessions.set(page, user);
  await page.addInitScript((csrf) => {
    document.cookie = `XSRF-TOKEN=${csrf}; path=/; SameSite=Strict`;
  }, E2E_CSRF);
}

/** Changes what the next refresh returns for this page's user (e.g. after the email is confirmed). */
export function updateSession(page: Page, patch: Partial<SessionUser>): void {
  const user = sessions.get(page);
  if (user) sessions.set(page, { ...user, ...patch });
}

/** Answers the auth endpoints the way the server would for this page; false if the route isn't one of them. */
export function fulfillAuth(page: Page, route: Route): Promise<void> | false {
  const { pathname } = new URL(route.request().url());
  if (pathname === '/api/auth/refresh') {
    const user = sessions.get(page);
    if (!user || route.request().headers()['x-xsrf-token'] !== E2E_CSRF) {
      return route.fulfill({ status: 401, json: { message: 'Invalid refresh token' } });
    }
    const { accessToken = 'e2e-token', email = `${user.id}@wovely.test`, ...rest } = user;
    return route.fulfill({ json: { ...rest, email, accessToken, tokenType: 'Bearer', expiresInMs: 900000 } });
  }
  if (pathname === '/api/auth/signout') {
    sessions.delete(page);
    return route.fulfill({ json: { message: 'Signed out' } });
  }
  return false;
}
