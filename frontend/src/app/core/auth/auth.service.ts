import { HttpClient } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { QueryClient } from '@tanstack/angular-query-experimental';
import { Observable, tap } from 'rxjs';
import { ApiPaths } from '../api/api-paths';
import { API_BASE_URL } from '../config/api-base-url.token';
import type { LoginRequest, LoginResponse, MeProfile } from '../models/api-types';
import { LocalPreferenceStore } from '../preferences/local-preference-store';
import { apiUrl } from '../util/api-url';
import { tryParseJwtPayload } from '../util/jwt';

/**
 * Says that a session may exist, because the refresh cookie is HttpOnly and the SPA cannot see it.
 * Without it, every anonymous visit would send a renewal that fails. It holds no token.
 */
export const SESSION_HINT_KEY = 'branch-hub.session.v1';

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly apiBaseUrl = inject(API_BASE_URL);
  private readonly queryClient = inject(QueryClient);
  private readonly storage = inject(LocalPreferenceStore);

  readonly token = signal<string | null>(null);
  /** Display name from last successful login (memory only; refreshed with access token lifecycle). */
  readonly username = signal<string | null>(null);
  readonly roles = computed(() => tryParseJwtPayload(this.token())?.roles ?? []);

  login(username: string, password: string): Observable<LoginResponse> {
    const body: LoginRequest = { username, password };
    return this.http
      .post<LoginResponse>(apiUrl(this.apiBaseUrl, ApiPaths.authLogin), body)
      .pipe(
        tap((res) => {
          this.queryClient.removeQueries({ queryKey: ['me'] });
          this.token.set(res.token);
          this.username.set(username);
          this.storage.setString(SESSION_HINT_KEY, '1');
        }),
      );
  }

  logout(): Observable<unknown> {
    return this.http
      .post(apiUrl(this.apiBaseUrl, ApiPaths.authLogout), {})
      .pipe(tap(() => this.clearSession()));
  }

  clearSession(): void {
    this.queryClient.removeQueries({ queryKey: ['me'] });
    this.token.set(null);
    this.username.set(null);
    this.storage.remove(SESSION_HINT_KEY);
  }

  /** Whether a renewal is worth trying when the app starts. */
  mayHaveSession(): boolean {
    return this.storage.getString(SESSION_HINT_KEY) === '1';
  }

  getMyProfile(): Observable<MeProfile> {
    return this.http.get<MeProfile>(apiUrl(this.apiBaseUrl, ApiPaths.me));
  }

  hasRole(role: string): boolean {
    return this.roles().includes(role);
  }
}
