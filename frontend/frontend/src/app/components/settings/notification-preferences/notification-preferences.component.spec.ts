import { TestBed } from '@angular/core/testing';
import { HttpTestingController } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { of } from 'rxjs';
import { provideTestDefaults } from '../../../../testing/test-providers';
import { AuthService } from '../../../services/auth.service';
import { ToastService } from '../../../services/toast.service';
import { NotificationPreferencesComponent } from './notification-preferences.component';
import { NotificationPreferences } from '../../../models/notification.model';

const prefs = (): NotificationPreferences => ({
  language: 'ro',
  chatDigest: true,
  lockedEmail: ['ACCOUNT'],
  channels: {
    ORDER_UPDATE: ['EMAIL', 'IN_APP'], RETURN_UPDATE: ['EMAIL', 'IN_APP'], DISPUTE_UPDATE: ['EMAIL', 'IN_APP'], LISTING_MODERATION: ['EMAIL', 'IN_APP'],
    ACCOUNT: ['EMAIL', 'IN_APP'], CHAT: ['IN_APP'],
  },
});

describe('NotificationPreferencesComponent', () => {
  let http: HttpTestingController;
  const toast = { success: vi.fn(), error: vi.fn(), show: vi.fn() };

  function setup() {
    TestBed.configureTestingModule({
      imports: [NotificationPreferencesComponent],
      providers: [
        ...provideTestDefaults(),
        { provide: ToastService, useValue: toast },
        { provide: AuthService, useValue: { accessToken: () => '', user: signal({ id: 'u-1' }), refreshAccessToken: () => of('') } },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(NotificationPreferencesComponent);
    fixture.detectChanges();
    http.expectOne('/api/notifications/preferences').flush(prefs());
    fixture.detectChanges();
    return { fixture, el: fixture.nativeElement as HTMLElement };
  }

  const box = (el: HTMLElement, id: string) => el.querySelector(`#${id}`) as HTMLInputElement;

  it('shows each kind of notification with its channels', () => {
    const { el } = setup();
    expect(box(el, 'pref-ORDER_UPDATE-EMAIL').checked).toBe(true);
    expect(box(el, 'pref-CHAT-EMAIL')).toBeNull(); // chat goes by email only as the digest
    expect(box(el, 'pref-chat-digest').checked).toBe(true);
    expect((el.querySelector('#pref-language') as HTMLSelectElement).value).toBe('ro');
  });

  it('keeps account emails on and says why', () => {
    const { el } = setup();
    const locked = box(el, 'pref-ACCOUNT-EMAIL');
    expect(locked.checked).toBe(true);
    expect(locked.disabled).toBe(true);
    expect(el.textContent).toContain('Always on');
  });

  it('saves the changed choices', () => {
    const { fixture, el } = setup();
    box(el, 'pref-ORDER_UPDATE-EMAIL').click();
    (el.querySelector('#pref-language') as HTMLSelectElement).value = 'en';
    (el.querySelector('#pref-language') as HTMLSelectElement).dispatchEvent(new Event('change'));
    fixture.detectChanges();
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));

    const req = http.expectOne('/api/notifications/preferences');
    expect(req.request.method).toBe('PUT');
    expect(req.request.body.language).toBe('en');
    expect(req.request.body.channels.ORDER_UPDATE).toEqual(['IN_APP']);
    expect(req.request.body.channels.ACCOUNT).toContain('EMAIL');
    req.flush({ ...prefs(), language: 'en' });
    expect(toast.success).toHaveBeenCalledWith('Notification settings saved');
  });
});
