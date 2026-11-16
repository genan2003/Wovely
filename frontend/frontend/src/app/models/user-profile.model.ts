import { ImageRef, StoredImage } from './media.model';

/** A user's profile as GET /api/user/profile/{id} returns it. */
export interface UserProfile {
  username?: string;
  fullName?: string;
  makerStory?: string;
  /** Read-only: the workshop photo's URL (PLAN.md 7.2). */
  workshopImageUrl?: string | null;
  workshopImage?: StoredImage | null;
  city?: string;
}

/** PUT /api/user/profile/{id}: fields left out keep their value; `workshopImage: null` removes the photo. */
export interface UserProfileUpdate {
  fullName?: string;
  makerStory?: string;
  city?: string;
  workshopImage?: ImageRef | null;
}
