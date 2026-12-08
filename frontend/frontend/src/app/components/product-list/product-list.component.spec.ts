import { TestBed } from '@angular/core/testing';
import { HttpTestingController, TestRequest } from '@angular/common/http/testing';
import { Router, convertToParamMap } from '@angular/router';

import { ProductListComponent, paramsFromState, stateFromParams } from './product-list.component';
import { provideTestDefaults } from '../../../testing/test-providers';
import { aProduct } from '../../../testing/fixtures';
import { SearchHit, SearchResult, emptySearch } from '../../models/search.model';

function aHit(overrides: Partial<SearchHit> = {}): SearchHit {
  return {
    id: 'p-1', name: 'Woven Willow Basket', sellerId: 'seller-1', price: 42.5, priceCents: 4250, images: [],
    city: 'Sibiu', region: 'Sibiu', category: 'Home', categoryPath: 'Home', deliveryEmission: 'LOW', localPickup: false,
    handmade: true, averageRating: 0, totalReviews: 0, inStock: true, distanceKm: null, ...overrides,
  };
}

function aResult(items: SearchHit[], overrides: Partial<SearchResult> = {}): SearchResult {
  return {
    total: items.length, page: 0, size: 24, sort: 'newest', items,
    facets: {
      category: [{ value: 'Home', count: 3 }, { value: 'Clothing', count: 2 }],
      materials: [{ value: 'wool', count: 2 }],
      deliveryEmission: [{ value: 'ZERO', count: 1 }, { value: 'LOW', count: 2 }, { value: 'STANDARD', count: 4 }],
      price: [{ key: '0-50', from: 0, to: 50, count: 3 }],
      rating: [{ key: '4+', from: 4, to: null, count: 1 }],
    },
    ...overrides,
  };
}

describe('ProductListComponent', () => {
  let http: HttpTestingController;
  const isSearch = (r: { url: string }) => r.url === '/api/search';
  const flushRest = () => http.match((r) => !isSearch(r)).forEach((r: TestRequest) => r.flush({ username: 'maker' }));

  async function setup(url = '/products') {
    TestBed.configureTestingModule({
      imports: [ProductListComponent],
      providers: provideTestDefaults([{ path: 'products', component: ProductListComponent }]),
    });
    http = TestBed.inject(HttpTestingController);
    await TestBed.inject(Router).navigateByUrl(url);
    const fixture = TestBed.createComponent(ProductListComponent);
    await fixture.whenStable();
    return { fixture, root: fixture.nativeElement as HTMLElement };
  }

  it('renders search hits priced in RON with facet counts', async () => {
    const { fixture, root } = await setup();
    http.expectOne(isSearch).flush(aResult([aHit()]));
    flushRest();
    await fixture.whenStable();

    expect(root.querySelectorAll('.product-card').length).toBe(1);
    expect(root.querySelector('.product-price')?.textContent).toContain('42.50 RON');
    expect(root.querySelector<HTMLAnchorElement>('.product-title a')?.getAttribute('href')).toBe('/products/p-1');
    expect(root.textContent).toContain('1 piece');
    // delivery is a ceiling: eco-friendly counts zero + low
    const eco = root.querySelector('#delivery-LOW')!.closest('.facet')!;
    expect(eco.querySelector('.facet__count')?.textContent).toBe('3');
    expect(root.querySelector('#delivery-any')!.closest('.facet')!.querySelector('.facet__count')?.textContent).toBe('7');
  });

  it('reads the search from the URL and shows each filter as a removable label', async () => {
    const { fixture, root } = await setup('/products?q=wool&category=Home&material=wool&handmade=true');
    const req = http.expectOne(isSearch);
    expect(req.request.params.get('q')).toBe('wool');
    expect(req.request.params.getAll('category')).toEqual(['Home']);
    req.flush(aResult([aHit()]));
    flushRest();
    await fixture.whenStable();

    const labels = [...root.querySelectorAll('.sewn-label')].map((b) => b.textContent!.trim());
    expect(labels).toEqual(['“wool” ', 'Home ', 'wool ', 'Handcrafted '].map((l) => l.trim()));
    expect(root.querySelector<HTMLInputElement>('#catalog-search')!.value).toBe('wool');
  });

  it('shows an honest error and no invented products when search and fallback both fail', async () => {
    const { fixture, root } = await setup();
    http.expectOne(isSearch).flush(null, { status: 503, statusText: 'Unavailable' });
    http.expectOne((r) => r.url === '/api/products').flush(null, { status: 503, statusText: 'Unavailable' });
    await fixture.whenStable();

    expect(root.querySelectorAll('.product-card').length).toBe(0);
    expect(root.textContent).toContain('The catalog didn’t load');

    root.querySelector<HTMLButtonElement>('app-empty-state button')!.click();
    http.expectOne(isSearch).flush(aResult([]));
    await fixture.whenStable();
    expect(root.textContent).toContain('No products yet');
  });

  it('uses the plain catalog and says so when search is unavailable', async () => {
    const { fixture, root } = await setup();
    http.expectOne(isSearch).flush(null, { status: 503, statusText: 'Unavailable', headers: { 'X-Search-Fallback': 'products' } });
    http.expectOne((r) => r.url === '/api/products').flush([aProduct({ price: 42.5 })]);
    flushRest();
    await fixture.whenStable();

    expect(root.querySelectorAll('.product-card').length).toBe(1);
    expect(root.textContent).toContain('Showing plain matches for now');
    expect(root.querySelector<HTMLButtonElement>('.results__tools button')!.disabled).toBe(true);
  });

  it('offers to clear everything when the filters hide all results', async () => {
    const { fixture, root } = await setup('/products?city=Sibiu');
    http.expectOne(isSearch).flush(aResult([]));
    await fixture.whenStable();
    expect(root.textContent).toContain('Nothing matches this search');
    root.querySelector<HTMLButtonElement>('app-empty-state button')!.click();
    await fixture.whenStable();
    expect(TestBed.inject(Router).url).toBe('/products');
  });

  it('keeps the search in the URL in both directions', () => {
    const state = { ...emptySearch(), q: 'mug', materials: ['clay', 'glaze'], minPrice: 10, near: '45.8,24.1', radiusKm: 50, sort: 'distance' as const, page: 2 };
    const params = paramsFromState(state);
    expect(params['material']).toEqual(['clay', 'glaze']);
    expect(params['handmade']).toBeNull();
    const back = stateFromParams(convertToParamMap(Object.fromEntries(Object.entries(params).filter(([, v]) => v !== null)) as never));
    expect(back).toEqual(state);
    // malformed values are dropped, never sent
    const bad = stateFromParams(convertToParamMap({ minPrice: '-3', near: 'here', sort: 'cheapest', deliveryEmission: 'HIGH' }));
    expect(bad).toEqual(emptySearch());
  });
});
