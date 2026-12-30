import { HttpErrorResponse } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { QueryClient } from '@tanstack/angular-query-experimental';
import { lastValueFrom } from 'rxjs';
import { AuthService } from './auth.service';
import { meQueryKeys } from './me-query.keys';
import { SessionRefreshService } from './session-refresh.service';

/** The first page waits for the renewal, so it cannot wait forever. */
const RESTORE_TIMEOUT_MS = 5_000;

/** Brings back the session after a page reload: the access token only lives in memory. */
@Injectable({ providedIn: 'root' })
export class SessionRestoreService {
  private readonly auth = inject(AuthService);
  private readonly sessionRefresh = inject(SessionRefreshService);
  private readonly queryClient = inject(QueryClient);

  /**
   * Run from the app initializer, before the first route. Never rejects: without a token, the
   * route guards send the visitor to the login page.
   */
  async restore(): Promise<void> {
    if (!this.auth.mayHaveSession()) {
      return;
    }
    try {
      await this.sessionRefresh.refresh(RESTORE_TIMEOUT_MS);
    } catch (err: unknown) {
      // Any other failure says nothing about the session, so the next reload tries again.
      if (err instanceof HttpErrorResponse && err.status === 401) {
        this.auth.clearSession();
      }
      return;
    }
    // Not awaited: the page does not need the email to start.
    void this.loadUsername();
  }

  /** Only the login form knows the email, and a reload skips it. */
  private async loadUsername(): Promise<void> {
    try {
      const me = await this.queryClient.fetchQuery({
        queryKey: meQueryKeys.profile(),
        queryFn: () => lastValueFrom(this.auth.getMyProfile()),
        retry: 1,
      });
      if (this.auth.token() != null) {
        this.auth.username.set(me.email);
      }
    } catch {
      /* The menu stays without the email; everything else works. */
    }
  }
}
