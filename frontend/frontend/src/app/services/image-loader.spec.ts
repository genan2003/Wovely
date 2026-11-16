import { renditionLoader } from './image-loader';

const urls = { thumb: '/img/t', card: '/img/c', full: '/img/f' };

/** PLAN.md 7.2 — srcset widths map onto the fixed renditions. */
describe('renditionLoader', () => {
  it('serves the card up to 640 px and the full rendition above', () => {
    expect(renditionLoader({ src: '/img/c', width: 640, loaderParams: { urls } })).toBe('/img/c');
    expect(renditionLoader({ src: '/img/c', width: 1600, loaderParams: { urls } })).toBe('/img/f');
  });

  it('honours a fixed variant', () => {
    expect(renditionLoader({ src: '/img/t', width: 1600, loaderParams: { urls, variant: 'thumb' } })).toBe('/img/t');
  });

  it('leaves local assets alone', () => {
    expect(renditionLoader({ src: 'avatar.svg', width: 64 })).toBe('avatar.svg');
    expect(renditionLoader({ src: '/img/c', loaderParams: { urls } })).toBe('/img/c');
  });
});
