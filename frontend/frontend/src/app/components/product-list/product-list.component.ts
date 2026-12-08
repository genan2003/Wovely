import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  OnInit,
  computed,
  inject,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { DecimalPipe, NgOptimizedImage } from '@angular/common';
import { ActivatedRoute, ParamMap, Router, RouterLink } from '@angular/router';
import { Subject, debounceTime, distinctUntilChanged, switchMap } from 'rxjs';
import { PublicUserService } from '../../services/public-user.service';
import { FavoriteService } from '../../services/favorite.service';
import { CartService } from '../../services/cart.service';
import { ToastService } from '../../services/toast.service';
import { PAGE_SIZE, SearchService, productFromHit } from '../../services/search.service';
import { DeliveryEmission, DeliveryEmissionFilter } from '../../models/delivery-emission';
import {
  CatalogPage,
  FacetRange,
  SearchHit,
  SearchSort,
  SearchState,
  SearchSuggestion,
  emptySearch,
} from '../../models/search.model';
import { EmissionBadgeComponent } from '../shared/emission-badge/emission-badge.component';
import { EmptyStateComponent } from '../shared/empty-state/empty-state.component';
import { RatingComponent } from '../shared/rating/rating.component';
import { ImageFallbackDirective } from '../../directives/image-fallback.directive';

/** An active filter, shown as a sewn-in label above the results; clicking it removes the filter. */
export interface ActiveFilter {
  label: string;
  remove: Partial<SearchState>;
}

const SORTS: { value: SearchSort | ''; label: string }[] = [
  { value: '', label: 'Recommended' },
  { value: 'newest', label: 'Newest' },
  { value: 'price_asc', label: 'Price, low to high' },
  { value: 'price_desc', label: 'Price, high to low' },
  { value: 'rating', label: 'Best rated' },
  { value: 'distance', label: 'Nearest' },
];

const DELIVERY_LABELS: Record<DeliveryEmissionFilter, string> = {
  '': 'Any delivery',
  LOW: 'Eco-friendly',
  ZERO: 'Zero-emission only',
};

/** Materials shown before "Show all". */
export const MATERIALS_FOLDED = 8;
export const NEAR_RADIUS_KM = 50;

/** Reads a search from the page URL (PLAN.md 8.2); unknown or malformed values are dropped. */
export function stateFromParams(p: ParamMap): SearchState {
  const num = (k: string) => {
    const v = p.get(k);
    const n = v === null || v === '' ? NaN : Number(v);
    return Number.isFinite(n) && n >= 0 ? n : null;
  };
  const delivery = p.get('deliveryEmission');
  const sort = p.get('sort') as SearchSort | null;
  return {
    ...emptySearch(),
    q: p.get('q') ?? '',
    categories: p.getAll('category'),
    materials: p.getAll('material'),
    deliveryEmission: delivery === 'LOW' || delivery === 'ZERO' ? delivery : '',
    minPrice: num('minPrice'),
    maxPrice: num('maxPrice'),
    minRating: num('minRating'),
    handmade: p.get('handmade') === 'true',
    localPickup: p.get('localPickup') === 'true',
    inStock: p.get('inStock') === 'true',
    city: p.get('city') ?? '',
    near: /^-?\d+(\.\d+)?,-?\d+(\.\d+)?$/.test(p.get('near') ?? '') ? p.get('near')! : '',
    radiusKm: num('radiusKm'),
    sort: SORTS.some((s) => s.value === sort) ? (sort as SearchSort) : '',
    page: Math.floor(num('page') ?? 0),
  };
}

/** The URL query for a search: only what is set. */
export function paramsFromState(s: SearchState): Record<string, string | string[] | null> {
  const v = (x: string | number | boolean | null) => (x === null || x === '' || x === false ? null : String(x));
  return {
    q: v(s.q.trim()),
    category: s.categories.length ? s.categories : null,
    material: s.materials.length ? s.materials : null,
    deliveryEmission: v(s.deliveryEmission),
    minPrice: v(s.minPrice),
    maxPrice: v(s.maxPrice),
    minRating: v(s.minRating),
    handmade: v(s.handmade),
    localPickup: v(s.localPickup),
    inStock: v(s.inStock),
    city: v(s.city.trim()),
    near: v(s.near),
    radiusKm: s.near ? v(s.radiusKm) : null,
    sort: v(s.sort),
    page: s.page > 0 ? String(s.page) : null,
  };
}

