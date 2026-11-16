/** Value of a cookie visible to scripts (HttpOnly cookies never are), or null. */
export function readCookie(doc: Document, name: string): string | null {
  const prefix = `${name}=`;
  for (const part of (doc.cookie ?? '').split(';')) {
    const cookie = part.trim();
    if (cookie.startsWith(prefix)) {
      const value = cookie.slice(prefix.length);
      return value ? decodeURIComponent(value) : null;
    }
  }
  return null;
}
