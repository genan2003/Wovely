export interface SellerProfile {
    id: string;
    username: string;
    fullName?: string;
    makerStory?: string;
    /** Read-only: the workshop photo's URL (PLAN.md 7.2). */
    workshopImageUrl?: string | null;
    workshopImage?: import('./media.model').StoredImage | null;
    city?: string;
    region?: string;
}