@Component({
  selector: 'app-product-list',
  imports: [
    RouterLink,
    EmissionBadgeComponent,
    EmptyStateComponent,
    RatingComponent,
    ImageFallbackDirective,
    DecimalPipe,
    NgOptimizedImage,
  ],
  templateUrl: './product-list.component.html',
  styleUrl: './product-list.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ProductListComponent implements OnInit {
  private searchService = inject(SearchService);
  private publicUserService = inject(PublicUserService);
  private cartService = inject(CartService);
  public favoriteService = inject(FavoriteService);
  private route = inject(ActivatedRoute);
  private router = inject(Router);
  private toast = inject(ToastService);
  private destroyRef = inject(DestroyRef);

  readonly sorts = SORTS;
  readonly pageSize = PAGE_SIZE;

  /** The search the URL describes. */
  readonly state = signal<SearchState>(emptySearch());
  readonly page = signal<CatalogPage | null>(null);
  readonly loading = signal(true);
  readonly loadFailed = signal(false);
  readonly filtersOpen = signal(false);
  readonly materialsOpen = signal(false);
  readonly locating = signal(false);
  private readonly sellerNames = signal<Record<string, string>>({});

  // search box (combobox)
  readonly draft = signal('');
  readonly suggestions = signal<SearchSuggestion[]>([]);
  readonly activeSuggestion = signal(-1);
  readonly suggestOpen = computed(() => this.suggestions().length > 0);
  private readonly typed = new Subject<string>();

  readonly hits = computed(() => this.page()?.result.items ?? []);
  readonly total = computed(() => this.page()?.result.total ?? 0);
  readonly fallback = computed(() => this.page()?.fallback ?? false);
  readonly facets = computed(() => this.page()?.result.facets);
  readonly lastPage = computed(() => Math.max(0, Math.ceil(this.total() / PAGE_SIZE) - 1));
  readonly materials = computed(() => {
    const all = this.facets()?.materials ?? [];
    const chosen = this.state().materials;
    // chosen values stay visible even when folded away or no longer counted
    const extra = chosen.filter((m) => !all.some((b) => b.value === m)).map((value) => ({ value, count: 0 }));
    const list = [...all, ...extra];
    return this.materialsOpen() ? list : list.filter((b, i) => i < MATERIALS_FOLDED || chosen.includes(b.value));
  });
  readonly moreMaterials = computed(() => (this.facets()?.materials.length ?? 0) > MATERIALS_FOLDED);

  /** Delivery choices with counts: a ceiling, so "Eco-friendly" counts zero and low together. */
  readonly delivery = computed(() => {
    const counts = Object.fromEntries((this.facets()?.deliveryEmission ?? []).map((b) => [b.value, b.count]));
    const zero = counts['ZERO'] ?? 0;
    const low = zero + (counts['LOW'] ?? 0);
    const any = low + (counts['STANDARD'] ?? 0);
    const known = (this.facets()?.deliveryEmission.length ?? 0) > 0;
    return ([
      { value: '', count: any, hint: '' },
      { value: 'LOW', count: low, hint: 'low or zero emission' },
      { value: 'ZERO', count: zero, hint: 'bicycle, on foot or pickup' },
    ] as const).map((o) => ({ ...o, label: DELIVERY_LABELS[o.value], count: known ? o.count : null }));
  });

  readonly activeFilters = computed<ActiveFilter[]>(() => {
    const s = this.state();
    const out: ActiveFilter[] = [];
    if (s.q.trim()) out.push({ label: `“${s.q.trim()}”`, remove: { q: '' } });
    s.categories.forEach((c) => out.push({ label: c, remove: { categories: s.categories.filter((x) => x !== c) } }));
    s.materials.forEach((m) => out.push({ label: m, remove: { materials: s.materials.filter((x) => x !== m) } }));
    if (s.deliveryEmission) out.push({ label: DELIVERY_LABELS[s.deliveryEmission], remove: { deliveryEmission: '' } });
    if (s.minPrice !== null || s.maxPrice !== null) {
      out.push({ label: priceLabel(s.minPrice, s.maxPrice), remove: { minPrice: null, maxPrice: null } });
    }
    if (s.minRating !== null) out.push({ label: `${s.minRating} stars and up`, remove: { minRating: null } });
    if (s.handmade) out.push({ label: 'Handcrafted', remove: { handmade: false } });
    if (s.localPickup) out.push({ label: 'Local pickup', remove: { localPickup: false } });
    if (s.inStock) out.push({ label: 'In stock', remove: { inStock: false } });
    if (s.city.trim()) out.push({ label: `In ${s.city.trim()}`, remove: { city: '' } });
    if (s.near) {
      out.push({ label: `Within ${s.radiusKm ?? NEAR_RADIUS_KM} km of you`, remove: { near: '', radiusKm: null, sort: s.sort === 'distance' ? '' : s.sort } });
    }
    return out;
  });

  readonly summary = computed(() => {
    const n = this.total();
    const q = this.state().q.trim();
    const pieces = n === 1 ? '1 piece' : `${n} pieces`;
    return q ? `${pieces} for “${q}”` : pieces;
  });

  ngOnInit(): void {
    this.route.queryParamMap.pipe(takeUntilDestroyed(this.destroyRef)).subscribe((params) => {
      const state = stateFromParams(params);
      this.state.set(state);
      this.draft.set(state.q);
      this.fetch();
    });
    this.typed
      .pipe(
        debounceTime(180),
        distinctUntilChanged(),
        switchMap((q) => this.searchService.suggest(q)),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe((list) => {
        this.suggestions.set(list);
        this.activeSuggestion.set(-1);
      });
  }

  // ------------------------------------------------------------------ fetching

  fetch(): void {
    this.loading.set(true);
    this.loadFailed.set(false);
    this.searchService.search(this.state()).subscribe({
      next: (page) => {
        this.page.set(page);
        this.loading.set(false);
        this.loadSellerNames(page.result.items);
      },
      error: () => {
        this.page.set(null);
        this.loadFailed.set(true);
        this.loading.set(false);
      },
    });
  }

  /** One profile request per maker not seen yet; cards say "Independent maker" until it answers. */
  private loadSellerNames(hits: SearchHit[]): void {
    const known = this.sellerNames();
    const missing = [...new Set(hits.map((h) => h.sellerId).filter((id) => id && !(id in known)))];
    missing.forEach((id) => {
      this.sellerNames.update((names) => ({ ...names, [id]: '' }));
      this.publicUserService.getSellerProfile(id).subscribe({
        next: (p) => this.sellerNames.update((names) => ({ ...names, [id]: p.fullName || p.username })),
        error: () => {}, // the fallback label stays
      });
    });
  }

  sellerName(hit: SearchHit): string {
    return this.sellerNames()[hit.sellerId] || 'Independent maker';
  }

  // ------------------------------------------------------------------ changing the search

  /** Any change starts again at the first page; the URL is the source of truth. */
  update(patch: Partial<SearchState>, keepPage = false): void {
    const next = { ...this.state(), ...patch };
    if (!keepPage) next.page = 0;
    this.router.navigate([], { relativeTo: this.route, queryParams: paramsFromState(next) });
  }

  clearAll(): void {
    this.router.navigate([], { relativeTo: this.route, queryParams: {} });
  }

  toggleIn(list: 'categories' | 'materials', value: string): void {
    const current = this.state()[list];
    this.update({ [list]: current.includes(value) ? current.filter((v) => v !== value) : [...current, value] });
  }

  isPriceRange(r: FacetRange): boolean {
    const s = this.state();
    return s.minPrice === (r.from ?? null) && s.maxPrice === rangeMax(r);
  }

  choosePriceRange(r: FacetRange): void {
    this.update(this.isPriceRange(r) ? { minPrice: null, maxPrice: null } : { minPrice: r.from ?? null, maxPrice: rangeMax(r) });
  }

  priceRangeLabel(r: FacetRange): string {
    return priceLabel(r.from, rangeMax(r));
  }

  ratingFloor(r: FacetRange): number {
    return r.from ?? 0;
  }

  applyNumber(key: 'minPrice' | 'maxPrice', raw: string): void {
    const n = raw.trim() === '' ? null : Number(raw);
    this.update({ [key]: n !== null && Number.isFinite(n) && n >= 0 ? n : null });
  }

  applyCity(raw: string): void {
    this.update({ city: raw });
  }

  setSort(value: string): void {
    this.update({ sort: value as SearchSort | '' });
  }

  goToPage(page: number): void {
    this.update({ page: Math.max(0, Math.min(page, this.lastPage())) }, true);
    globalThis.scrollTo?.({ top: 0 });
  }

  /** "Near me": the browser asks for permission; nothing is stored, the position only goes into this search. */
  nearMe(): void {
    if (this.state().near) {
      this.update({ near: '', radiusKm: null, sort: this.state().sort === 'distance' ? '' : this.state().sort });
      return;
    }
    const geo = globalThis.navigator?.geolocation;
    if (!geo) {
      this.toast.error('This browser can’t share your location. Filter by city instead.');
      return;
    }
    this.locating.set(true);
    geo.getCurrentPosition(
      (pos) => {
        this.locating.set(false);
        const near = `${pos.coords.latitude.toFixed(3)},${pos.coords.longitude.toFixed(3)}`;
        this.update({ near, radiusKm: NEAR_RADIUS_KM, sort: 'distance' });
      },
      () => {
        this.locating.set(false);
        this.toast.error('Location is off for this site. Filter by city instead.');
      },
      { maximumAge: 600_000, timeout: 10_000 },
    );
  }

  // ------------------------------------------------------------------ search box

  onType(value: string): void {
    this.draft.set(value);
    this.typed.next(value);
  }

  submitSearch(): void {
    const i = this.activeSuggestion();
    if (i >= 0 && this.suggestions()[i]) {
      this.openSuggestion(this.suggestions()[i]);
      return;
    }
    this.closeSuggestions();
    this.update({ q: this.draft(), sort: this.state().sort === 'relevance' ? '' : this.state().sort });
  }

  onSearchKey(event: KeyboardEvent): void {
    const n = this.suggestions().length;
    if (event.key === 'ArrowDown' && n) {
      event.preventDefault();
      this.activeSuggestion.update((i) => (i + 1) % n);
    } else if (event.key === 'ArrowUp' && n) {
      event.preventDefault();
      this.activeSuggestion.update((i) => (i <= 0 ? n - 1 : i - 1));
    } else if (event.key === 'Escape') {
      this.closeSuggestions();
    }
  }

  openSuggestion(s: SearchSuggestion): void {
    this.closeSuggestions();
    this.router.navigate(['/products', s.id]);
  }

  closeSuggestions(): void {
    this.suggestions.set([]);
    this.activeSuggestion.set(-1);
  }

  // ------------------------------------------------------------------ cards

  emissionOf(hit: SearchHit): DeliveryEmission {
    return hit.deliveryEmission ?? 'STANDARD';
  }

  addToCart(hit: SearchHit, event: Event): void {
    event.preventDefault();
    this.cartService.addToCart(productFromHit(hit));
    this.toast.success(`${hit.name} added to your cart.`);
  }

  toggleFavorite(hit: SearchHit, event: Event): void {
    event.preventDefault();
    this.favoriteService.toggleFavorite(productFromHit(hit));
  }
}

/** Facet ranges end before `to`; the API's maxPrice is inclusive, so the bound is one ban lower. */
function rangeMax(r: FacetRange): number | null {
  return r.to === null || r.to === undefined ? null : Math.round((r.to - 0.01) * 100) / 100;
}

function priceLabel(min: number | null, max: number | null): string {
  if (min !== null && max !== null) return `${min}–${Math.ceil(max)} RON`;
  if (min !== null) return `From ${min} RON`;
  return `Up to ${max} RON`;
}
