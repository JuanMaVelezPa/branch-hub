import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { QueryClient } from '@tanstack/angular-query-experimental';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiPaths } from '../api/api-paths';
import { API_BASE_URL } from '../config/api-base-url.token';
import { createAppQueryClient } from '../query/query-client.factory';
import { AuthService, SESSION_HINT_KEY } from './auth.service';
import { SessionRefreshService } from './session-refresh.service';
import { SessionRestoreService } from './session-restore.service';

describe('SessionRestoreService', () => {
  let restore: SessionRestoreService;
  let auth: AuthService;
  let httpMock: HttpTestingController;

  beforeEach(() => {
    localStorage.clear();
    localStorage.setItem(SESSION_HINT_KEY, '1');
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: API_BASE_URL, useValue: '' },
        { provide: QueryClient, useFactory: () => createAppQueryClient() },
      ],
    });
    restore = TestBed.inject(SessionRestoreService);
    auth = TestBed.inject(AuthService);
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    vi.useRealTimers();
    httpMock.verify();
  });

  const hint = () => localStorage.getItem(SESSION_HINT_KEY);

  it('sends nothing when nobody has logged in on this browser', async () => {
    localStorage.clear();

    await restore.restore();

    httpMock.expectNone(ApiPaths.authRefresh);
    expect(auth.token()).toBeNull();
  });

  it('restores the token, and then the email from the profile', async () => {
    const done = restore.restore();
    httpMock.expectOne(ApiPaths.authRefresh).flush({ token: 'new-token' });
    await done;
    expect(auth.token()).toBe('new-token');

    const me = await vi.waitFor(() => httpMock.expectOne(ApiPaths.me));
    me.flush({ email: 'admin@example.com' });

    await vi.waitFor(() => expect(auth.username()).toBe('admin@example.com'));
    expect(hint()).toBe('1');
  });

  it('forgets the session when the renewal answers 401', async () => {
    const done = restore.restore();
    httpMock
      .expectOne(ApiPaths.authRefresh)
      .flush(null, { status: 401, statusText: 'Unauthorized' });
    await done;

    expect(auth.token()).toBeNull();
    expect(hint()).toBeNull();
  });

  it('keeps the key when the renewal answers 429', async () => {
    const done = restore.restore();
    httpMock.expectOne(ApiPaths.authRefresh).flush(null, { status: 429, statusText: 'Limited' });
    await done;

    expect(auth.token()).toBeNull();
    expect(hint()).toBe('1');
  });

  it('keeps the key when there is no network', async () => {
    const done = restore.restore();
    httpMock.expectOne(ApiPaths.authRefresh).error(new ProgressEvent('error'));
    await done;

    expect(auth.token()).toBeNull();
    expect(hint()).toBe('1');
  });

  it('gives up after 5 seconds, cancels the request and keeps the key', async () => {
    vi.useFakeTimers();
    const done = restore.restore();
    const req = httpMock.expectOne(ApiPaths.authRefresh);

    await vi.advanceTimersByTimeAsync(4_999);
    expect(req.cancelled).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    await done;

    expect(req.cancelled).toBe(true);
    expect(auth.token()).toBeNull();
    expect(hint()).toBe('1');
  });

  it('shares the renewal with another caller', async () => {
    const done = restore.restore();
    const other = TestBed.inject(SessionRefreshService).refresh();
    httpMock.expectOne(ApiPaths.authRefresh).flush({ token: 'new-token' });

    await done;
    expect(await other).toBe('new-token');
    (await vi.waitFor(() => httpMock.expectOne(ApiPaths.me))).flush({ email: 'a@example.com' });
  });
});
