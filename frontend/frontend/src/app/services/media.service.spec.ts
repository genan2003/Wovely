import { TestBed } from '@angular/core/testing';
import { HttpClient, HttpEventType } from '@angular/common/http';
import { HttpTestingController } from '@angular/common/http/testing';

import { MediaService, UPLOAD_HTTP, UploadError } from './media.service';
import { provideTestDefaults } from '../../testing/test-providers';
import { UploadEvent } from '../models/media.model';

const ticket = {
  id: 'm-1',
  uploadUrl: 'http://localhost:4200/wovely-media/incoming/m-1?X-Amz-Signature=abc',
  method: 'PUT',
  headers: { 'Content-Type': 'image/jpeg' },
  urlExpiresAt: '2026-11-16T10:15:00Z',
  confirmBy: '2026-11-16T11:00:00Z',
};

/** PLAN.md 8.1 / 7.2 — ticket, direct PUT, confirm. */
describe('MediaService', () => {
  let http: HttpTestingController;
  let media: MediaService;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        ...provideTestDefaults(),
        // the real token bypasses interceptors on XHR; in tests it is the testing client
        { provide: UPLOAD_HTTP, useFactory: () => TestBed.inject(HttpClient) },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    media = TestBed.inject(MediaService);
  });

  afterEach(() => http.verify());

  const photo = (type = 'image/jpeg', size = 5000) => new File([new Uint8Array(size)], 'basket.jpg', { type });

  it('asks for a ticket, puts the file to the signed URL, then confirms', () => {
    const events: UploadEvent[] = [];
    media.upload(photo(), 'LISTING').subscribe((e) => events.push(e));

    const create = http.expectOne('/api/media/uploads');
    expect(create.request.body).toEqual({ purpose: 'LISTING', contentType: 'image/jpeg', sizeBytes: 5000 });
    create.flush(ticket);

    const put = http.expectOne(ticket.uploadUrl);
    expect(put.request.method).toBe('PUT');
    expect(put.request.headers.get('Content-Type')).toBe('image/jpeg');
    expect(put.request.headers.has('Authorization')).toBe(false);
    expect(put.request.body).toBeInstanceOf(File);
    put.event({ type: HttpEventType.UploadProgress, loaded: 2500, total: 5000 });
    put.flush(null);

    const confirm = http.expectOne('/api/media/m-1/confirm');
    expect(confirm.request.method).toBe('POST');
    confirm.flush({ id: 'm-1', status: 'READY', width: 480, height: 640, urls: { thumb: '/t', card: '/c', full: '/f' } });

    expect(events[0]).toEqual({ kind: 'progress', percent: 50 });
    expect(events.at(-1)).toEqual({
      kind: 'done',
      image: { mediaId: 'm-1', alt: '', width: 480, height: 640, urls: { thumb: '/t', card: '/c', full: '/f' } },
    });
  });

  it('refuses other types and files over 8 MB without calling the server', () => {
    const errors: string[] = [];
    media.upload(photo('image/svg+xml'), 'REVIEW').subscribe({ error: (e: UploadError) => errors.push(e.message) });
    media.upload(photo('image/jpeg', 8 * 1024 * 1024 + 1), 'REVIEW').subscribe({ error: (e: UploadError) => errors.push(e.message) });

    expect(errors).toEqual(["basket.jpg isn't a JPEG, PNG or WebP photo.", 'basket.jpg is larger than 8 MB.']);
    http.expectNone('/api/media/uploads');
  });

  it('passes on why the server refused the photo', () => {
    let error: UploadError | undefined;
    media.upload(photo(), 'REVIEW').subscribe({ error: (e) => (error = e) });
    http.expectOne('/api/media/uploads').flush(ticket);
    http.expectOne(ticket.uploadUrl).flush(null);
    http.expectOne('/api/media/m-1/confirm').flush(
      { message: 'Only JPEG, PNG and WebP images are accepted' }, { status: 422, statusText: 'Unprocessable' });

    expect(error).toBeInstanceOf(UploadError);
    expect(error?.message).toBe('Only JPEG, PNG and WebP images are accepted');
  });

  it('says plainly when the upload itself failed', () => {
    let error: UploadError | undefined;
    media.upload(photo(), 'REVIEW').subscribe({ error: (e) => (error = e) });
    http.expectOne('/api/media/uploads').flush(ticket);
    http.expectOne(ticket.uploadUrl).flush(null, { status: 403, statusText: 'SignatureDoesNotMatch' });

    expect(error?.message).toBe('basket.jpg could not be uploaded. Try again.');
    http.expectNone('/api/media/m-1/confirm');
  });

  it('discards an unsaved upload quietly', () => {
    media.discard('m-1');
    http.expectOne({ method: 'DELETE', url: '/api/media/m-1' }).flush(null, { status: 409, statusText: 'In use' });
  });
});
