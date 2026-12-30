import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { catchError, from, switchMap, throwError } from 'rxjs';
import { AuthService } from '../auth/auth.service';
import { SessionRefreshService } from '../auth/session-refresh.service';

/** Prevents infinite refresh → retry → 401 → refresh loops on a single logical request. */
const RETRY_AFTER_REFRESH_HEADER = 'X-Retry-After-Refresh';

/**
 * On 401, attempts one cookie-based refresh and retries the request with the new access token.
 * Only a 401 on the refresh itself ends the session: the original 401 then reaches
 * {@link authErrorInterceptor}. Any other refresh failure (429, 5xx, no network) replaces it, so
 * the request fails but the user stays signed in.
 * Runs **before** {@link authErrorInterceptor} in the response chain (see `app.config` interceptor order).
 */
export const refreshInterceptor: HttpInterceptorFn = (req, next) => {
  const auth = inject(AuthService);
  const sessionRefresh = inject(SessionRefreshService);

  return next(req).pipe(
    catchError((err: unknown) => {
      if (!(err instanceof HttpErrorResponse) || err.status !== 401) {
        return throwError(() => err);
      }
      if (req.url.includes('/auth/login') || req.url.includes('/auth/refresh')) {
        return throwError(() => err);
      }
      if (req.headers.has(RETRY_AFTER_REFRESH_HEADER) || auth.token() == null) {
        return throwError(() => err);
      }

      return from(sessionRefresh.refresh()).pipe(
        // Before the retry, so an error of the retried request is reported as it is.
        catchError((refreshErr: unknown) => {
          const sessionEnded = refreshErr instanceof HttpErrorResponse && refreshErr.status === 401;
          return throwError(() => (sessionEnded ? err : refreshErr));
        }),
        switchMap((token) =>
          next(
            req.clone({
              setHeaders: {
                Authorization: `Bearer ${token}`,
                [RETRY_AFTER_REFRESH_HEADER]: '1',
              },
            }),
          ),
        ),
      );
    }),
  );
};
