import { TestBed } from '@angular/core/testing';
import { Subject } from 'rxjs';
import { vi } from 'vitest';

import { PhotoUploaderComponent } from './photo-uploader.component';
import { MediaService } from '../../../services/media.service';
import { StoredImage, UploadEvent } from '../../../models/media.model';
import { aStoredImage } from '../../../../testing/fixtures';

/** PLAN.md 7.2 — upload, describe, order and remove photos. */
describe('PhotoUploaderComponent', () => {
  let uploads: Subject<UploadEvent>[];
  let discard: ReturnType<typeof vi.fn>;

  async function setup(images: StoredImage[] = [], max = 8) {
    uploads = [];
    discard = vi.fn();
    const media = {
      upload: vi.fn(() => {
        const s = new Subject<UploadEvent>();
        uploads.push(s);
        return s.asObservable();
      }),
      discard,
    };
    TestBed.configureTestingModule({ imports: [PhotoUploaderComponent], providers: [{ provide: MediaService, useValue: media }] });
    globalThis.URL.createObjectURL ??= () => 'blob:preview';
    globalThis.URL.revokeObjectURL ??= () => undefined;
    const fixture = TestBed.createComponent(PhotoUploaderComponent);
    fixture.componentRef.setInput('purpose', 'LISTING');
    fixture.componentRef.setInput('max', max);
    fixture.componentRef.setInput('images', images);
    await fixture.whenStable();
    const root = fixture.nativeElement as HTMLElement;
    return { fixture, cmp: fixture.componentInstance, root, media };
  }

  const file = (name = 'basket.jpg', type = 'image/jpeg') => new File([new Uint8Array(10)], name, { type });
  const tiles = (root: HTMLElement) => Array.from(root.querySelectorAll('li.tile'));

  it('shows progress while uploading, then asks for a description', async () => {
    const { fixture, cmp, root } = await setup();
    const busy: boolean[] = [];
    cmp.busyChange.subscribe((b) => busy.push(b));

    cmp.add([file()]);
    uploads[0].next({ kind: 'progress', percent: 40 });
    await fixture.whenStable();
    expect(root.querySelector('progress')?.getAttribute('value')).toBe('40');
    expect(root.textContent).toContain('Uploading 40%');

    uploads[0].next({ kind: 'done', image: aStoredImage({ mediaId: 'm-9', alt: '' }) });
    await fixture.whenStable();

    expect(cmp.images().map((i) => i.mediaId)).toEqual(['m-9']);
    expect(root.querySelector<HTMLInputElement>('#alt-m-9')).not.toBeNull();
    expect(cmp.isComplete()).toBe(false); // no description yet
    expect(busy).toEqual([true, false]);
    expect(root.textContent).toContain('basket.jpg uploaded. Add a description.');
  });

  it('typing a description completes the photo', async () => {
    const { fixture, cmp, root } = await setup([aStoredImage({ alt: '' })]);
    const input = root.querySelector<HTMLInputElement>('#alt-m-1')!;
    input.value = 'Basket by the door';
    input.dispatchEvent(new Event('input'));
    await fixture.whenStable();

    expect(cmp.images()[0].alt).toBe('Basket by the door');
    expect(cmp.isComplete()).toBe(true);
  });

  it('flags missing descriptions once the form was submitted', async () => {
    const { fixture, root } = await setup([aStoredImage({ alt: ' ' })]);
    expect(root.querySelector('[aria-invalid="true"]')).toBeNull();
    fixture.componentRef.setInput('showErrors', true);
    await fixture.whenStable();

    const input = root.querySelector<HTMLInputElement>('#alt-m-1')!;
    expect(input.getAttribute('aria-invalid')).toBe('true');
    expect(root.querySelector(`#${input.getAttribute('aria-describedby')}`)?.textContent).toContain("can't see it");
  });

  it('marks the first photo as the cover and moves photos with announced buttons', async () => {
    const { fixture, cmp, root } = await setup([aStoredImage({ mediaId: 'a' }), aStoredImage({ mediaId: 'b' })]);
    expect(tiles(root)[0].textContent).toContain('Cover');
    expect(root.querySelector<HTMLButtonElement>('[aria-label="Move photo 1 earlier"]')!.disabled).toBe(true);

    root.querySelector<HTMLButtonElement>('[aria-label="Move photo 2 earlier"]')!.click();
    await fixture.whenStable();

    expect(cmp.images().map((i) => i.mediaId)).toEqual(['b', 'a']);
    expect(root.querySelector('[aria-live]')?.textContent).toBe('Photo moved to position 1 of 2, now the cover.');
  });

  it('deletes a photo uploaded in this visit when it is removed, but not a saved one', async () => {
    const { fixture, cmp, root } = await setup([aStoredImage({ mediaId: 'saved' })]);
    cmp.add([file()]);
    uploads[0].next({ kind: 'done', image: aStoredImage({ mediaId: 'fresh' }) });
    await fixture.whenStable();

    root.querySelector<HTMLButtonElement>('[aria-label="Remove photo 2"]')!.click();
    root.querySelector<HTMLButtonElement>('[aria-label="Remove photo 1"]')!.click();
    await fixture.whenStable();

    expect(cmp.images()).toEqual([]);
    expect(discard).toHaveBeenCalledTimes(1);
    expect(discard).toHaveBeenCalledWith('fresh');
  });

  it('shows why a photo failed and lets it be dismissed', async () => {
    const { fixture, cmp, root, media } = await setup();
    cmp.add([file('notes.pdf', 'application/pdf')]);
    await fixture.whenStable();

    expect(media.upload).not.toHaveBeenCalled();
    expect(root.querySelector('[role="alert"]')?.textContent).toContain("notes.pdf isn't a JPEG, PNG or WebP photo.");
    root.querySelector<HTMLButtonElement>('.tile__btn--text')!.click();
    await fixture.whenStable();
    expect(tiles(root)).toHaveLength(0);
  });

  it('never takes more photos than the limit', async () => {
    const { fixture, cmp, root, media } = await setup([aStoredImage()], 2);
    cmp.add([file('a.jpg'), file('b.jpg'), file('c.jpg')]);
    await fixture.whenStable();

    expect(media.upload).toHaveBeenCalledTimes(1);
    expect(root.querySelector('[aria-live]')?.textContent).toBe('Only 1 more photo fits; the rest were left out.');
    expect(root.querySelector('.drop')).toBeNull(); // full: the picker is gone
  });

  it('accepts dropped files', async () => {
    const { cmp, media } = await setup();
    const drop = new Event('drop') as DragEvent;
    Object.defineProperty(drop, 'dataTransfer', { value: { files: [file()] } });
    Object.defineProperty(drop, 'preventDefault', { value: () => undefined });
    cmp.onDrop(drop);
    expect(media.upload).toHaveBeenCalledWith(expect.any(File), 'LISTING');
  });
});
