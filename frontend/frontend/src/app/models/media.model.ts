/** What an upload is for; the server checks it when the photo is attached (PLAN.md 8.1 / 7.2). */
export type MediaPurpose = 'LISTING' | 'REVIEW' | 'AVATAR' | 'CHAT' | 'DISPUTE' | 'LOOKUP';

/** Signed, same-origin renditions served by imgproxy: thumb is a 320 px square crop, card ≤ 640, full ≤ 1600. */
export interface ImageUrls {
  thumb: string;
  card: string;
  full: string;
}

/** A photo as listings, reviews and profiles store it. */
export interface StoredImage {
  mediaId: string;
  alt: string;
  width: number;
  height: number;
  urls: ImageUrls;
}

/** Sent when saving: which uploaded photos to show, in order, with their descriptions. */
export interface ImageRef {
  mediaId: string;
  alt: string;
}

export interface UploadTicket {
  id: string;
  uploadUrl: string;
  method: 'PUT';
  headers: Record<string, string>;
  urlExpiresAt: string;
  confirmBy: string;
}

export interface MediaItem {
  id: string;
  purpose: MediaPurpose;
  status: 'PENDING' | 'READY' | 'REJECTED' | 'EXPIRED' | 'DELETED';
  contentType: string;
  sizeBytes: number;
  width?: number;
  height?: number;
  rejectionReason?: string;
  urls?: ImageUrls;
}

export type UploadEvent = { kind: 'progress'; percent: number } | { kind: 'done'; image: StoredImage };

export const ACCEPTED_TYPES = ['image/jpeg', 'image/png', 'image/webp'] as const;
export const MAX_UPLOAD_BYTES = 8 * 1024 * 1024;

export const toRefs = (images: StoredImage[]): ImageRef[] => images.map(({ mediaId, alt }) => ({ mediaId, alt: alt.trim() }));
