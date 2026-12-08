import { DeliveryEmission, DeliveryEmissionFilter } from './delivery-emission';
import { StoredImage } from './media.model';

/** Sort orders of GET /api/search (PLAN.md 8.2). */
export type SearchSort = 'relevance' | 'newest' | 'price_asc' | 'price_desc' | 'rating' | 'distance';

/** What the buyer asked for; mirrored in the page URL so a search can be shared and the back button works. */
export interface SearchState {
  q: string;
  categories: string[];
  materials: string[];
  deliveryEmission: DeliveryEmissionFilter;
  minPrice: number | null;
  maxPrice: number | null;
  minRating: number | null;
  handmade: boolean;
  localPickup: boolean;
  inStock: boolean;
  city: string;
  /** "lat,lon" when the buyer chose "Near me". */
  near: string;
  radiusKm: number | null;
  sort: SearchSort | '';
  page: number;
}

export function emptySearch(): SearchState {
  return {
    q: '', categories: [], materials: [], deliveryEmission: '', minPrice: null, maxPrice: null, minRating: null,
    handmade: false, localPickup: false, inStock: false, city: '', near: '', radiusKm: null, sort: '', page: 0,
  };
}

/** One listing card, as the search service returns it. */
export interface SearchHit {
  id: string;
  name: string;
  sellerId: string;
  price: number;
  priceCents: number;
  /** The cover only, same shape as a listing's images. */
  images: StoredImage[];
  city: string | null;
  region: string | null;
  category: string | null;
  categoryPath: string | null;
  deliveryEmission: DeliveryEmission | null;
  localPickup: boolean;
  handmade: boolean;
  averageRating: number;
  totalReviews: number;
  inStock: boolean;
  distanceKm: number | null;
}

export interface FacetBucket {
  value: string;
  count: number;
}

export interface FacetRange {
  key: string;
  from: number | null;
  to: number | null;
  count: number;
}

export interface SearchFacets {
  category: FacetBucket[];
  materials: FacetBucket[];
  deliveryEmission: FacetBucket[];
  price: FacetRange[];
  rating: FacetRange[];
}

export interface SearchResult {
  total: number;
  page: number;
  size: number;
  sort: SearchSort;
  items: SearchHit[];
  facets: SearchFacets;
}

export interface SearchSuggestion {
  id: string;
  name: string;
}

/** A search answer, and whether it came from the plain products catalog because search was unavailable. */
export interface CatalogPage {
  result: SearchResult;
  fallback: boolean;
}

export function noFacets(): SearchFacets {
  return { category: [], materials: [], deliveryEmission: [], price: [], rating: [] };
}

/** How a photo lookup matched (PLAN.md 7.3): CLIP embedding, pHash fallback (near-duplicates only), or nothing. */
export type PhotoLookupMethod = 'EMBEDDING' | 'PHASH' | 'NONE';

/** One of the seller's own listings that looks like the photo. */
export interface PhotoMatch {
  productId: string;
  name: string;
  price: number;
  priceCents: number;
  images: StoredImage[];
  stockQuantity: number;
  status: string | null;
  /** 0–1. */
  similarity: number;
}

export interface PhotoLookupResult {
  method: PhotoLookupMethod;
  matches: PhotoMatch[];
}
