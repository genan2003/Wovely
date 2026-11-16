/**
 * The readable half of the session cookies (PLAN.md 11.2). The HttpOnly refresh cookie can't be set or seen
 * from scripts, which is the point; specs only need the CSRF cookie that tells the SPA a session may exist.
 */
export function setSessionCookie(csrf = 'csrf-1'): void {
  document.cookie = `XSRF-TOKEN=${csrf}; path=/`;
}

export function clearSessionCookie(): void {
  document.cookie = 'XSRF-TOKEN=; path=/; max-age=0';
}
