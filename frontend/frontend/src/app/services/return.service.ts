import { Injectable, signal, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable, tap } from 'rxjs';
import { environment } from '../../environments/environment';
import { OrderItem } from '../models/order.model';
import { IdempotentHttp } from './idempotent-http';

const API_URL = environment.apiUrl + '/returns';

export interface ReturnItem extends OrderItem {
    returnQuantity: number;
}

export interface ReturnRequest {
    id?: string;
    orderId: string;
    orderNumber: string;
    buyerId: string;
    sellerId: string;
    sellerName: string;
    items: ReturnItem[];
    reason: string;
    status: 'PICKED_UP' | 'ARRIVED' | 'INSPECTION' | 'REFUNDED' | 'DENIED';
    totalAmount: number;
    createdAt: Date;
}

@Injectable({
    providedIn: 'root'
})
export class ReturnService {
    private http = inject(HttpClient);
    private idempotent = inject(IdempotentHttp);
    private returns = signal<ReturnRequest[]>([]);

    public getReturns = this.returns.asReadonly();

    public loadBuyerReturns(buyerId: string): void {
        this.http.get<ReturnRequest[]>(`${API_URL}/buyer/${buyerId}`).subscribe(data => {
            this.returns.set(data);
        });
    }

    public loadSellerReturns(sellerId: string): Observable<ReturnRequest[]> {
        return this.http.get<ReturnRequest[]>(`${API_URL}/seller/${sellerId}`);
    }

    public loadAllReturns(): Observable<ReturnRequest[]> {
        return this.http.get<ReturnRequest[]>(`${API_URL}/all`);
    }

    /** Sends only what the server reads, so that a retry has the same body (see IdempotentHttp). */
    public createReturn(req: ReturnRequest): Observable<ReturnRequest> {
        const body = {
            orderId: req.orderId,
            items: req.items.map((i) => ({ productId: i.productId })),
            reason: req.reason,
        };
        return this.idempotent.post<ReturnRequest>(API_URL, body).pipe(
            tap(saved => {
                this.returns.update(prev => [saved, ...prev]);
            })
        );
    }

    public updateStatus(id: string, status: string): Observable<ReturnRequest> {
        return this.http.patch<ReturnRequest>(`${API_URL}/${id}/status`, { status });
    }
}
