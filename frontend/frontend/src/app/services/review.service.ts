import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';
import { ReviewRequest, Review, ReviewResponse } from '../models/review.model';
import { environment } from '../../environments/environment';

const API_URL = environment.apiUrl + '/reviews';

@Injectable({
    providedIn: 'root'
})
export class ReviewService {
    private http = inject(HttpClient);

    getReviewsByProductId(productId: string): Observable<ReviewResponse> {
        return this.http.get<ReviewResponse>(`${API_URL}/product/${productId}`);
    }

    /** Author and verified purchase are set by the server; photos are uploaded media (PLAN.md 7.2). */
    createReview(review: ReviewRequest): Observable<Review> {
        return this.http.post<Review>(API_URL, review);
    }
}
