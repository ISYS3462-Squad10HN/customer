import { webBuild } from './src/app/webBuild';
import { readdirSync, readFileSync } from 'node:fs';
import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

const fixtureTarget = process.env.WEB_DISCOVERY_FIXTURE_TARGET;
// CI sets WEB_TESTING_FIXTURES for the Testing image only. It keeps the real portal and sign-in.
const bundlesFixtures =
  process.env.VITE_COMMERCE_DEMO === 'true' ||
  process.env.WEB_TESTING_FIXTURES === 'true';

export default defineConfig({
  plugins: [
    react(),
    {
      name: 'roomscanner-demo-assets',
      generateBundle() {
        if (!bundlesFixtures) return;
        const folder = 'src/features/discovery/fixtures';
        for (const file of readdirSync(folder).filter((name) =>
          name.endsWith('.webp'),
        )) {
          const fileName = folder + '/' + file;
          this.emitFile({
            type: 'asset',
            fileName,
            source: readFileSync(fileName),
          });
        }
      },
    },
  ],
  define: {
    'import.meta.env.WEB_BUILD': JSON.stringify(
      webBuild(
        process.env.WEB_RELEASE_TAG,
        process.env.WEB_PUBLISHED_AT,
        process.env.WEB_REVISION,
        process.env.WEB_HISTORY,
      ),
    ),
    'import.meta.env.DISCOVERY_FIXTURES':
      bundlesFixtures ||
      Boolean(fixtureTarget && process.env.NODE_ENV !== 'production'),
  },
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
