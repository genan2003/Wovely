import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  inject,
  input,
  model,
  output,
  signal,
} from '@angular/core';
import { Subscription } from 'rxjs';
import { MediaPurpose, StoredImage } from '../../../models/media.model';
import { MediaService, UploadError } from '../../../services/media.service';

/** A photo still on its way: shown after the uploaded ones until it is ready or failed. */
interface InFlight {
  key: number;
  name: string;
  preview: string;
  percent: number;
  error: string | null;
}

/**
 * Photo uploader (PLAN.md 7.2): drag and drop or "Choose photos", each file uploaded straight to storage with its
 * own progress, then a description (alt text) is required for every photo. The first photo is the cover; photos
 * are reordered with buttons (keyboard and screen readers, announced). `images` holds only finished uploads, in
 * order; `busy` tells the form to wait.
 */
@Component({
  selector: 'app-photo-uploader',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <fieldset class="uploader" [attr.aria-describedby]="hintId">
      <legend class="uploader__legend">
        {{ label() }}
        <span class="uploader__count">{{ images().length }} of {{ max() }}</span>
      </legend>
      <p class="uploader__hint" [id]="hintId">
        JPEG, PNG or WebP, up to 8 MB each.
        @if (cover() && max() > 1) { The first photo is the cover. }
        {{ hint() }}
      </p>

      @if (images().length + uploads().length > 0) {
        <ol class="uploader__list">
          @for (image of images(); track image.mediaId; let i = $index, first = $first, last = $last) {
            <li class="tile" [class.tile--cover]="cover() && first && max() > 1">
              <div class="tile__frame">
                <img class="tile__img" [src]="image.urls.thumb" alt="" width="320" height="320" />
                @if (cover() && first && max() > 1) {
                  <span class="tile__cover">Cover</span>
                }
              </div>
              <label class="tile__label" [for]="altId(image)">Describe this photo</label>
              <input
                class="form-control tile__alt"
                [id]="altId(image)"
                type="text"
                maxlength="200"
                required
                [value]="image.alt"
                [attr.aria-invalid]="showErrors() && !image.alt.trim() ? 'true' : null"
                [attr.aria-describedby]="showErrors() && !image.alt.trim() ? altId(image) + '-error' : null"
                [placeholder]="example()"
                (input)="describe(i, $any($event.target).value)"
              />
              @if (showErrors() && !image.alt.trim()) {
                <p class="tile__error" [id]="altId(image) + '-error'">Describe this photo for people who can't see it.</p>
              }
              <div class="tile__actions">
                @if (max() > 1) {
                  <button type="button" class="tile__btn" [disabled]="first" (click)="move(i, -1)"
                    [attr.aria-label]="'Move photo ' + (i + 1) + ' earlier'">
                    <i class="bi bi-arrow-left" aria-hidden="true"></i>
                  </button>
                  <button type="button" class="tile__btn" [disabled]="last" (click)="move(i, 1)"
                    [attr.aria-label]="'Move photo ' + (i + 1) + ' later'">
                    <i class="bi bi-arrow-right" aria-hidden="true"></i>
                  </button>
                }
                <button type="button" class="tile__btn tile__btn--remove" (click)="remove(i)"
                  [attr.aria-label]="'Remove photo ' + (i + 1)">
                  <i class="bi bi-trash3" aria-hidden="true"></i>
                </button>
              </div>
            </li>
          }
          @for (up of uploads(); track up.key) {
            <li class="tile tile--pending" [class.tile--failed]="up.error">
              <div class="tile__frame">
                <img class="tile__img" [src]="up.preview" alt="" width="320" height="320" />
                @if (!up.error) {
                  <span class="tile__stitch" [style.width.%]="up.percent" aria-hidden="true"></span>
                }
              </div>
              @if (up.error) {
                <p class="tile__error" role="alert">{{ up.error }}</p>
                <button type="button" class="tile__btn tile__btn--text" (click)="dismiss(up.key)">Dismiss</button>
              } @else {
                <p class="tile__status">
                  <progress [value]="up.percent" max="100" [attr.aria-label]="'Uploading ' + up.name"></progress>
                  {{ up.percent < 100 ? 'Uploading ' + up.percent + '%' : 'Checking the photo…' }}
                </p>
              }
            </li>
          }
        </ol>
      }

      @if (remaining() > 0) {
        <div
          class="drop"
          [class.drop--over]="dragOver()"
          (dragenter)="onDrag($event, true)"
          (dragover)="onDrag($event, true)"
          (dragleave)="dragOver.set(false)"
          (drop)="onDrop($event)"
        >
          <i class="bi bi-images drop__icon" aria-hidden="true"></i>
          <p class="drop__text">Drop {{ max() > 1 ? 'photos' : 'a photo' }} here or</p>
          <button type="button" class="btn btn-outline-primary btn-sm" (click)="picker.click()">
            Choose {{ max() > 1 ? 'photos' : 'a photo' }}
          </button>
          <input
            #picker
            class="visually-hidden"
            type="file"
            tabindex="-1"
            aria-hidden="true"
            accept="image/jpeg,image/png,image/webp"
            [multiple]="max() > 1"
            (change)="onPick($event)"
          />
        </div>
      }
      <p class="visually-hidden" aria-live="polite">{{ announcement() }}</p>
    </fieldset>
  `,
  styles: `
    :host { display: block; }
    .uploader { border: 0; padding: 0; margin: 0; min-width: 0; }
    .uploader__legend {
      display: flex; align-items: baseline; justify-content: space-between; gap: var(--wv-space-3);
      float: none; width: 100%; margin-bottom: var(--wv-space-1);
      font-size: var(--wv-text-md); font-weight: 600; color: var(--wv-ink);
    }
    .uploader__count { font-weight: 400; font-size: var(--wv-text-sm); color: var(--wv-ink-soft); }
    .uploader__hint { font-size: var(--wv-text-sm); color: var(--wv-ink-soft); margin: 0 0 var(--wv-space-3); max-width: 60ch; }

    .uploader__list {
      list-style: none; margin: 0 0 var(--wv-space-4); padding: 0;
      display: grid; gap: var(--wv-space-4);
      grid-template-columns: repeat(auto-fill, minmax(min(100%, 9.5rem), 1fr));
    }
    .tile { display: flex; flex-direction: column; gap: var(--wv-space-2); min-width: 0; }
    .tile__frame {
      position: relative; aspect-ratio: 1; overflow: hidden;
      background: var(--wv-cloth-deep); border: 1px solid var(--wv-line); border-radius: var(--wv-radius-m);
    }
    .tile--cover .tile__frame { border: 2px solid var(--wv-dye-weld); }
    .tile__img { width: 100%; height: 100%; object-fit: cover; display: block; }
    .tile--pending .tile__img { opacity: 0.55; filter: saturate(0.6); }
    .tile--failed .tile__frame { border-color: var(--wv-danger); }
    .tile__cover {
      position: absolute; top: 0; left: var(--wv-space-2);
      padding: 0.15rem 0.55rem 0.25rem; border-radius: 0 0 var(--wv-radius-s) var(--wv-radius-s);
      background: var(--wv-dye-weld); color: var(--wv-dye-indigo); font-size: var(--wv-text-xs); font-weight: 700;
    }
    /* Upload progress as a running stitch sewn along the bottom edge */
    .tile__stitch {
      position: absolute; left: 0; bottom: 6px; height: 3px; max-width: 100%;
      background: repeating-linear-gradient(90deg, var(--wv-primary) 0 9px, transparent 9px 14px);
      transition: width 160ms var(--wv-ease);
    }
    .tile__label { font-size: var(--wv-text-xs); font-weight: 600; color: var(--wv-ink-soft); margin: 0; }
    .tile__alt { font-size: var(--wv-text-sm); }
    .tile__alt[aria-invalid='true'] { border-color: var(--wv-danger); }
    .tile__error { margin: 0; font-size: var(--wv-text-xs); color: var(--wv-danger); }
    .tile__status { margin: 0; font-size: var(--wv-text-xs); color: var(--wv-ink-soft); display: grid; gap: var(--wv-space-1); }
    .tile__status progress { width: 100%; height: 4px; accent-color: var(--wv-primary); }
    .tile__actions { display: flex; gap: var(--wv-space-1); }
    .tile__btn {
      min-width: 2.25rem; min-height: 2.25rem; display: inline-grid; place-items: center;
      border: 1px solid var(--wv-line-strong); border-radius: var(--wv-radius-s);
      background: var(--wv-surface-raised); color: var(--wv-ink);
    }
    .tile__btn:hover:not(:disabled) { background: var(--wv-cloth); }
    .tile__btn:disabled { opacity: 0.4; }
    .tile__btn--remove { margin-left: auto; color: var(--wv-danger); }
    .tile__btn--text { align-self: flex-start; padding: 0 var(--wv-space-3); }
    .tile__btn:focus-visible { outline: 3px solid var(--wv-focus); outline-offset: 2px; }

    .drop {
      display: flex; flex-wrap: wrap; align-items: center; justify-content: center; gap: var(--wv-space-2) var(--wv-space-3);
      padding: var(--wv-space-5) var(--wv-space-4); text-align: center;
      border: 2px dashed var(--wv-line-strong); border-radius: var(--wv-radius-l);
      background: var(--wv-surface);
      transition: background-color 160ms var(--wv-ease), border-color 160ms var(--wv-ease);
    }
    .drop--over { border-color: var(--wv-primary); border-style: solid; background: var(--wv-cloth-deep); }
    .drop__icon { font-size: 1.5rem; color: var(--wv-ink-soft); }
    .drop__text { margin: 0; color: var(--wv-ink-soft); }
    @media (prefers-reduced-motion: reduce) {
      .tile__stitch, .drop { transition: none; }
    }
  `,
})
export class PhotoUploaderComponent {
  private media = inject(MediaService);
  private destroyRef = inject(DestroyRef);

  readonly purpose = input.required<MediaPurpose>();
  readonly max = input(8);
  readonly label = input('Photos');
  /** The first photo stands for the rest; evidence photos have no cover. */
  readonly cover = input(true);
  readonly hint = input('Location data is removed from every photo.');
  readonly example = input('e.g. Indigo linen runner on an oak table');
  /** Highlight photos without a description (set when the form is submitted). */
  readonly showErrors = input(false);
  /** Finished uploads, in order; the first is the cover. */
  readonly images = model<StoredImage[]>([]);
  readonly busyChange = output<boolean>();

  readonly uploads = signal<InFlight[]>([]);
  readonly dragOver = signal(false);
  readonly announcement = signal('');
  readonly remaining = computed(() => this.max() - this.images().length - this.uploads().filter((u) => !u.error).length);

  /** Uploaded in this visit and not saved anywhere yet: removing one deletes it. */
  private readonly fresh = new Set<string>();
  private readonly running = new Map<number, Subscription>();
  private nextKey = 0;
  protected readonly hintId = `photo-hint-${Math.random().toString(36).slice(2, 8)}`;

  constructor() {
    this.destroyRef.onDestroy(() => {
      this.running.forEach((s) => s.unsubscribe());
      this.uploads().forEach((u) => URL.revokeObjectURL(u.preview));
    });
  }

  /** True when every photo is finished and described. */
  isComplete(): boolean {
    return this.uploads().every((u) => u.error) && this.images().every((i) => i.alt.trim().length > 0);
  }

  altId(image: StoredImage): string {
    return `alt-${image.mediaId}`;
  }

  onDrag(event: DragEvent, over: boolean): void {
    event.preventDefault();
    this.dragOver.set(over);
  }

  onDrop(event: DragEvent): void {
    event.preventDefault();
    this.dragOver.set(false);
    this.add(Array.from(event.dataTransfer?.files ?? []));
  }

  onPick(event: Event): void {
    const input = event.target as HTMLInputElement;
    this.add(Array.from(input.files ?? []));
    input.value = '';
  }

  add(files: File[]): void {
    const room = Math.max(0, this.remaining());
    if (files.length > room) {
      this.announcement.set(room === 0 ? `No more photos fit; the limit is ${this.max()}.` : `Only ${room} more ${room === 1 ? 'photo fits' : 'photos fit'}; the rest were left out.`);
    }
    files.slice(0, room).forEach((file) => this.start(file));
  }

  describe(index: number, alt: string): void {
    this.images.update((list) => list.map((img, i) => (i === index ? { ...img, alt } : img)));
  }

  move(index: number, delta: -1 | 1): void {
    const to = index + delta;
    const list = [...this.images()];
    if (to < 0 || to >= list.length) return;
    [list[index], list[to]] = [list[to], list[index]];
    this.images.set(list);
    this.announcement.set(`Photo moved to position ${to + 1} of ${list.length}${this.cover() && to === 0 ? ', now the cover' : ''}.`);
  }

  remove(index: number): void {
    const removed = this.images()[index];
    this.images.update((list) => list.filter((_, i) => i !== index));
    if (this.fresh.delete(removed.mediaId)) {
      this.media.discard(removed.mediaId);
    }
    this.announcement.set(`Photo ${index + 1} removed.`);
  }

  dismiss(key: number): void {
    this.drop(key);
  }

  private start(file: File): void {
    const key = this.nextKey++;
    const problem = MediaService.problemWith(file);
    this.uploads.update((list) => [
      ...list,
      { key, name: file.name, preview: problem ? '' : URL.createObjectURL(file), percent: 0, error: problem },
    ]);
    if (problem) {
      this.announcement.set(problem);
      return;
    }
    this.busyChange.emit(true);
    const sub = this.media.upload(file, this.purpose()).subscribe({
      next: (event) => {
        if (event.kind === 'progress') {
          this.patch(key, { percent: event.percent });
        } else {
          this.fresh.add(event.image.mediaId);
          this.images.update((list) => [...list, event.image]);
          this.drop(key);
          this.announcement.set(`${file.name} uploaded. Add a description.`);
        }
      },
      error: (e: unknown) => {
        const message = e instanceof UploadError ? e.message : `${file.name} could not be uploaded. Try again.`;
        this.patch(key, { error: message });
        this.running.delete(key);
        this.announcement.set(message);
        this.emitBusy();
      },
    });
    this.running.set(key, sub);
  }

  private patch(key: number, change: Partial<InFlight>): void {
    this.uploads.update((list) => list.map((u) => (u.key === key ? { ...u, ...change } : u)));
  }

  private drop(key: number): void {
    const gone = this.uploads().find((u) => u.key === key);
    if (gone?.preview) URL.revokeObjectURL(gone.preview);
    this.uploads.update((list) => list.filter((u) => u.key !== key));
    this.running.delete(key);
    this.emitBusy();
  }

  private emitBusy(): void {
    this.busyChange.emit(this.uploads().some((u) => !u.error));
  }
}
