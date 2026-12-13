import { NgOptimizedImage } from '@angular/common';
import { ChangeDetectionStrategy, Component, ElementRef, computed, input, signal, viewChild } from '@angular/core';
import { StoredImage } from '../../../models/media.model';

const samePhotos = (a: StoredImage[], b: StoredImage[]): boolean =>
  a.length === b.length && a.every((p, i) => p.mediaId === b[i].mediaId && p.alt === b[i].alt && p.urls.thumb === b[i].urls.thumb
    && p.urls.card === b[i].urls.card && p.urls.full === b[i].urls.full);

/**
 * Product photos (PLAN.md 7.2): the selected photo large, the others as thumbnails, and a zoom view in a native
 * modal dialog (focus is trapped, Esc closes, arrow keys step through). The large photo comes from a srcset of the
 * card and full renditions; thumbnails use the square crop.
 */
@Component({
  selector: 'app-photo-gallery',
  imports: [NgOptimizedImage],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (current(); as photo) {
      <figure class="gallery">
        @if (!strip()) {
        <button type="button" class="gallery__main" (click)="open()" [attr.aria-label]="'Enlarge photo: ' + photo.alt">
          <!-- one <img> per photo: NgOptimizedImage can't switch sources on an existing element -->
          @for (shown of [photo]; track shown) {
            <img
              [ngSrc]="shown.urls.card"
              [loaderParams]="{ urls: shown.urls }"
              ngSrcset="640w, 1600w"
              sizes="(min-width: 992px) 45vw, 100vw"
              [width]="shown.width"
              [height]="shown.height"
              [alt]="shown.alt"
              [priority]="priority()"
            />
          }
          <span class="gallery__zoom" aria-hidden="true"><i class="bi bi-arrows-angle-expand"></i></span>
        </button>
        }
        @if (photos().length > 1 || strip()) {
          <ul class="gallery__thumbs" [attr.aria-label]="strip() ? 'Photos' : 'Choose a photo'">
            @for (p of shown(); track p; let i = $index) {
              <li>
                <button type="button" class="gallery__thumb" [attr.aria-current]="!strip() && i === index() ? 'true' : null"
                  (click)="pick(i)" [attr.aria-label]="(strip() ? 'Enlarge photo ' : 'Photo ') + (i + 1) + ' of ' + photos().length + ': ' + p.alt">
                  <img [ngSrc]="p.urls.thumb" [loaderParams]="{ urls: p.urls, variant: 'thumb' }" width="320" height="320" alt="" />
                </button>
              </li>
            }
          </ul>
        }
      </figure>

      <dialog #zoom class="zoom" [attr.aria-label]="'Photo ' + (index() + 1) + ' of ' + photos().length" (keydown)="onKey($event)" (click)="onBackdrop($event)">
        <div class="zoom__body">
          <img class="zoom__img" [src]="photo.urls.full" [alt]="photo.alt" [width]="photo.width" [height]="photo.height" />
          <p class="zoom__caption">{{ photo.alt }}</p>
          <div class="zoom__controls">
            @if (photos().length > 1) {
              <button type="button" class="zoom__btn" (click)="step(-1)" aria-label="Previous photo"><i class="bi bi-chevron-left" aria-hidden="true"></i></button>
              <span class="zoom__pos">{{ index() + 1 }} / {{ photos().length }}</span>
              <button type="button" class="zoom__btn" (click)="step(1)" aria-label="Next photo"><i class="bi bi-chevron-right" aria-hidden="true"></i></button>
            }
            <button type="button" class="zoom__btn zoom__close" (click)="close()" aria-label="Close"><i class="bi bi-x-lg" aria-hidden="true"></i></button>
          </div>
        </div>
      </dialog>
    } @else {
      <img class="gallery__placeholder" ngSrc="placeholder-product.svg" width="800" height="800" [alt]="'No photo of ' + name() + ' yet'" />
    }
  `,
  styles: `
    :host { display: block; }
    .gallery { margin: 0; display: grid; gap: var(--wv-space-3); }
    .gallery__main {
      position: relative; display: block; width: 100%; padding: 0; border: 0; cursor: zoom-in;
      background: var(--wv-cloth-deep); border-radius: var(--wv-radius-l); overflow: hidden;
      aspect-ratio: 4 / 3;
    }
    .gallery__main img { width: 100%; height: 100%; object-fit: contain; }
    .gallery__main:focus-visible { outline: 3px solid var(--wv-focus); outline-offset: 3px; }
    .gallery__zoom {
      position: absolute; right: var(--wv-space-3); bottom: var(--wv-space-3);
      display: grid; place-items: center; width: 2.5rem; height: 2.5rem; border-radius: var(--wv-radius-pill);
      background: var(--wv-surface-raised); color: var(--wv-ink); box-shadow: var(--wv-shadow-1);
    }
    .gallery__thumbs {
      list-style: none; margin: 0; padding: 0; display: flex; gap: var(--wv-space-2); overflow-x: auto;
      padding-bottom: var(--wv-space-1);
    }
    .gallery__thumb {
      display: block; width: 4.5rem; height: 4.5rem; padding: 0; overflow: hidden; flex: none;
      border: 2px solid transparent; border-radius: var(--wv-radius-m); background: var(--wv-cloth-deep);
    }
    .gallery__thumb img { width: 100%; height: 100%; object-fit: cover; }
    .gallery__thumb[aria-current='true'] { border-color: var(--wv-primary); }
    .gallery__thumb:focus-visible { outline: 3px solid var(--wv-focus); outline-offset: 2px; }
    .gallery__placeholder { width: 100%; height: auto; border-radius: var(--wv-radius-l); }

    .zoom {
      width: min(96vw, 1600px); max-height: 94vh; padding: 0; border: 0; border-radius: var(--wv-radius-l);
      background: var(--wv-surface-raised); color: var(--wv-ink);
    }
    .zoom::backdrop { background: color-mix(in srgb, var(--wv-dye-indigo) 82%, transparent); }
    .zoom__body { display: grid; gap: var(--wv-space-3); padding: var(--wv-space-4); }
    .zoom__img { width: 100%; height: auto; max-height: 76vh; object-fit: contain; }
    .zoom__caption { margin: 0; font-size: var(--wv-text-sm); color: var(--wv-ink-soft); max-width: 70ch; }
    .zoom__controls { display: flex; align-items: center; gap: var(--wv-space-2); }
    .zoom__pos { font-size: var(--wv-text-sm); color: var(--wv-ink-soft); }
    .zoom__btn {
      min-width: 2.75rem; min-height: 2.75rem; display: grid; place-items: center;
      border: 1px solid var(--wv-line-strong); border-radius: var(--wv-radius-pill);
      background: var(--wv-surface); color: var(--wv-ink);
    }
    .zoom__btn:focus-visible { outline: 3px solid var(--wv-focus); outline-offset: 2px; }
    .zoom__close { margin-left: auto; }
  `,
})
export class PhotoGalleryComponent {
  readonly photos = input<StoredImage[]>([]);
  /** Used for the placeholder's description. */
  readonly name = input('this item');
  /** The gallery is the main image of the page: load it first. */
  readonly priority = input(false);
  /** Only thumbnails, each opening the zoom view: photos inside a conversation (PLAN.md 9.2). */
  readonly strip = input(false);

  readonly index = signal(0);
  /** Equal photos in new objects are no change: an existing <img> with NgOptimizedImage can't take a new object. */
  protected readonly shown = computed(() => this.photos(), { equal: samePhotos });
  readonly current = computed(() => this.shown()[Math.min(this.index(), this.shown().length - 1)] ?? null);
  private readonly zoom = viewChild<ElementRef<HTMLDialogElement>>('zoom');

  pick(i: number): void {
    this.index.set(i);
    if (this.strip()) this.open();
  }

  open(): void {
    this.zoom()?.nativeElement.showModal();
  }

  close(): void {
    this.zoom()?.nativeElement.close();
  }

  step(delta: number): void {
    const n = this.photos().length;
    this.index.set((this.index() + delta + n) % n);
  }

  onKey(event: KeyboardEvent): void {
    if (event.key === 'ArrowRight') {
      this.step(1);
    } else if (event.key === 'ArrowLeft') {
      this.step(-1);
    }
  }

  /** A click on the backdrop (outside the dialog's box) closes it. */
  onBackdrop(event: MouseEvent): void {
    if (event.target === this.zoom()?.nativeElement) {
      this.close();
    }
  }
}
