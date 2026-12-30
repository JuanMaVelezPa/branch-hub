import { HttpErrorResponse } from '@angular/common/http';
import { describe, expect, it } from 'vitest';
import type { TranslationKey } from '../i18n/i18n.service';
import { problemDetailMessage } from './http-error';

describe('problemDetailMessage', () => {
  const i18n = { t: (key: TranslationKey) => `translated:${key}` };

  it('translates a 429 instead of showing the detail of nginx', () => {
    const err = new HttpErrorResponse({ status: 429, error: { detail: 'Too many requests.' } });
    expect(problemDetailMessage(err, i18n)).toBe('translated:tooManyRequests');
  });

  it('prefers Problem Details detail field', () => {
    const err = new HttpErrorResponse({
      status: 400,
      error: { type: 'about:blank', title: 'Bad Request', detail: 'Invalid payload' },
    });
    expect(problemDetailMessage(err, i18n)).toBe('Invalid payload');
  });

  it('uses string body when present', () => {
    const err = new HttpErrorResponse({ status: 500, error: 'Server exploded' });
    expect(problemDetailMessage(err, i18n)).toBe('Server exploded');
  });

  it('falls back to Error.message for generic Error', () => {
    expect(problemDetailMessage(new Error('oops'), i18n)).toBe('oops');
  });

  it('returns generic copy for unknown errors', () => {
    expect(problemDetailMessage({}, i18n)).toBe('Unexpected error');
  });
});
