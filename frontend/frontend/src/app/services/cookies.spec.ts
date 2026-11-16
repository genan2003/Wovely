import { readCookie } from './cookies';

describe('readCookie', () => {
  const doc = (cookie: string) => ({ cookie }) as Document;

  it('finds a cookie among others', () => {
    expect(readCookie(doc('a=1; XSRF-TOKEN=abc; b=2'), 'XSRF-TOKEN')).toBe('abc');
  });

  it('does not match a cookie whose name only ends the same', () => {
    expect(readCookie(doc('MY-XSRF-TOKEN=nope'), 'XSRF-TOKEN')).toBeNull();
  });

  it('treats a missing or emptied cookie as absent', () => {
    expect(readCookie(doc(''), 'XSRF-TOKEN')).toBeNull();
    expect(readCookie(doc('XSRF-TOKEN='), 'XSRF-TOKEN')).toBeNull();
  });

  it('decodes encoded values', () => {
    expect(readCookie(doc('XSRF-TOKEN=a%2Bb'), 'XSRF-TOKEN')).toBe('a+b');
  });
});
