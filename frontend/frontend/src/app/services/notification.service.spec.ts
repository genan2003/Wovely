import { TestBed } from '@angular/core/testing';
import { HttpTestingController } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { of, throwError } from 'rxjs';
import { provideTestDefaults } from '../../testing/test-providers';
import { AuthService } from './auth.service';
import { NotificationService, parseSse, StreamResponse } from './notification.service';
import { AppNotification } from '../models/notification.model';

const note = (id: string, read = false): AppNotification => ({
  id, type: 'ORDER_UPDATE', title: `Order ${id} is on its way`, body: 'Track it.', link: '/cart?tab=shipped',
  read, createdAt: '2026-12-09T10:00:00Z',
});

/** A fetch response whose body yields the given chunks, then stays open until `close()`. */
function streamOf(status: number, chunks: string[] = []) {
  const enc = new TextEncoder();
  let close!: () => void;
  const closed = new Promise<void>((r) => (close = r));
  let i = 0;
  const res: StreamResponse = {
    ok: status >= 200 && status < 300,
    status,
    body: {
      getReader: () => ({
        read: async () => {
          if (i < chunks.length) return { done: false, value: enc.encode(chunks[i++]) };
          await closed;
          return { done: true, value: undefined };
        },
        cancel: async () => close(),
      }),
    },
  };
  return { res, close };
}

const tick = () => new Promise((r) => setTimeout(r, 0));

describe('parseSse', () => {
  it('splits events, joins multi-line data, keeps an unfinished event and ignores comments', () => {
    const { events, rest } = parseSse(': keep-alive\n\nevent:unread\ndata:{"count":2}\n\nevent:notification\nid:n-1\ndata:{"a":\ndata:1}\n\nevent:unr');
    expect(events).toEqual([
      { event: 'unread', data: '{"count":2}', id: undefined },
      { event: 'notification', data: '{"a":\n1}', id: 'n-1' },
    ]);
    expect(rest).toBe('event:unr');
  });

  it('accepts CRLF line endings and a space after the colon', () => {
    expect(parseSse('event: unread\r\ndata: {"count":1}\r\n\r\n').events).toEqual([
      { event: 'unread', data: '{"count":1}', id: undefined },
    ]);
  });
});

describe('NotificationService', () => {
  let http: HttpTestingController;
  let service: NotificationService;
  let token: string;
  const refresh = vi.fn();

  beforeEach(() => {
    token = 't1';
    refresh.mockReset();
    TestBed.configureTestingModule({
      providers: [
        ...provideTestDefaults(),
        { provide: AuthService, useValue: { accessToken: () => token, refreshAccessToken: refresh, user: signal({ id: 'buyer-1' }) } },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    service = TestBed.inject(NotificationService);
  });

  afterEach(() => service.stop());

  function loadFirstPage(items: AppNotification[] = [note('1')], unread = 1) {
    http.expectOne('/api/notifications?page=0&size=10').flush({ items, page: 0, size: 10, total: items.length, unread });
  }

  it('loads the latest entries and opens the stream with the access token', async () => {
    const { res } = streamOf(200);
    const fetchFn = vi.fn().mockResolvedValue(res);
    service.fetchImpl = fetchFn;

    service.start();
    loadFirstPage();
    await tick();

    expect(service.items().map((n) => n.id)).toEqual(['1']);
    expect(service.unread()).toBe(1);
    const [url, init] = fetchFn.mock.calls[0];
    expect(url).toBe('/api/notifications/stream');
    expect(init.headers.Authorization).toBe('Bearer t1');
    expect(init.headers.Accept).toBe('text/event-stream');
  });

  it('puts live notifications first, without duplicates, and follows the unread count', async () => {
    const { res } = streamOf(200, [
      'event:notification\ndata:' + JSON.stringify(note('2')) + '\n\n',
      'event:notification\ndata:' + JSON.stringify(note('2')) + '\n\nevent:unread\ndata:{"count":5}\n\n',
    ]);
    service.fetchImpl = vi.fn().mockResolvedValue(res);

    service.start();
    loadFirstPage();
    await tick(); await tick(); await tick();

    expect(service.items().map((n) => n.id)).toEqual(['2', '1']);
    expect(service.latest()?.id).toBe('2');
    expect(service.unread()).toBe(5);
    expect(service.connected()).toBe(true);
  });

  it('refreshes an expired token once and reconnects with the new one', async () => {
    const ok = streamOf(200);
    const fetchFn = vi.fn().mockResolvedValueOnce(streamOf(401).res).mockResolvedValueOnce(ok.res);
    service.fetchImpl = fetchFn;
    refresh.mockImplementation(() => { token = 't2'; return of('t2'); });

    service.start();
    loadFirstPage();
    await tick(); await tick(); await tick();

    expect(refresh).toHaveBeenCalledTimes(1);
    expect(fetchFn).toHaveBeenCalledTimes(2);
    expect(fetchFn.mock.calls[1][1].headers.Authorization).toBe('Bearer t2');
  });

  it('gives up when the session cannot be refreshed', async () => {
    const fetchFn = vi.fn().mockResolvedValue(streamOf(401).res);
    service.fetchImpl = fetchFn;
    refresh.mockReturnValue(throwError(() => new Error('expired')));

    service.start();
    loadFirstPage();
    await tick(); await tick(); await tick();

    expect(fetchFn).toHaveBeenCalledTimes(1);
    expect(service.connected()).toBe(false);
  });

  it('marks one entry read straight away and tells the server', () => {
    service.items.set([note('1'), note('2')]);
    service.unread.set(2);

    service.markRead(note('1'));

    expect(service.items()[0].read).toBe(true);
    expect(service.unread()).toBe(1);
    const req = http.expectOne('/api/notifications/1/read');
    expect(req.request.method).toBe('POST');
    req.flush(null, { status: 204, statusText: 'No Content' });
  });

  it('does not count an already read entry twice', () => {
    service.items.set([note('1', true)]);
    service.unread.set(0);
    service.markRead(note('1', true));
    http.expectNone('/api/notifications/1/read');
    expect(service.unread()).toBe(0);
  });

  it('marks everything read', () => {
    service.items.set([note('1'), note('2')]);
    service.unread.set(2);
    service.markAllRead().subscribe();
    http.expectOne('/api/notifications/read-all').flush({ updated: 2 });
    expect(service.items().every((n: AppNotification) => n.read)).toBe(true);
    expect(service.unread()).toBe(0);
  });

  it('stop() closes the stream and forgets the inbox', async () => {
    const s = streamOf(200);
    service.fetchImpl = vi.fn().mockResolvedValue(s.res);
    service.start();
    loadFirstPage();
    await tick();

    service.stop();

    expect(service.items()).toEqual([]);
    expect(service.unread()).toBe(0);
    expect(service.connected()).toBe(false);
  });

  it('does nothing without a session', () => {
    token = '';
    const fetchFn = vi.fn();
    service.fetchImpl = fetchFn;
    service.start();
    http.expectNone('/api/notifications?page=0&size=10');
    expect(fetchFn).not.toHaveBeenCalled();
  });
});
