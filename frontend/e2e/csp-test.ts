import { expect, test as base } from '@playwright/test';

/**
 * Playwright's `test`, which also fails when the browser reports a CSP violation: something in the
 * page was blocked, even if the test itself did not notice.
 */
export const test = base.extend<{ cspViolations: string[] }>({
  cspViolations: [
    async ({ page }, use) => {
      const violations: string[] = [];
      page.on('console', (message) => {
        if (/content security policy/i.test(message.text())) {
          violations.push(message.text());
        }
      });

      await use(violations);

      expect(violations, 'CSP violations in the browser console').toEqual([]);
    },
    { auto: true },
  ],
});

export { expect };
