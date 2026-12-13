import { TestBed } from '@angular/core/testing';
import { HttpTestingController } from '@angular/common/http/testing';
import { AdminDisputesComponent } from './admin-disputes.component';
import { provideTestDefaults } from '../../../../testing/test-providers';
import { aDispute } from '../../../../testing/fixtures';

describe('AdminDisputesComponent', () => {
  function setup() {
    TestBed.configureTestingModule({ imports: [AdminDisputesComponent], providers: provideTestDefaults() });
    const http = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(AdminDisputesComponent);
    const waiting: number[] = [];
    fixture.componentInstance.waiting.subscribe((n) => waiting.push(n));
    fixture.detectChanges();
    const next = () => http.expectOne((r) => r.url.endsWith('/admin/disputes'));
    return { fixture, cmp: fixture.componentInstance, next, waiting, root: fixture.nativeElement as HTMLElement };
  }

  it('lists the queue, reports how many wait and loads more without repeating any', () => {
    const { fixture, cmp, next, waiting, root } = setup();
    next().flush({ disputes: [aDispute({ orderId: 'a', state: 'UNDER_REVIEW', sellerSilent: true })], total: 2, waiting: 1 });
    fixture.detectChanges();
    expect(waiting).toEqual([1]);
    expect(root.querySelector('.case a')?.getAttribute('href')).toBe('/orders/a/dispute');
    expect(root.textContent).toContain('seller didn’t answer');
    cmp.load(1);
    const more = next();
    expect(more.request.params.get('page')).toBe('1');
    more.flush({ disputes: [aDispute({ orderId: 'a' }), aDispute({ orderId: 'b' })], total: 2, waiting: 1 });
    expect(cmp.disputes().map((d) => d.orderId)).toEqual(['a', 'b']);
  });

  it('ignores the answer to a filter that was changed meanwhile', () => {
    const { cmp, next } = setup();
    const first = next();
    cmp.show('REFUNDED');
    const second = next();
    expect(second.request.params.get('state')).toBe('REFUNDED');
    second.flush({ disputes: [], total: 0, waiting: 0 });
    first.flush({ disputes: [aDispute()], total: 1, waiting: 1 });
    expect(cmp.disputes()).toEqual([]);
  });
});
