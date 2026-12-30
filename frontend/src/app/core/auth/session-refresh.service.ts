import { HttpBackend, HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { firstValueFrom, timeout } from 'rxjs';
import { ApiPaths } from '../api/api-paths';
import { API_BASE_URL } from '../config/api-base-url.token';
import type { LoginResponse } from '../models/api-types';
import { apiUrl } from '../util/api-url';
import { AuthService } from './auth.service';

/**
 * Exchanges the refresh cookie for a new access token (`POST /auth/refresh`).
 * Uses `HttpBackend` so the call does not recurse through the interceptors.
 */
@Injectable({ providedIn: 'root' })
export class SessionRefreshService {
  private readonly auth = inject(AuthService);
  private readonly rawHttp = new HttpClient(inject(HttpBackend));
  private readonly url = apiUrl(inject(API_BASE_URL), ApiPaths.authRefresh);

  private inFlight: Promise<string> | null = null;

  /**
   * Callers that arrive while a renewal is in flight share it, so there is never more than one.
   * After `timeoutMs` the request is cancelled, so a late answer cannot replace a newer login.
   */
  refresh(timeoutMs?: number): Promise<string> {
    this.inFlight ??= this.send(timeoutMs).finally(() => {
      this.inFlight = null;
    });
    return this.inFlight;
  }

  private async send(timeoutMs?: number): Promise<string> {
    const request = this.rawHttp.post<LoginResponse>(this.url, {}, { withCredentials: true });
    const res = await firstValueFrom(
      timeoutMs == null ? request : request.pipe(timeout(timeoutMs)),
    );
    if (!res.token) {
      throw new Error('Refresh response missing token');
    }
    this.auth.token.set(res.token);
    return res.token;
  }
}
