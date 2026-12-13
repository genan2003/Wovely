/** What a notification is about (PLAN.md 8.3); preferences are kept per type. */
export type NotificationType = 'ORDER_UPDATE' | 'RETURN_UPDATE' | 'DISPUTE_UPDATE' | 'LISTING_MODERATION' | 'ACCOUNT' | 'CHAT';
export type NotificationChannel = 'IN_APP' | 'EMAIL';
export type NotificationLanguage = 'ro' | 'en';

export interface AppNotification {
  id: string;
  type: NotificationType;
  title: string;
  body: string;
  /** SPA path to open, e.g. `/seller/orders` or `/cart?tab=shipped`. */
  link: string;
  read: boolean;
  createdAt: string;
}

export interface NotificationPage {
  items: AppNotification[];
  page: number;
  size: number;
  total: number;
  unread: number;
}

export interface NotificationPreferences {
  language: NotificationLanguage;
  channels: Record<NotificationType, NotificationChannel[]>;
  chatDigest: boolean;
  /** Types whose email cannot be switched off (account notices). */
  lockedEmail: NotificationType[];
}

export interface NotificationPreferencesUpdate {
  language?: NotificationLanguage;
  channels?: Partial<Record<NotificationType, NotificationChannel[]>>;
  chatDigest?: boolean;
}

export const NOTIFICATION_TYPES: readonly NotificationType[] = [
  'ORDER_UPDATE', 'RETURN_UPDATE', 'DISPUTE_UPDATE', 'LISTING_MODERATION', 'ACCOUNT', 'CHAT',
];
