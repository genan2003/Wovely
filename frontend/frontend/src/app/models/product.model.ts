import { DeliveryEmission } from './delivery-emission';
import { ImageRef, StoredImage } from './media.model';

export interface Product {
    id?: string;
    name: string;
    description: string;
    price: number;
    /** Same amount in whole cents (PLAN.md 7.5); read-only, the server derives it from `price`. */
    priceCents?: number;
    sellerId: string;
    /** Read-only: the cover photo's URL (PLAN.md 7.2); edit `images` instead. */
    imageUrl?: string | null;
    /** Photos in order, the first is the cover (PLAN.md 7.2). */
    images?: StoredImage[];
    category: string;
    categoryPath?: string;
    materials?: string[];
    city?: string;
    region?: string;
    latitude?: number;
    longitude?: number;
    co2EmissionScore: string;
    shippingMethod: string;
    /** Buyers may collect the item from the maker. */
    localPickup?: boolean;
    /** Server-computed (PLAN.md 3.5). */
    deliveryEmission?: DeliveryEmission;
    isHandmade?: boolean;
    handmade?: boolean;
    sellerName?: string;
    averageRating?: number;
    totalReviews?: number;
    stockQuantity?: number;
    lowStockThreshold?: number;
    status?: string;
}

/** A content edit sent to the products service: photos as {mediaId, alt}, never the read-only imageUrl (PLAN.md 7.2). */
export type ListingEdit = Omit<Partial<Product>, 'images' | 'imageUrl'> & { images?: ImageRef[] };
