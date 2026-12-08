import { TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';
import { Router } from '@angular/router';
import { of } from 'rxjs';
import { provideTestDefaults } from '../../../../testing/test-providers';
import { NotificationService } from '../../../services/notification.service';
import { NotificationBellComponent } from './notification-bell.component';
import { AppNotification } from '../../../models/notification.model';

const note = (id: string, read = false): AppNotification => ({
  id, type: 'ORDER_UPDATE', title: `Order ${id} is on its way`, body: 'Track it.', link: '/cart?tab=shipped',
  read, createdAt: new Date().toISOString(),
});

describe('NotificationBellComponent', () => {
  const items = signal<AppNotification[]>([]);
  const unread = signal(0);
  const latest = signal<AppNotification | null>(null);
  const svc = { items, unread, latest, markRead: vi.fn(), markAllRead: vi.fn(() => of({ updated: 1 })) };

  function setup() {
    TestBed.configureTestingModule({
      imports: [NotificationBellComponent],
      providers: [...provideTestDefaults(), { provide: NotificationService, useValue: svc }],
    });
    const fixture = TestBed.createComponent(NotificationBellComponent);
    fixture.detectChanges();
    return { fixture, el: fixture.nativeElement as HTMLElement };
  }

  beforeEach(() => {
    items.set([note('1'), note('2', true)]);
    unread.set(3);
    latest.set(null);
    svc.markRead.mockReset();
  });

  it('names the bell with the unread count and shows a badge', () => {
    const { el } = setup();
    const button = el.querySelector('button.bell') as HTMLButtonElement;
    expect(button.getAttribute('aria-label')).toBe('Notifications, 3 unread');
    expect(el.querySelector('.bell__count')?.textContent?.trim()).toBe('3');
  });

  it('has no badge and a plain name when everything is read', () => {
    unread.set(0);
    const { el } = setup();
    expect(el.querySelector('button.bell')?.getAttribute('aria-label')).toBe('Notifications');
    expect(el.querySelector('.bell__count')).toBeNull();
  });

  it('opens a panel with the latest entries, unread ones marked', async () => {
    const { fixture, el } = setup();
    (el.querySelector('button.bell') as HTMLButtonElement).click();
    fixture.detectChanges();
    const button = el.querySelector('button.bell') as HTMLButtonElement;
    expect(button.getAttribute('aria-expanded')).toBe('true');
    const entries = el.querySelectorAll('.note');
    expect(entries.length).toBe(2);
    expect(entries[0].classList).toContain('note--unread');
    expect(entries[1].classList).not.toContain('note--unread');
  });

  it('opening an entry marks it read and follows its link', () => {
    const { fixture, el } = setup();
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
    (el.querySelector('button.bell') as HTMLButtonElement).click();
    fixture.detectChanges();
    (el.querySelector('.note') as HTMLButtonElement).click();
    expect(svc.markRead).toHaveBeenCalledWith(items()[0]);
    expect(navigate).toHaveBeenCalledWith('/cart?tab=shipped');
  });

  it('closes on Escape and gives focus back to the bell', () => {
    const { fixture, el } = setup();
    const button = el.querySelector('button.bell') as HTMLButtonElement;
    button.click();
    fixture.detectChanges();
    el.querySelector('.bell__panel')!.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    fixture.detectChanges();
    expect(el.querySelector('.bell__panel')).toBeNull();
    expect(document.activeElement).toBe(button);
  });

  it('announces a notification that arrives live', () => {
    const { fixture, el } = setup();
    latest.set(note('9'));
    fixture.detectChanges();
    expect(el.querySelector('[aria-live="polite"]')?.textContent).toContain('Order 9 is on its way');
  });

  it('shows an inviting empty panel', () => {
    items.set([]);
    unread.set(0);
    const { fixture, el } = setup();
    (el.querySelector('button.bell') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(el.querySelector('.bell__empty')?.textContent).toContain('Nothing new');
    expect(el.querySelector('a[href="/notifications"]')).not.toBeNull();
  });
});
