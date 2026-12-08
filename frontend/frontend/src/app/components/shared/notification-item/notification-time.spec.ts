import { dayLabel, timeAgo } from './notification-time';

describe('notification time', () => {
  const now = new Date(2026, 11, 9, 15, 0).getTime();
  const at = (d: number, h: number, m = 0) => new Date(2026, 11, d, h, m).toISOString();

  it('says how long ago, briefly', () => {
    expect(timeAgo(new Date(now - 30_000).toISOString(), now)).toBe('just now');
    expect(timeAgo(at(9, 14, 30), now)).toBe('30 min ago');
    expect(timeAgo(at(9, 9), now)).toBe('6 h ago');
    expect(timeAgo(at(8, 9), now)).toBe('yesterday');
    expect(timeAgo(at(2, 9), now)).toBe('2 Dec');
    expect(timeAgo('nonsense', now)).toBe('');
  });

  it('names the day', () => {
    expect(dayLabel(at(9, 1), now)).toBe('Today');
    expect(dayLabel(at(8, 23), now)).toBe('Yesterday');
    expect(dayLabel(at(4, 12), now)).toBe('4 December');
    expect(dayLabel(new Date(2025, 0, 3).toISOString(), now)).toBe('3 January 2025');
  });
});
