import {
  HttpClient,
  HttpErrorResponse,
  provideHttpClient,
  withInterceptors,
} from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { QueryClient } from '@tanstack/angular-query-experimental';
import { firstValueFrom } from 'rxjs';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiPaths } from '../api/api-paths';
import { AuthService } from '../auth/auth.service';
import { API_BASE_URL } from '../config/api-base-url.token';
import { createAppQueryClient } from '../query/query-client.factory';
import { UiFeedbackService } from '../ui-feedback/ui-feedback.service';
import { apiInterceptor } from './api.interceptor';
import { authErrorInterceptor } from './auth-error.interceptor';
import { refreshInterceptor } from './refresh.interceptor';

const DATA_URL = '/api/v1/branches';
const UNAUTHORIZED = { status: 401, statusText: 'Unauthorized' };

/** Lets the renewal promise settle, so the interceptor can send its retry. */
const settle = () => new Promise((resolve) => setTimeout(resolve));

describe('session renewal on 401', () => {
  let http: HttpClient;
  let httpMock: HttpTestingController;
  let auth: AuthService;
  const navigate = vi.fn();
  const warning = vi.fn();

  beforeEach(() => {
    vi.clearAllMocks();
    TestBed.configureTestingModule({
      providers: [
        // Same order as app.config.ts
        provideHttpClient(
          withInterceptors([apiInterceptor, authErrorInterceptor, refreshInterceptor]),
        ),
        provideHttpClientTesting(),
        { provide: API_BASE_URL, useValue: '' },
        { provide: QueryClient, useFactory: () => createAppQueryClient() },
        { provide: Router, useValue: { navigate } },
        { provide: UiFeedbackService, useValue: { warning } },
      ],
    });
    http = TestBed.inject(HttpClient);
    httpMock = TestBed.inject(HttpTestingController);
    auth = TestBed.inject(AuthService);
    auth.token.set('old-token');
  });

  afterEach(() => httpMock.verify());

  function get(url = DATA_URL): Promise<unknown> {
    return firstValueFrom(http.get(url), { defaultValue: 'handled' }).catch((err: unknown) => err);
  }

  it('retries the request with the new token', async () => {
    const result = get();
    httpMock.expectOne(DATA_URL).flush(null, UNAUTHORIZED);
    httpMock.expectOne(ApiPaths.authRefresh).flush({ token: 'new-token' });
    await settle();

    const retry = httpMock.expectOne(DATA_URL);
    expect(retry.request.headers.get('Authorization')).toBe('Bearer new-token');
    retry.flush('data');

    expect(await result).toBe('data');
    expect(auth.token()).toBe('new-token');
  });

  it('sends one renewal for two requests that fail at the same time', async () => {
    const results = [get('/a'), get('/b')];
    httpMock.expectOne('/a').flush(null, UNAUTHORIZED);
    httpMock.expectOne('/b').flush(null, UNAUTHORIZED);
    httpMock.expectOne(ApiPaths.authRefresh).flush({ token: 'new-token' });
    await settle();
    httpMock.expectOne('/a').flush('a');
    httpMock.expectOne('/b').flush('b');

    expect(await Promise.all(results)).toEqual(['a', 'b']);
  });

  it('ends the session when the renewal answers 401', async () => {
    const result = get();
    httpMock.expectOne(DATA_URL).flush(null, UNAUTHORIZED);
    httpMock.expectOne(ApiPaths.authRefresh).flush(null, UNAUTHORIZED);

    expect(await result).toBe('handled');
    expect(auth.token()).toBeNull();
    expect(warning).toHaveBeenCalledOnce();
    expect(navigate).toHaveBeenCalledWith(['/login'], expect.anything());
  });

  it.each([429, 500, 503])('keeps the session when the renewal answers %i', async (status) => {
    const result = get();
    httpMock.expectOne(DATA_URL).flush(null, UNAUTHORIZED);
    httpMock.expectOne(ApiPaths.authRefresh).flush(null, { status, statusText: 'Error' });

    expect(await result).toMatchObject({ status });
    expectSessionKept();
  });

  it('keeps the session when the renewal has no network', async () => {
    const result = get();
    httpMock.expectOne(DATA_URL).flush(null, UNAUTHORIZED);
    httpMock.expectOne(ApiPaths.authRefresh).error(new ProgressEvent('error'));

    const error = await result;
    expect(error).toBeInstanceOf(HttpErrorResponse);
    expect(error).toMatchObject({ status: 0 });
    expectSessionKept();
  });

  it('renews again after a renewal that failed', async () => {
    const first = get();
    httpMock.expectOne(DATA_URL).flush(null, UNAUTHORIZED);
    httpMock.expectOne(ApiPaths.authRefresh).error(new ProgressEvent('error'));
    await first;

    const second = get();
    httpMock.expectOne(DATA_URL).flush(null, UNAUTHORIZED);
    httpMock.expectOne(ApiPaths.authRefresh).flush({ token: 'new-token' });
    await settle();
    httpMock.expectOne(DATA_URL).flush('data');

    expect(await second).toBe('data');
  });

  it('reports the error of the retried request, not the first 401', async () => {
    const result = get();
    httpMock.expectOne(DATA_URL).flush(null, UNAUTHORIZED);
    httpMock.expectOne(ApiPaths.authRefresh).flush({ token: 'new-token' });
    await settle();
    httpMock.expectOne(DATA_URL).flush(null, { status: 500, statusText: 'Error' });

    expect(await result).toMatchObject({ status: 500 });
    expect(auth.token()).toBe('new-token');
    expect(navigate).not.toHaveBeenCalled();
  });

  function expectSessionKept(): void {
    expect(auth.token()).toBe('old-token');
    expect(warning).not.toHaveBeenCalled();
    expect(navigate).not.toHaveBeenCalled();
  }
});
