import { ImageLoaderConfig } from '@angular/common';
import { ImageUrls } from '../models/media.model';

/** loaderParams for NgOptimizedImage: the photo's renditions, and which one when no srcset is wanted. */
export interface RenditionParams {
  urls: ImageUrls;
  variant?: keyof ImageUrls;
}

/**
 * NgOptimizedImage loader for media renditions (PLAN.md 7.2). The renditions are fixed, signed URLs, so a srcset
 * width maps to the smallest rendition that covers it: ≤ 640 → card, larger → full. Images without
 * {@link RenditionParams} (local assets) are served as they are.
 */
export function renditionLoader(config: ImageLoaderConfig): string {
  const params = config.loaderParams as RenditionParams | undefined;
  if (!params?.urls) {
    return config.src;
  }
  if (params.variant) {
    return params.urls[params.variant];
  }
  if (config.width === undefined) {
    return config.src;
  }
  return config.width <= 640 ? params.urls.card : params.urls.full;
}
