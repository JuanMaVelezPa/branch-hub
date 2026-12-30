import { HttpErrorResponse } from '@angular/common/http';
import type { I18nService } from '../i18n/i18n.service';
import type { ProblemDetail } from '../models/api-types';

export function isRateLimited(error: unknown): boolean {
  return error instanceof HttpErrorResponse && error.status === 429;
}

/** The API writes its `detail` in English. Only the 429 of nginx has a translated message. */
export function problemDetailMessage(error: unknown, i18n: Pick<I18nService, 't'>): string {
  if (isRateLimited(error)) {
    return i18n.t('tooManyRequests');
  }
  if (error instanceof HttpErrorResponse) {
    const body = error.error as ProblemDetail | undefined;
    if (body?.detail) {
      return body.detail;
    }
    if (typeof error.error === 'string' && error.error.length > 0) {
      return error.error;
    }
    return error.message || 'Request failed';
  }
  if (error instanceof Error) {
    return error.message;
  }
  return 'Unexpected error';
}
