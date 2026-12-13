import { ChangeDetectionStrategy, Component, inject, input, signal } from '@angular/core';
import { FormControl, FormGroup, NonNullableFormBuilder, ReactiveFormsModule } from '@angular/forms';
import { NotificationService } from '../../../services/notification.service';
import { ToastService } from '../../../services/toast.service';
import {
  NOTIFICATION_TYPES, NotificationChannel, NotificationLanguage, NotificationPreferences, NotificationType,
} from '../../../models/notification.model';

interface Row { type: NotificationType; label: string; hint: string; sellerOnly?: boolean }

const ROWS: Row[] = [
  { type: 'ORDER_UPDATE', label: 'Orders', hint: 'New, confirmed, shipped, delivered and cancelled orders' },
  { type: 'RETURN_UPDATE', label: 'Returns', hint: 'Return requests and their outcome' },
  { type: 'DISPUTE_UPDATE', label: 'Disputes', hint: 'Reported problems, answers and decisions' },
  { type: 'LISTING_MODERATION', label: 'Listing reviews', hint: 'When a listing is approved or needs changes',
    sellerOnly: true },
  { type: 'ACCOUNT', label: 'Account notices', hint: 'Warnings, suspensions and reinstatement' },
  { type: 'CHAT', label: 'Messages', hint: 'New messages from buyers and makers' },
];

/** Which notifications a user gets, where, and in which language (PLAN.md 8.3). Lives in Settings. */
@Component({
  selector: 'app-notification-preferences',
  imports: [ReactiveFormsModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './notification-preferences.component.html',
  styleUrl: './notification-preferences.component.css',
})
export class NotificationPreferencesComponent {
  /** Show the seller-only rows (listing reviews). */
  readonly seller = input(false);

  private notifications = inject(NotificationService);
  private toast = inject(ToastService);
  private fb = inject(NonNullableFormBuilder);

  protected readonly rows = ROWS;
  protected readonly loaded = signal(false);
  protected readonly failed = signal(false);
  protected readonly saving = signal(false);
  protected readonly locked = signal<NotificationType[]>(['ACCOUNT']);

  protected readonly form = this.fb.group({
    language: this.fb.control<NotificationLanguage>('ro'),
    chatDigest: this.fb.control(true),
    channels: new FormGroup<Record<string, FormControl<boolean>>>({}),
  });

  constructor() {
    for (const type of NOTIFICATION_TYPES) {
      for (const channel of ['IN_APP', 'EMAIL'] as NotificationChannel[]) {
        this.form.controls.channels.addControl(this.key(type, channel), this.fb.control(true));
      }
    }
    this.notifications.getPreferences().subscribe({
      next: (p) => this.apply(p),
      error: () => this.failed.set(true),
    });
  }

  protected key(type: NotificationType, channel: NotificationChannel): string {
    return `${type}-${channel}`;
  }

  protected isLocked(type: NotificationType): boolean {
    return this.locked().includes(type);
  }

  protected save(): void {
    const raw = this.form.getRawValue();
    const channels = {} as Record<NotificationType, NotificationChannel[]>;
    for (const type of NOTIFICATION_TYPES) {
      channels[type] = (['IN_APP', 'EMAIL'] as NotificationChannel[]).filter(
        (c) => raw.channels[this.key(type, c)] || (c === 'EMAIL' && this.isLocked(type)));
    }
    this.saving.set(true);
    this.notifications.updatePreferences({ language: raw.language, chatDigest: raw.chatDigest, channels }).subscribe({
      next: (p) => {
        this.apply(p);
        this.saving.set(false);
        this.toast.success('Notification settings saved');
      },
      error: (err) => {
        this.saving.set(false);
        this.toast.apiError(err, 'Could not save your notification settings');
      },
    });
  }

  private apply(p: NotificationPreferences): void {
    this.locked.set(p.lockedEmail ?? []);
    const channels: Record<string, boolean> = {};
    for (const type of NOTIFICATION_TYPES) {
      for (const c of ['IN_APP', 'EMAIL'] as NotificationChannel[]) {
        channels[this.key(type, c)] = (p.channels[type] ?? []).includes(c);
      }
    }
    this.form.setValue({ language: p.language, chatDigest: p.chatDigest, channels });
    for (const type of p.lockedEmail ?? []) {
      this.form.controls.channels.controls[this.key(type, 'EMAIL')]?.disable();
    }
    this.loaded.set(true);
  }
}
