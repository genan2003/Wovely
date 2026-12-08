import { TestBed } from '@angular/core/testing';
import { HttpTestingController } from '@angular/common/http/testing';
import { firstValueFrom } from 'rxjs';

import { SearchService, hitFromProduct, productFromHit, toParams } from './search.service';
import { emptySearch } from '../models/search.model';
import { provideTestDefaults } from '../../testing/test-providers';
import { aProduct, aStoredImage } from '../../testing/fixtures';

describe('SearchService', () => {
  let service: SearchService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: provideTestDefaults() });
    service = TestBed.inject(SearchService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('sends only the filters that are set, repeating multi-value facets', () => {
    const p = toParams({
      ...emptySearch(), q: ' wool ', categories: ['Home', 'Clothing'], materials: ['wool'], deliveryEmission: 'LOW',
      minPrice: 10, handmade: true, radiusKm: 30, page: 2,
    });
    expect(p.get('q')).toBe('wool');
    expect(p.getAll('category')).toEqual(['Home', 'Clothing']);
    expect(p.get('material')).toBe('wool');
    expect(p.get('deliveryEmission')).toBe('LOW');
    expect(p.get('minPrice')).toBe('10');
    expect(p.get('handmade')).toBe('true');
    expect(p.has('radiusKm')).toBe(false); // without near it would be a 400
    expect(p.has('localPickup')).toBe(false);
    expect(p.get('page')).toBe('2');
    expect(p.get('size')).toBe('24');
  });

  it('returns the search answer as is', async () => {
    const result = firstValueFrom(service.search({ ...emptySearch(), q: 'pulovr' }));
    http.expectOne((r) => r.url === '/api/search' && r.params.get('q') === 'pulovr')
      .flush({ total: 0, page: 0, size: 24, sort: 'relevance', items: [], facets: { category: [], materials: [], deliveryEmission: [], price: [], rating: [] } });
    const page = await result;
    expect(page.fallback).toBe(false);
    expect(page.result.sort).toBe('relevance');
  });

  it('falls back to the products catalog with the same filters when the gateway says search is down', async () => {
    const result = firstValueFrom(service.search({ ...emptySearch(), q: 'basket', categories: ['Home'], deliveryEmission: 'ZERO', handmade: true }));
    http.expectOne((r) => r.url === '/api/search')
      .flush({ message: 'Search is temporarily unavailable' }, { status: 503, statusText: 'Unavailable', headers: { 'X-Search-Fallback': 'products' } });
    const req = http.expectOne((r) => r.url === '/api/products');
    expect(req.request.params.get('q')).toBe('basket');
    expect(req.request.params.get('category')).toBe('Home');
    expect(req.request.params.get('deliveryEmission')).toBe('ZERO');
    expect(req.request.params.get('isHandmade')).toBe('true');
    req.flush([aProduct({ price: 42.5, images: [aStoredImage()] })]);

    const page = await result;
    expect(page.fallback).toBe(true);
    expect(page.result.items[0]).toMatchObject({ id: 'p-1', priceCents: 4250, inStock: true });
    expect(page.result.facets.category).toEqual([]);
  });

  it('falls back when the network fails too', async () => {
    const result = firstValueFrom(service.search(emptySearch()));
    http.expectOne((r) => r.url === '/api/search').error(new ProgressEvent('error'));
    http.expectOne((r) => r.url === '/api/products').flush([]);
    expect((await result).fallback).toBe(true);
  });

  it('does not hide a 400 behind the fallback', async () => {
    const result = firstValueFrom(service.search({ ...emptySearch(), radiusKm: 10 }));
    http.expectOne((r) => r.url === '/api/search').flush({ message: 'radiusKm needs near=lat,lon' }, { status: 400, statusText: 'Bad Request' });
    await expect(result).rejects.toMatchObject({ status: 400 });
    http.expectNone((r) => r.url === '/api/products');
  });

  it('suggests from two characters and stays quiet when search fails', async () => {
    expect(await firstValueFrom(service.suggest('w'))).toEqual([]);
    const s = firstValueFrom(service.suggest('wo'));
    http.expectOne((r) => r.url === '/api/search/suggest' && r.params.get('q') === 'wo').flush(null, { status: 503, statusText: 'x' });
    expect(await s).toEqual([]);
  });

  it('maps hits and products both ways for cards, cart and favourites', () => {
    const hit = hitFromProduct(aProduct({ price: 10, stockQuantity: 0, shippingMethod: 'Bicycle courier' }));
    expect(hit.inStock).toBe(false);
    expect(hit.deliveryEmission).toBe('ZERO');
    const back = productFromHit(hit);
    expect(back).toMatchObject({ id: 'p-1', price: 10, priceCents: 1000, sellerId: 'seller-1' });
  });
});
