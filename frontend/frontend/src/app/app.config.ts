import { ApplicationConfig, inject, provideAppInitializer, provideBrowserGlobalErrorListeners } from '@angular/core';
import { IMAGE_LOADER } from '@angular/common';
import { provideRouter, withInMemoryScrolling } from '@angular/router';

import { routes } from './app.routes';
import { provideHttpClient, withInterceptors, withFetch } from '@angular/common/http';
import { authInterceptor } from './interceptors/auth.interceptor';
import { AuthService } from './services/auth.service';
import { renditionLoader } from './services/image-loader';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideRouter(routes, withInMemoryScrolling({ scrollPositionRestoration: 'enabled' })),
    provideHttpClient(withInterceptors([authInterceptor]), withFetch()),
    // The access token lives in memory (PLAN.md 11.2): renew it from the refresh cookie before the first
    // navigation, so guards see the restored session after a reload.
    provideAppInitializer(() => inject(AuthService).restoreSession()),
    // NgOptimizedImage picks the media rendition for each srcset width (PLAN.md 7.2)
    { provide: IMAGE_LOADER, useValue: renditionLoader },
  ]
};
