import { ChangeDetectionStrategy, Component, computed, input, output } from '@angular/core';
import { AppNotification, NotificationType } from '../../../models/notification.model';
import { timeAgo } from './notification-time';

/** What each kind is called for screen readers (the thread colour says it visually). */
const KIND: Record<NotificationType, string> = {
  ORDER_UPDATE: 'Order',
  RETURN_UPDATE: 'Return',
  DISPUTE_UPDATE: 'Dispute',
  LISTING_MODERATION: 'Listing',
  ACCOUNT: 'Account',
  CHAT: 'Message',
};

/**
 * One notification as a button (PLAN.md 8.3): a dyed thread on the left says what kind it is, and an unread entry
 * is sewn on with a running stitch. Used by the header bell and the inbox page.
 */
@Component({
  selector: 'app-notification-item',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <button type="button" class="note" [class.note--unread]="!notification().read"
            [attr.data-kind]="notification().type" (click)="opened.emit(notification())">
      <span class="note__thread" aria-hidden="true"></span>
      <span class="note__text">
        <span class="note__title">{{ notification().title }}</span>
        @if (!compact()) {
          <span class="note__body">{{ notification().body }}</span>
        }
        <span class="note__meta">
          <span class="visually-hidden">{{ kind() }}, </span>
          <time [attr.datetime]="notification().createdAt">{{ ago() }}</time>
          @if (!notification().read) {
            <span class="visually-hidden">, unread</span>
          }
        </span>
      </span>
    </button>
  `,
  styleUrl: './notification-item.component.css',
})
export class NotificationItemComponent {
  readonly notification = input.required<AppNotification>();
  /** Title and time only (the bell's panel). */
  readonly compact = input(false);
  readonly opened = output<AppNotification>();

  protected readonly ago = computed(() => timeAgo(this.notification().createdAt));
  protected readonly kind = computed(() => KIND[this.notification().type] ?? 'Notification');
}
