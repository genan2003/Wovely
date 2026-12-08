import { ChangeDetectionStrategy, Component, ElementRef, computed, inject, signal, viewChild } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { NotificationService } from '../../../services/notification.service';
import { AppNotification } from '../../../models/notification.model';
import { NotificationItemComponent } from '../notification-item/notification-item.component';

/**
 * The header bell (PLAN.md 8.3): unread count, the five latest entries in a panel, and a polite live announcement
 * when something new arrives. Escape or a click outside closes the panel.
 */
@Component({
  selector: 'app-notification-bell',
  imports: [RouterLink, NotificationItemComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './notification-bell.component.html',
  styleUrl: './notification-bell.component.css',
  host: { '(document:click)': 'onDocumentClick($event)' },
})
export class NotificationBellComponent {
  private notifications = inject(NotificationService);
  private router = inject(Router);
  private host = inject<ElementRef<HTMLElement>>(ElementRef);
  private bell = viewChild.required<ElementRef<HTMLButtonElement>>('bell');

  protected readonly open = signal(false);
  protected readonly unread = this.notifications.unread;
  protected readonly latest = this.notifications.latest;
  protected readonly recent = computed(() => this.notifications.items().slice(0, 5));
  protected readonly label = computed(() =>
    this.unread() > 0 ? `Notifications, ${this.unread()} unread` : 'Notifications');

  protected toggle(): void {
    this.open.update((o) => !o);
  }

  protected close(returnFocus: boolean): void {
    this.open.set(false);
    if (returnFocus) this.bell().nativeElement.focus();
  }

  protected openEntry(n: AppNotification): void {
    this.notifications.markRead(n);
    this.close(false);
    void this.router.navigateByUrl(n.link || '/notifications');
  }

  protected markAll(): void {
    this.notifications.markAllRead().subscribe({ error: () => {} });
  }

  protected onKeydown(event: KeyboardEvent): void {
    if (event.key === 'Escape') {
      event.stopPropagation();
      this.close(true);
    }
  }

  protected onDocumentClick(event: MouseEvent): void {
    if (this.open() && !this.host.nativeElement.contains(event.target as Node)) {
      this.open.set(false);
    }
  }
}
