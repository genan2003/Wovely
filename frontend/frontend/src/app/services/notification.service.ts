import { Injectable, inject, signal } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable, firstValueFrom, tap } from 'rxjs';
import { environment } from '../../environments/environment';
import { AuthService } from './auth.service';
import {
  AppNotification, NotificationPage, NotificationPreferences, NotificationPreferencesUpdate,
} from '../models/notification.model';

const API = environment.apiUrl + '/notifications';
const FIRST_PAGE = 10;
const MAX_BACKOFF_MS = 30_000;

/** The part of a fetch `Response` the stream reader needs (a seam for tests). */
export interface StreamResponse {
  ok: boolean;
  status: number;
  body: { getReader(): { read(): Promise<{ done: boolean; value?: Uint8Array }>; cancel(): Promise<void> } } | null;
}
export type FetchFn = (url: string, init: { headers: Record<string, string>; signal: AbortSignal; cache: RequestCache }) =>
  Promise<StreamResponse>;

export interface SseEvent { event: string; data: string; id?: string }

/**
 * Splits a Server-Sent Events buffer into complete events; `rest` is an unfinished event to keep for the next chunk.
 * Comments (`: keep-alive`) are skipped.
 */
export function parseSse(buffer: string): { events: SseEvent[]; rest: string } {
  const normalised = buffer.replace(/\r\n?/g, '\n');
  const blocks = normalised.split('\n\n');
  const rest = blocks.pop() ?? '';
  const events: SseEvent[] = [];
  for (const block of blocks) {
    let event = 'message';
    let id: string | undefined;
    const data: string[] = [];
    for (const line of block.split('\n')) {
      if (!line || line.startsWith(':')) continue;
      const colon = line.indexOf(':');
      const field = colon < 0 ? line : line.slice(0, colon);
      const value = colon < 0 ? '' : line.slice(colon + 1).replace(/^ /, '');
      if (field === 'event') event = value;
      else if (field === 'data') data.push(value);
      else if (field === 'id') id = value;
    }
    if (data.length) events.push({ event, data: data.join('\n'), id });
  }
  return { events, rest };
}

/**
 * In-app notifications (PLAN.md 8.3): the latest entries and the unread count as signals, kept live over SSE.
 * `EventSource` cannot send the bearer token (which only lives in memory), so the stream is read with `fetch`.
 * A 401 refreshes the session once and reconnects; other failures reconnect with back-off (1 s … 30 s).
 */
@Injectable({ providedIn: 'root' })
export class NotificationService {
  private http = inject(HttpClient);
  private auth = inject(AuthService);
  fetchImpl: FetchFn = (url, init) => fetch(url, init) as Promise<StreamResponse>;

  /** Newest first: the first page, plus whatever arrived live since. */
  readonly items = signal<AppNotification[]>([]);
  readonly unread = signal(0);
  /** The last notification that arrived live (announced to screen readers). */
  readonly latest = signal<AppNotification | null>(null);
  readonly connected = signal(false);

  private running = false;
  private abort: AbortController | null = null;
  private retry: ReturnType<typeof setTimeout> | null = null;
  private attempt = 0;

  start(): void {
    if (this.running || !this.auth.accessToken()) return;
    this.running = true;
    this.page(0, FIRST_PAGE).subscribe({
      next: (p) => {
        this.items.set(Array.isArray(p?.items) ? p.items : []);
        this.unread.set(Number(p?.unread) || 0);
      },
      error: () => {},
    });
    void this.connect(false);
  }

  stop(): void {
    this.running = false;
    if (this.retry) clearTimeout(this.retry);
    this.retry = null;
    this.abort?.abort();
    this.abort = null;
    this.attempt = 0;
    this.connected.set(false);
    this.items.set([]);
    this.unread.set(0);
    this.latest.set(null);
  }

  page(page: number, size: number): Observable<NotificationPage> {
    return this.http.get<NotificationPage>(`${API}?page=${page}&size=${size}`);
  }

  markRead(n: AppNotification): void {
    if (n.read) return;
    this.items.update((list) => list.map((x) => (x.id === n.id ? { ...x, read: true } : x)));
    this.unread.update((c) => Math.max(0, c - 1));
    this.http.post<void>(`${API}/${n.id}/read`, null).subscribe({ error: () => {} });
  }

  markAllRead(): Observable<{ updated: number }> {
    return this.http.post<{ updated: number }>(`${API}/read-all`, null).pipe(
      tap(() => {
        this.items.update((list) => list.map((x) => ({ ...x, read: true })));
        this.unread.set(0);
      }),
    );
  }

  getPreferences(): Observable<NotificationPreferences> {
    return this.http.get<NotificationPreferences>(`${API}/preferences`);
  }

  updatePreferences(change: NotificationPreferencesUpdate): Observable<NotificationPreferences> {
    return this.http.put<NotificationPreferences>(`${API}/preferences`, change);
  }

  private async connect(afterRefresh: boolean): Promise<void> {
    if (!this.running) return;
    const token = this.auth.accessToken();
    if (!token) return;
    const abort = new AbortController();
    this.abort = abort;
    let res: StreamResponse;
    try {
      res = await this.fetchImpl(`${API}/stream`, {
        headers: { Authorization: `Bearer ${token}`, Accept: 'text/event-stream' },
        signal: abort.signal,
        cache: 'no-store',
      });
    } catch {
      this.reconnectLater();
      return;
    }
    if (res.status === 401) {
      if (afterRefresh) return this.giveUp();
      try {
        await firstValueFrom(this.auth.refreshAccessToken());
      } catch {
        return this.giveUp();
      }
      return this.connect(true);
    }
    if (!res.ok || !res.body) {
      this.reconnectLater();
      return;
    }
    this.attempt = 0;
    this.connected.set(true);
    await this.read(res.body.getReader(), abort);
    this.connected.set(false);
    if (!abort.signal.aborted) this.reconnectLater();
  }

  private async read(reader: ReturnType<NonNullable<StreamResponse['body']>['getReader']>, abort: AbortController) {
    const decoder = new TextDecoder();
    abort.signal.addEventListener('abort', () => void reader.cancel().catch(() => {}));
    let buffer = '';
    try {
      for (;;) {
        const { done, value } = await reader.read();
        if (done || abort.signal.aborted) return;
        const parsed = parseSse(buffer + decoder.decode(value, { stream: true }));
        buffer = parsed.rest;
        parsed.events.forEach((e) => this.onEvent(e));
      }
    } catch {
      // network drop: reconnect
    }
  }

  private onEvent(e: SseEvent): void {
    let data: unknown;
    try {
      data = JSON.parse(e.data);
    } catch {
      return;
    }
    if (e.event === 'unread') {
      this.unread.set(Number((data as { count?: number }).count) || 0);
    } else if (e.event === 'notification') {
      const n = data as AppNotification;
      if (!n?.id) return;
      this.items.update((list) => [n, ...list.filter((x) => x.id !== n.id)]);
      this.latest.set(n);
    }
  }

  private reconnectLater(): void {
    if (!this.running) return;
    const delay = Math.min(MAX_BACKOFF_MS, 1000 * 2 ** this.attempt++);
    this.retry = setTimeout(() => void this.connect(false), delay);
  }

  private giveUp(): void {
    this.connected.set(false);
    this.running = false;
  }
}
