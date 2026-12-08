import { TestBed } from '@angular/core/testing';
import { HttpTestingController } from '@angular/common/http/testing';
import { Subject, of, throwError } from 'rxjs';
import { vi } from 'vitest';

import { ManualOrderComponent, fold } from './manual-order.component';
import { AuthService } from '../../services/auth.service';
import { MediaService, UploadError } from '../../services/media.service';
import { provideTestDefaults } from '../../../testing/test-providers';
import { anAuthUser, aStoredImage } from '../../../testing/fixtures';
import { UploadEvent } from '../../models/media.model';
import { PhotoLookupResult } from '../../models/search.model';

/** Story 2 / PLAN.md 7.3 — a seller recording a sale finds the item by name or by photo. */
describe('ManualOrderComponent: find by name or photo', () => {
  let http: HttpTestingController;
  let uploads: Subject<UploadEvent>;
  const upload = vi.fn();

  const item = (productId: string, productName: string) => ({
    productId, productName, sellerId: 'seller-1', imageUrl: '', category: 'Home', price: 42.5, stockQuantity: 3,
  });

  async function setup() {
    upload.mockReset().mockImplementation(() => (uploads = new Subject<UploadEvent>()));
    globalThis.URL.createObjectURL ??= () => 'blob:preview';
    globalThis.URL.revokeObjectURL ??= () => undefined;
    TestBed.configureTestingModule({
      imports: [ManualOrderComponent],
      providers: [...provideTestDefaults(), { provide: MediaService, useValue: { upload } }],
    });
    TestBed.inject(AuthService).user.set(anAuthUser({ id: 'seller-1', roles: ['ROLE_SELLER'] }));
    http = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(ManualOrderComponent);
    fixture.detectChanges();
    http.expectOne((r) => r.url.endsWith('/products/seller/seller-1')).flush({
      items: [item('p-basket', 'Coș împletit'), item('p-mug', 'Clay mug'), item('p-vase', 'Tall vase')],
    });
    await fixture.whenStable();
    return { fixture, root: fixture.nativeElement as HTMLElement, cmp: fixture.componentInstance };
  }

  function pick(root: HTMLElement, file = new File([new Uint8Array(10)], 'photo.jpg', { type: 'image/jpeg' })) {
    const input = root.querySelector<HTMLInputElement>('#find-by-photo')!;
    Object.defineProperty(input, 'files', { value: [file], configurable: true });
    input.dispatchEvent(new Event('change'));
  }

  const names = (root: HTMLElement) => [...root.querySelectorAll('.product-mini-card h6')].map((h) => h.textContent!.trim());

  it('filters by name, ignoring case and Romanian accents', async () => {
    const { fixture, root, cmp } = await setup();
    cmp.nameQuery.set('cos');
    await fixture.whenStable();
    expect(names(root)).toEqual(['Coș împletit']);
    cmp.nameQuery.set('');
    await fixture.whenStable();
    expect(names(root).length).toBe(3);
    expect(fold('  ÎMPLETIT ')).toBe('impletit');
  });

  it('uploads the photo as a private lookup photo, shows the matches and adds one to the sale', async () => {
    const { fixture, root, cmp } = await setup();
    pick(root);
    expect(upload).toHaveBeenCalledWith(expect.any(File), 'LOOKUP');
    uploads.next({ kind: 'progress', percent: 40 });
    await fixture.whenStable();
    expect(root.querySelector('.lookup [role=status]')!.textContent).toContain('40%');

    uploads.next({ kind: 'done', image: aStoredImage({ mediaId: 'm-q' }) });
    const req = http.expectOne((r) => r.url === '/api/search/photo-lookup');
    expect(req.request.body).toEqual({ mediaId: 'm-q' });
    const result: PhotoLookupResult = {
      method: 'EMBEDDING',
      matches: [
        { productId: 'p-basket', name: 'Coș împletit', price: 42.5, priceCents: 4250, images: [], stockQuantity: 3, status: 'APPROVED', similarity: 0.97 },
        { productId: 'p-gone', name: 'Archived thing', price: 1, priceCents: 100, images: [], stockQuantity: 0, status: 'ARCHIVED', similarity: 0.5 },
      ],
    };
    req.flush(result);
    await fixture.whenStable();

    const matches = root.querySelectorAll('.match');
    expect(matches.length).toBe(1); // not in the seller's inventory list → not offered
    expect(matches[0].textContent).toContain('97% alike');
    expect(root.querySelector('.lookup [role=status]')!.textContent).toContain('1 listing looks like it');

    matches[0].querySelector<HTMLButtonElement>('button')!.click();
    await fixture.whenStable();
    expect(cmp.isSelected('p-basket')).toBe(true);
    expect(matches[0].querySelector('button')!.textContent).toContain('In the sale');
    expect(cmp.cartItemCount()).toBe(1);
  });

  it('says when only identical photos can be recognised, and when nothing matched', async () => {
    const { fixture, root } = await setup();
    pick(root);
    uploads.next({ kind: 'done', image: aStoredImage({ mediaId: 'm-q' }) });
    http.expectOne((r) => r.url === '/api/search/photo-lookup').flush({ method: 'PHASH', matches: [
      { productId: 'p-mug', name: 'Clay mug', price: 42.5, priceCents: 4250, images: [], stockQuantity: 3, status: 'APPROVED', similarity: 0.95 },
    ] });
    await fixture.whenStable();
    expect(root.textContent).toContain('Only identical photos are recognised right now');

    pick(root);
    uploads.next({ kind: 'done', image: aStoredImage({ mediaId: 'm-q2' }) });
    http.expectOne((r) => r.url === '/api/search/photo-lookup').flush({ method: 'EMBEDDING', matches: [] });
    await fixture.whenStable();
    expect(root.textContent).toContain('None of your listings look like this photo');
  });

  it('a new photo cancels the search still running for the previous one', async () => {
    const { fixture, root } = await setup();
    pick(root);
    uploads.next({ kind: 'done', image: aStoredImage({ mediaId: 'm-old' }) });
    const stale = http.expectOne((r) => r.url === '/api/search/photo-lookup' && r.body.mediaId === 'm-old');
    pick(root);
    expect(stale.cancelled).toBe(true);
    uploads.next({ kind: 'done', image: aStoredImage({ mediaId: 'm-new' }) });
    http.expectOne((r) => r.url === '/api/search/photo-lookup' && r.body.mediaId === 'm-new').flush({ method: 'EMBEDDING', matches: [] });
    await fixture.whenStable();
    expect(root.textContent).toContain('None of your listings look like this photo');
  });

  it('explains a refused photo, an outage, and a file that is not a photo', async () => {
    const { fixture, root, cmp } = await setup();
    pick(root);
    uploads.error(new UploadError('Only JPEG, PNG and WebP images are accepted'));
    await fixture.whenStable();
    expect(root.querySelector('.lookup [role=status]')!.textContent).toContain('Only JPEG, PNG and WebP images are accepted');

    upload.mockReturnValue(of({ kind: 'done', image: aStoredImage({ mediaId: 'm-q' }) } as UploadEvent));
    pick(root);
    http.expectOne((r) => r.url === '/api/search/photo-lookup').flush({}, { status: 503, statusText: 'Unavailable' });
    await fixture.whenStable();
    expect(root.textContent).toContain('Photo search is resting for a moment');

    pick(root, new File(['<svg/>'], 'x.svg', { type: 'image/svg+xml' }));
    await fixture.whenStable();
    expect(root.textContent).toContain("isn't a JPEG, PNG or WebP photo");

    root.querySelector<HTMLButtonElement>('.lookup__close')!.click();
    await fixture.whenStable();
    expect(root.querySelector('.lookup')).toBeNull();
    expect(cmp.lookupStage()).toBe('idle');
    void throwError;
  });
});
