import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

const fixtureTarget = process.env.WEB_DISCOVERY_FIXTURE_TARGET;

export default defineConfig({
  plugins: [react()],
  test: {
    coverage: {
      provider: 'v8',
      include: ['src/**/*.{js,jsx,ts,tsx}'],
      exclude: [
        'src/**/*.test.{js,jsx,ts,tsx}',
        'src/**/*.spec.{js,jsx,ts,tsx}',
        'src/**/*.d.ts',
      ],
      reporter: ['text', 'lcov', 'json-summary'],
      thresholds: { lines: 90 },
    },
  },
  server: {
    proxy: {
      ...(fixtureTarget && {
        '^/api/providers/(?:search|[^/?]+/rooms(?:/[^/?]+)?)(?:\\?|$)': {
          target: fixtureTarget,
          rewrite: (url) => url.replace(/^\/api/, ''),
        },
      }),
      '/api': process.env.WEB_API_PROXY_TARGET ?? 'http://127.0.0.1:8080',
    },
  },
});
