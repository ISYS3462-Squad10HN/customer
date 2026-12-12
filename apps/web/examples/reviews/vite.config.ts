import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

// Explicit fixture server, not a production fallback or API proxy.
export default defineConfig({
  plugins: [
    react(),
    {
      name: 'review-fixture-routes',
      configureServer(server) {
        server.middlewares.use((request, _response, next) => {
          const url = new URL(request.url ?? '/', 'http://fixture.invalid');
          if (
            url.pathname === '/' ||
            url.pathname === '/account' ||
            url.pathname.startsWith('/account/') ||
            url.pathname === '/trips' ||
            url.pathname.startsWith('/trips/') ||
            url.pathname === '/sign-in'
          )
            request.url = '/examples/reviews/index.html' + url.search;
          next();
        });
      },
    },
  ],
  build: { rolldownOptions: { input: 'examples/reviews/index.html' } },
});
