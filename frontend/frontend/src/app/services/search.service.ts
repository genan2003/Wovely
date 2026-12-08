import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { Observable, catchError, map, of, throwError } from 'rxjs';
import { environment } from '../../environments/environment';
import { Product } from '../models/product.model';
import { classifyDelivery } from '../models/delivery-emission';
import {
  CatalogPage,
  PhotoLookupResult,
  SearchHit,
  SearchState,
  SearchSuggestion,
  noFacets,
} from '../models/search.model';
import { ProductService } from './product.service';

const SEARCH_URL = environment.apiUrl + '/search';
export const PAGE_SIZE = 24;

/**
 * Catalog search (PLAN.md 8.2). Asks the search service; when it is unavailable (the gateway answers 503 with
 * `X-Search-Fallback`, or the call fails outright) the same filters run against the plain products catalog,
 * without ranking, typo tolerance or facet counts. A 400 is the buyer's input and is not hidden by a fallback.
 */
@Injectable({ providedIn: 'root' })
export class SearchService {
  private http = inject(HttpClient);
  private products = inject(ProductService);

  search(state: SearchState): Observable<CatalogPage> {
    return this.http.get<CatalogPage['result']>(SEARCH_URL, { params: toParams(state) }).pipe(
      map((result) => ({ result, fallback: false })),
      catchError((err: HttpErrorResponse) =>
        isUnavailable(err) ? this.fromCatalog(state) : throwError(() => err),
      ),
    );
  }

  /** Listing names for the search box; an empty list whenever search can't answer. */
  suggest(q: string): Observable<SearchSuggestion[]> {
    const text = q.trim();
    if (text.length < 2) {
      return of([]);
    }
    return this.http
      .get<SearchSuggestion[]>(`${SEARCH_URL}/suggest`, { params: { q: text, limit: 6 } })
      .pipe(catchError(() => of([])));
  }

  /** The seller's own listings that look like an uploaded LOOKUP photo (PLAN.md 7.3). Errors are passed on. */
  photoLookup(mediaId: string): Observable<PhotoLookupResult> {
    return this.http.post<PhotoLookupResult>(`${SEARCH_URL}/photo-lookup`, { mediaId });
  }

  private fromCatalog(state: SearchState): Observable<CatalogPage> {
    return this.products
      .getAllProducts({
        q: state.q,
        category: state.categories[0] ?? '',
        deliveryEmission: state.deliveryEmission,
        localPickup: state.localPickup,
        isHandmade: state.handmade,
        city: state.city,
        minPrice: state.minPrice,
        maxPrice: state.maxPrice,
        page: state.page,
        size: PAGE_SIZE,
      })
      .pipe(
        map((list) => {
          const items = (list ?? []).map(hitFromProduct);
          return {
            fallback: true,
            result: { total: items.length, page: state.page, size: PAGE_SIZE, sort: 'newest' as const, items, facets: noFacets() },
          };
        }),
      );
  }
}

function isUnavailable(err: HttpErrorResponse): boolean {
  return err.status === 0 || err.status >= 500 || err.headers?.has('X-Search-Fallback');
}

/** Only the parameters that are set; repeated `category` / `material` for multiple values. */
export function toParams(s: SearchState): HttpParams {
  let p = new HttpParams();
  const set = (key: string, value: string | number | boolean | null) => {
    if (value !== null && value !== '' && value !== false) p = p.set(key, String(value));
  };
  set('q', s.q.trim());
  s.categories.forEach((c) => (p = p.append('category', c)));
  s.materials.forEach((m) => (p = p.append('material', m)));
  set('deliveryEmission', s.deliveryEmission);
  set('minPrice', s.minPrice);
  set('maxPrice', s.maxPrice);
  set('minRating', s.minRating);
  set('handmade', s.handmade);
  set('localPickup', s.localPickup);
  set('inStock', s.inStock);
  set('city', s.city.trim());
  set('near', s.near);
  if (s.near) set('radiusKm', s.radiusKm);
  set('sort', s.sort);
  if (s.page > 0) set('page', s.page);
  set('size', PAGE_SIZE);
  return p;
}

/** A catalog listing shown with the same card as a search hit. */
export function hitFromProduct(p: Product): SearchHit {
  return {
    id: p.id ?? '',
    name: p.name,
    sellerId: p.sellerId,
    price: p.price,
    priceCents: p.priceCents ?? Math.round(p.price * 100),
    images: p.images?.slice(0, 1) ?? [],
    city: p.city ?? null,
    region: p.region ?? null,
    category: p.category ?? null,
    categoryPath: p.categoryPath ?? null,
    deliveryEmission: p.deliveryEmission ?? classifyDelivery(p.shippingMethod, p.co2EmissionScore, p.localPickup),
    localPickup: !!p.localPickup,
    handmade: !!(p.isHandmade ?? p.handmade),
    averageRating: p.averageRating ?? 0,
    totalReviews: p.totalReviews ?? 0,
    inStock: (p.stockQuantity ?? 1) > 0,
    distanceKm: null,
  };
}

/** What the cart and favourites need from a hit. */
export function productFromHit(h: SearchHit): Product {
  return {
    id: h.id, name: h.name, description: '', price: h.price, priceCents: h.priceCents, sellerId: h.sellerId,
    images: h.images, category: h.category ?? '', categoryPath: h.categoryPath ?? undefined, city: h.city ?? undefined,
    co2EmissionScore: '', shippingMethod: '', localPickup: h.localPickup, deliveryEmission: h.deliveryEmission ?? undefined,
    averageRating: h.averageRating, totalReviews: h.totalReviews,
  };
}
