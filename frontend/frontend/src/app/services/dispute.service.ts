import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../environments/environment';
import { DecisionRequest, Dispute, DisputePage, DisputeState, OpenDisputeRequest } from '../models/dispute.model';
import { ImageRef } from '../models/media.model';

const url = (orderId: string) => `${environment.apiUrl}/orders/${orderId}/dispute`;
const ADMIN_URL = `${environment.apiUrl}/admin/disputes`;

/**
 * Disputes (PLAN.md 9.2). Every change answers with the dispute as it is now. A request that got no answer isn't sent
 * again blindly: the page loads the dispute and shows whether it went through.
 */
@Injectable({ providedIn: 'root' })
export class DisputeService {
  private http = inject(HttpClient);

  get(orderId: string): Observable<Dispute> {
    return this.http.get<Dispute>(url(orderId));
  }

  open(orderId: string, request: OpenDisputeRequest): Observable<Dispute> {
    return this.http.post<Dispute>(url(orderId), request);
  }

  message(orderId: string, text: string, photos: ImageRef[]): Observable<Dispute> {
    return this.http.post<Dispute>(`${url(orderId)}/messages`, { text, photos });
  }

  contest(orderId: string, text: string, photos: ImageRef[]): Observable<Dispute> {
    return this.http.post<Dispute>(`${url(orderId)}/response`, { action: 'CONTEST', text, photos });
  }

  refund(orderId: string): Observable<Dispute> {
    return this.http.post<Dispute>(`${url(orderId)}/response`, { action: 'REFUND' });
  }

  withdraw(orderId: string): Observable<Dispute> {
    return this.http.post<Dispute>(`${url(orderId)}/withdraw`, {});
  }

  decide(orderId: string, request: DecisionRequest): Observable<Dispute> {
    return this.http.post<Dispute>(`${ADMIN_URL}/${orderId}/decision`, request);
  }

  /** For admins; without a state, everything that hasn't ended. */
  list(state: DisputeState | null, page = 0, size = 20): Observable<DisputePage> {
    let params = new HttpParams().set('page', page).set('size', size);
    if (state) params = params.set('state', state);
    return this.http.get<DisputePage>(ADMIN_URL, { params });
  }
}
