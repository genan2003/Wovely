import { TestBed } from '@angular/core/testing';
import { DecideDisputeComponent } from './decide-dispute.component';
import { ReportProblemComponent } from './report-problem.component';
import { provideTestDefaults } from '../../../testing/test-providers';
import { aStoredImage } from '../../../testing/fixtures';
import { DecisionRequest, OpenDisputeRequest } from '../../models/dispute.model';

describe('ReportProblemComponent', () => {
  function setup(reasons: string[]) {
    TestBed.configureTestingModule({ imports: [ReportProblemComponent], providers: provideTestDefaults() });
    const fixture = TestBed.createComponent(ReportProblemComponent);
    fixture.componentRef.setInput('reasons', reasons);
    fixture.componentRef.setInput('sellerName', 'Ana');
    const sent: OpenDisputeRequest[] = [];
    fixture.componentInstance.report.subscribe((r) => sent.push(r));
    fixture.detectChanges();
    return { fixture, form: fixture.componentInstance, sent, root: fixture.nativeElement as HTMLElement };
  }

  it('asks for a reason, a description and words for every photo', () => {
    const { fixture, form, sent, root } = setup(['NOT_RECEIVED', 'NOT_AS_DESCRIBED']);
    form.submit();
    fixture.detectChanges();
    expect(root.textContent).toContain('Choose what is wrong.');
    expect(root.textContent).toContain('Describe the problem, so that Ana can answer.');
    form.form.setValue({ reason: 'NOT_AS_DESCRIBED', text: ' Broken ' });
    form.photos.set([aStoredImage({ alt: ' ' })]);
    form.submit();
    expect(sent).toEqual([]);
    form.photos.set([aStoredImage({ alt: 'Crack' })]);
    form.submit();
    expect(sent).toEqual([{ reason: 'NOT_AS_DESCRIBED', text: 'Broken', photos: [{ mediaId: 'm-1', alt: 'Crack' }] }]);
  });

  it('chooses the only possible reason', () => {
    expect(setup(['NOT_RECEIVED']).form.form.value.reason).toBe('NOT_RECEIVED');
  });
});

describe('DecideDisputeComponent', () => {
  function setup(refundableCents = 4500) {
    TestBed.configureTestingModule({ imports: [DecideDisputeComponent], providers: provideTestDefaults() });
    const fixture = TestBed.createComponent(DecideDisputeComponent);
    fixture.componentRef.setInput('refundableCents', refundableCents);
    const sent: DecisionRequest[] = [];
    fixture.componentInstance.decided.subscribe((r) => sent.push(r));
    fixture.detectChanges();
    return { fixture, cmp: fixture.componentInstance, sent, root: fixture.nativeElement as HTMLElement };
  }

  it.each(['', '0', '45', '45.01', '12.345', '-1'])('refuses to split off %o', (share) => {
    const { cmp, sent } = setup();
    cmp.form.setValue({ outcome: 'SPLIT', share, explanation: 'Because' });
    cmp.submit();
    expect(sent).toEqual([]);
  });

  it('splits to the cent and shows the rest', () => {
    const { fixture, cmp, sent, root } = setup();
    cmp.form.setValue({ outcome: 'SPLIT', share: '12,35', explanation: ' Because ' });
    fixture.detectChanges();
    expect(root.textContent).toContain('The seller gets 32.65 RON.');
    cmp.submit();
    expect(sent).toEqual([{ outcome: 'SPLIT', refundAmount: 12.35, explanation: 'Because' }]);
  });

  it('needs an explanation and sends no amount with a full refund', () => {
    const { cmp, sent } = setup();
    cmp.form.setValue({ outcome: 'REFUNDED', share: '3', explanation: '  ' });
    cmp.submit();
    expect(sent).toEqual([]);
    cmp.form.patchValue({ explanation: 'Broken' });
    cmp.submit();
    expect(sent).toEqual([{ outcome: 'REFUNDED', explanation: 'Broken' }]);
  });
});
