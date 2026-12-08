import { TestBed } from '@angular/core/testing';
import { HttpTestingController } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { of } from 'rxjs';
import { provideTestDefaults } from '../../../testing/test-providers';
import { AuthService } from '../../services/auth.service';
import { NotificationsComponent } from './notifications.component';
import { AppNotification } from '../../models/notification.model';

const day = (offsetDays: number, hour = 10) => {
  const d = new Date();
  d.setDate(d.getDate() - offsetDays);
  d.setHours(hour, 0, 0, 0);
  return d.toISOString();
};
const note = (id: string, createdAt: string, read = false): AppNotification => ({
  id, type: 'LISTING_MODERATION', title: `Listing ${id} is live`, body: 'Buyers can now find it.',
  link: '/seller/inventory', read, createdAt,
});

describe('NotificationsComponent', () => {
  let http: HttpTestingController;

  function setup() {
    TestBed.configureTestingModule({
      imports: [NotificationsComponent],
      providers: [
        ...provideTestDefaults(),
        { provide: AuthService, useValue: { accessToken: () => '', user: signal({ id: 'seller-1' }), refreshAccessToken: () => of('') } },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(NotificationsComponent);
    fixture.detectChanges();
    return { fixture, el: fixture.nativeElement as HTMLElement };
  }

  it('groups entries by day, newest first', () => {
    const { fixture, el } = setup();
    http.expectOne('/api/notifications?page=0&size=20').flush({
      items: [note('a', day(0)), note('b', day(1), true), note('c', day(4))], page: 0, size: 20, total: 3, unread: 2,
    });
    fixture.detectChanges();
    const headings = Array.from(el.querySelectorAll('h2')).map((h) => h.textContent?.trim());
    expect(headings[0]).toBe('Today');
    expect(headings[1]).toBe('Yesterday');
    expect(headings.length).toBe(3);
    expect(el.querySelectorAll('.note--unread').length).toBe(2);
  });

  it('loads older entries on request', () => {
    const { fixture, el } = setup();
    http.expectOne('/api/notifications?page=0&size=20').flush({
      items: [note('a', day(0))], page: 0, size: 20, total: 2, unread: 1,
    });
    fixture.detectChanges();
    (Array.from(el.querySelectorAll('button')).find((b) => b.textContent?.includes('Show older')) as HTMLButtonElement).click();
    http.expectOne('/api/notifications?page=1&size=20').flush({
      items: [note('z', day(10))], page: 1, size: 20, total: 2, unread: 1,
    });
    fixture.detectChanges();
    expect(el.querySelectorAll('.note').length).toBe(2);
    expect(Array.from(el.querySelectorAll('button')).some((b) => b.textContent?.includes('Show older'))).toBe(false);
  });

  it('shows an empty state that points to the settings', () => {
    const { fixture, el } = setup();
    http.expectOne('/api/notifications?page=0&size=20').flush({ items: [], page: 0, size: 20, total: 0, unread: 0 });
    fixture.detectChanges();
    expect(el.querySelector('app-empty-state')).not.toBeNull();
    expect(el.textContent).toContain('No notifications yet');
  });

  it('says so when the inbox cannot be loaded, without inventing entries', () => {
    const { fixture, el } = setup();
    http.expectOne('/api/notifications?page=0&size=20').flush({}, { status: 503, statusText: 'Down' });
    fixture.detectChanges();
    expect(el.textContent).toContain('Notifications could not be loaded');
    expect(el.querySelectorAll('.note').length).toBe(0);
  });
});
