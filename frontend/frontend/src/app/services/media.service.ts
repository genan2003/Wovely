import { HttpClient, HttpErrorResponse, HttpEventType, HttpXhrBackend } from '@angular/common/http';
import { Injectable, InjectionToken, inject } from '@angular/core';
import { Observable, catchError, concat, filter, map, of, switchMap, throwError } from 'rxjs';
import { environment } from '../../environments/environment';
import { ACCEPTED_TYPES, MAX_UPLOAD_BYTES, MediaItem, MediaPurpose, UploadEvent, UploadTicket } from '../models/media.model';

/**
 * The client for the pre-signed PUT to the object store. It bypasses the app's interceptors on purpose: the
 * request must not carry the user's bearer token (it goes to storage, not our API), and it runs on XHR because the
 * fetch backend cannot report upload progress. Tests replace it with the testing HttpClient.
 */
export const UPLOAD_HTTP = new InjectionToken<HttpClient>('UPLOAD_HTTP', {
  providedIn: 'root',
  factory: () => new HttpClient(inject(HttpXhrBackend)),
});

const API = `${environment.apiUrl}/media`;

/** A message the uploader can show as it is. */
export class UploadError extends Error {}

/**
 * Uploads a photo the way the media service expects (PLAN.md 8.1): ticket → PUT straight to the store (type and size
 * are signed) → confirm, where the server checks the file and removes its location data.
 */
@Injectable({ providedIn: 'root' })
export class MediaService {
  private http = inject(HttpClient);
  private uploadHttp = inject(UPLOAD_HTTP);

  /** Checked before anything is sent; the server checks again. */
  static problemWith(file: File): string | null {
    if (!(ACCEPTED_TYPES as readonly string[]).includes(file.type)) {
      return `${file.name} isn't a JPEG, PNG or WebP photo.`;
    }
    if (file.size > MAX_UPLOAD_BYTES) {
      return `${file.name} is larger than 8 MB.`;
    }
    return null;
  }

  upload(file: File, purpose: MediaPurpose): Observable<UploadEvent> {
    const problem = MediaService.problemWith(file);
    if (problem) {
      return throwError(() => new UploadError(problem));
    }
    return this.http
      .post<UploadTicket>(`${API}/uploads`, { purpose, contentType: file.type, sizeBytes: file.size })
      .pipe(
        catchError((e) => throwError(() => this.explain(e, 'The upload could not start.'))),
        switchMap((ticket) =>
          concat(
            this.put(ticket, file),
            this.confirm(ticket.id).pipe(
              map((item): UploadEvent => ({
                kind: 'done',
                image: { mediaId: item.id, alt: '', width: item.width ?? 0, height: item.height ?? 0, urls: item.urls! },
              }))
            )
          )
        )
      );
  }

  /** Best effort, for photos uploaded but then removed before saving. Attached photos are cleaned up by the server. */
  discard(mediaId: string): void {
    this.http.delete(`${API}/${mediaId}`).pipe(catchError(() => of(null))).subscribe();
  }

  private put(ticket: UploadTicket, file: File): Observable<UploadEvent> {
    return this.uploadHttp
      .request('PUT', ticket.uploadUrl, { body: file, headers: ticket.headers, reportProgress: true, observe: 'events' })
      .pipe(
        filter((e) => e.type === HttpEventType.UploadProgress),
        map((e): UploadEvent => {
          const total = 'total' in e && e.total ? e.total : file.size;
          const loaded = 'loaded' in e ? e.loaded : 0;
          return { kind: 'progress', percent: Math.min(100, Math.round((loaded / total) * 100)) };
        }),
        catchError(() => throwError(() => new UploadError(`${file.name} could not be uploaded. Try again.`)))
      );
  }

  private confirm(id: string): Observable<MediaItem> {
    return this.http
      .post<MediaItem>(`${API}/${id}/confirm`, null)
      .pipe(catchError((e) => throwError(() => this.explain(e, 'The photo could not be checked.'))));
  }

  /** 422 carries the reason the photo was refused ("Only JPEG, PNG and WebP images are accepted"). */
  private explain(e: unknown, fallback: string): UploadError {
    if (e instanceof HttpErrorResponse && typeof e.error?.message === 'string' && e.status >= 400 && e.status < 500) {
      return new UploadError(e.error.message);
    }
    return new UploadError(fallback + ' Try again.');
  }
}
