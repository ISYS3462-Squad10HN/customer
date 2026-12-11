import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

// Explicitly selected development fixture. Production routing is unchanged.
export default defineConfig({
  plugins: [
    react(),
    {
      name: 'trips-portal-fixture',
      configureServer(server) {
        server.middlewares.use((request, _response, next) => {
          const url = new URL(request.url ?? '/', 'http://fixture.invalid');
          if (
            url.pathname === '/' ||
            url.pathname === '/trips' ||
            url.pathname.startsWith('/trips/') ||
            url.pathname === '/sign-in' ||
            url.pathname === '/account'
          ) {
            request.url = '/examples/trips/portal.html' + url.search;
          }
          next();
        });
      },
    },
  ],
  build: { rolldownOptions: { input: 'examples/trips/portal.html' } },
});
