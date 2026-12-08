import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { NotificationService } from '../../services/notification.service';
import { ToastService } from '../../services/toast.service';
import { AppNotification } from '../../models/notification.model';
import { EmptyStateComponent } from '../shared/empty-state/empty-state.component';
import { NotificationItemComponent } from '../shared/notification-item/notification-item.component';
import { dayLabel } from '../shared/notification-item/notification-time';

const PAGE_SIZE = 20;

/** The whole inbox (PLAN.md 8.3), grouped by day, newest first, 20 at a time. */
@Component({
  selector: 'app-notifications',
  imports: [RouterLink, EmptyStateComponent, NotificationItemComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './notifications.component.html',
  styleUrl: './notifications.component.css',
})
export class NotificationsComponent {
  private notifications = inject(NotificationService);
  private toast = inject(ToastService);
  private router = inject(Router);

  protected readonly entries = signal<AppNotification[]>([]);
  protected readonly total = signal(0);
  protected readonly loading = signal(true);
  protected readonly failed = signal(false);
  private page = 0;

  protected readonly groups = computed(() => {
    const groups: { label: string; items: AppNotification[] }[] = [];
    for (const n of this.entries()) {
      const label = dayLabel(n.createdAt);
      const last = groups[groups.length - 1];
      if (last?.label === label) last.items.push(n);
      else groups.push({ label, items: [n] });
    }
    return groups;
  });
  protected readonly hasMore = computed(() => this.entries().length < this.total());
  protected readonly anyUnread = computed(() => this.entries().some((n) => !n.read));

  constructor() {
    this.load(0);
  }

  protected loadOlder(): void {
    this.load(this.page + 1);
  }

  protected open(n: AppNotification): void {
    this.notifications.markRead(n);
    this.entries.update((list) => list.map((x) => (x.id === n.id ? { ...x, read: true } : x)));
    void this.router.navigateByUrl(n.link || '/');
  }

  protected markAll(): void {
    this.notifications.markAllRead().subscribe({
      next: () => {
        this.entries.update((list) => list.map((x) => ({ ...x, read: true })));
        this.toast.success('All notifications marked as read');
      },
      error: (err) => this.toast.apiError(err, 'Could not mark the notifications as read'),
    });
  }

  private load(page: number): void {
    this.loading.set(true);
    this.notifications.page(page, PAGE_SIZE).subscribe({
      next: (p) => {
        this.page = page;
        const items = Array.isArray(p?.items) ? p.items : [];
        this.entries.update((list) => (page === 0 ? items : [...list, ...items]));
        this.total.set(Number(p?.total) || 0);
        this.failed.set(false);
        this.loading.set(false);
      },
      error: () => {
        this.failed.set(true);
        this.loading.set(false);
      },
    });
  }
}
