import { defineConfig } from 'vitest/config';

export default defineConfig({
  test: {
    environment: 'jsdom',
    include: ['src/**/*.{test,spec}.{ts,tsx}'],
    // A cold jsdom worker occasionally needs more than Vitest's 5 s default for
    // the Browse interaction test; assertions are unchanged.
    testTimeout: 15000,
  },
});
