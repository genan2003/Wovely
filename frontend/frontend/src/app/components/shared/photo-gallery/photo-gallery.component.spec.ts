import { TestBed } from '@angular/core/testing';
import { vi } from 'vitest';
import { IMAGE_LOADER } from '@angular/common';

import { PhotoGalleryComponent } from './photo-gallery.component';
import { renditionLoader } from '../../../services/image-loader';
import { aStoredImage } from '../../../../testing/fixtures';

/** PLAN.md 7.2 — product photos with thumbnails and a zoom view. */
describe('PhotoGalleryComponent', () => {
  async function setup(photos = [aStoredImage({ mediaId: 'a', alt: 'Basket, front' }), aStoredImage({ mediaId: 'b', alt: 'Basket, handle' })]) {
    TestBed.configureTestingModule({
      imports: [PhotoGalleryComponent],
      providers: [{ provide: IMAGE_LOADER, useValue: renditionLoader }],
    });
    const fixture = TestBed.createComponent(PhotoGalleryComponent);
    fixture.componentRef.setInput('photos', photos);
    fixture.componentRef.setInput('name', 'Willow basket');
    await fixture.whenStable();
    const root = fixture.nativeElement as HTMLElement;
    const dialog = root.querySelector('dialog') as HTMLDialogElement | null;
    if (dialog) {
      dialog.showModal = vi.fn(() => dialog.setAttribute('open', ''));
      dialog.close = vi.fn(() => dialog.removeAttribute('open'));
    }
    return { fixture, root, dialog };
  }

  it('shows the cover large with a srcset of the card and full renditions', async () => {
    const { root } = await setup();
    const main = root.querySelector<HTMLImageElement>('.gallery__main img')!;
    expect(main.getAttribute('alt')).toBe('Basket, front');
    expect(main.getAttribute('src')).toBe('/img/c/a');
    expect(main.getAttribute('srcset')).toBe('/img/c/a 640w, /img/f/a 1600w');
  });

  it('switches photos from the thumbnails', async () => {
    const { fixture, root } = await setup();
    const thumbs = root.querySelectorAll<HTMLButtonElement>('.gallery__thumb');
    expect(thumbs[0].getAttribute('aria-current')).toBe('true');
    expect(thumbs[1].getAttribute('aria-label')).toBe('Photo 2 of 2: Basket, handle');

    thumbs[1].click();
    await fixture.whenStable();

    expect(root.querySelector('.gallery__main img')?.getAttribute('alt')).toBe('Basket, handle');
    expect(thumbs[1].getAttribute('aria-current')).toBe('true');
  });

  it('zooms into the full rendition and steps with the arrow keys', async () => {
    const { fixture, root, dialog } = await setup();
    root.querySelector<HTMLButtonElement>('.gallery__main')!.click();
    expect(dialog!.showModal).toHaveBeenCalled();
    expect(dialog!.querySelector('img')?.getAttribute('src')).toBe('/img/f/a');

    dialog!.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight' }));
    await fixture.whenStable();
    expect(dialog!.querySelector('img')?.getAttribute('src')).toBe('/img/f/b');
    expect(dialog!.textContent).toContain('2 / 2');

    dialog!.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight' }));
    await fixture.whenStable();
    expect(dialog!.querySelector('img')?.getAttribute('src')).toBe('/img/f/a'); // wraps around
  });

  it('a single photo has no thumbnails or stepping', async () => {
    const { root } = await setup([aStoredImage()]);
    expect(root.querySelector('.gallery__thumbs')).toBeNull();
    expect(root.querySelector('[aria-label="Next photo"]')).toBeNull();
  });

  it('shows a described placeholder without photos', async () => {
    const { root } = await setup([]);
    expect(root.querySelector('img')?.getAttribute('alt')).toBe('No photo of Willow basket yet');
    expect(root.querySelector('dialog')).toBeNull();
  });

  it('opens the zoom view straight from a strip of thumbnails, also for a single photo (PLAN 9.2)', async () => {
    const { fixture, root, dialog } = await setup([aStoredImage({ mediaId: 'a', alt: 'Torn seam' })]);
    fixture.componentRef.setInput('strip', true);
    await fixture.whenStable();
    expect(root.querySelector('.gallery__main')).toBeNull();
    const thumb = root.querySelector<HTMLButtonElement>('.gallery__thumb')!;
    expect(thumb.getAttribute('aria-label')).toBe('Enlarge photo 1 of 1: Torn seam');
    thumb.click();
    expect(dialog!.showModal).toHaveBeenCalled();
  });

  /** Fresh data from the server brings equal photos in new objects, which NgOptimizedImage refuses on an existing <img>. */
  it.each([false, true])('survives fresh data (strip: %o), keeping the images it has', async (strip) => {
    const photos = () => [aStoredImage({ mediaId: 'a', alt: 'One' }), aStoredImage({ mediaId: 'b', alt: 'Two' })];
    const { fixture, root } = await setup(photos());
    fixture.componentRef.setInput('strip', strip);
    await fixture.whenStable();
    const before = root.querySelector('.gallery__thumb img');
    fixture.componentRef.setInput('photos', photos());
    await fixture.whenStable();
    expect(root.querySelector('.gallery__thumb img')).toBe(before);
    fixture.componentRef.setInput('photos', [photos()[0], aStoredImage({ mediaId: 'b', alt: 'Two, closer' })]);
    await fixture.whenStable();
    expect(root.querySelectorAll('.gallery__thumb')[1].getAttribute('aria-label')).toContain('Two, closer');
  });
});
