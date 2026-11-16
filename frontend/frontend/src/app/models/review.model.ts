import { ImageRef, StoredImage } from './media.model';

export interface Review {
    id?: string;
    productId: string;
    userId: string;
    username: string;
    rating: number;
    comment: string;
    /** Uploaded photos (PLAN.md 7.2). */
    photos?: StoredImage[];
    createdAt?: Date;
    /** Server-computed (PLAN.md 3.3); never sent by the client. */
    verifiedPurchase?: boolean;
}

/** POST /api/reviews */
export interface ReviewRequest {
    productId: string;
    rating: number;
    comment: string;
    photos: ImageRef[];
}

export interface ReviewResponse {
    reviews: Review[];
    averageRating: number;
    totalReviews: number;
}
