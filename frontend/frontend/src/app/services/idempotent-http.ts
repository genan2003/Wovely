import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Observable, defer, tap } from 'rxjs';

/** True when nobody told us what became of the request: it may or may not have gone through. */
export function isUnanswered(err: unknown): boolean {
  return err instanceof HttpErrorResponse && [0, 502, 503, 504].includes(err.status);
}

/** 409 with Retry-After: the first request with this key is still running (a plain 409 is a business conflict). */
function isStillRunning(err: unknown): boolean {
  return err instanceof HttpErrorResponse && err.status === 409 && err.headers.has('Retry-After');
}

/** 128 random bits. Not crypto.randomUUID(), which browsers only offer on HTTPS and localhost. */
function newKey(): string {
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) => b.toString(16).padStart(2, '0')).join('');
}

/**
 * POSTs that must take effect once (PLAN.md 10.4, ADR 0017). If an attempt gets no answer, sending the same request
 * again reuses its `Idempotency-Key`, so the server replays the first outcome instead of, say, placing a second order.
 * The body must be identical on a retry: leave timestamps and other volatile fields out.
 */
@Injectable({ providedIn: 'root' })
export class IdempotentHttp {
  private http = inject(HttpClient);
  /** Keys of requests whose outcome is still unknown, by URL and body. */
  private pending = new Map<string, string>();

  post<T>(url: string, body: unknown): Observable<T> {
    return defer(() => {
      const request = `${url}\n${JSON.stringify(body)}`;
      const key = this.pending.get(request) ?? newKey();
      this.pending.set(request, key);
      return this.http.post<T>(url, body, { headers: { 'Idempotency-Key': key } }).pipe(
        tap({
          next: () => this.pending.delete(request),
          error: (err: unknown) => {
            if (!isUnanswered(err) && !isStillRunning(err)) {
              this.pending.delete(request);
            }
          },
        })
      );
    });
  }
}
