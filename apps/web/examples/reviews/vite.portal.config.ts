import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

export default defineConfig({
  plugins: [
    react(),
    {
      name: 'reviews-portal-fixture',
      configureServer(server) {
        server.middlewares.use((request, _response, next) => {
          const url = new URL(request.url ?? '/', 'http://fixture.invalid');
          if (
            url.pathname === '/' ||
            /^\/(account|trips|inbox|sign-in)(\/|$)/.test(url.pathname)
          )
            request.url = '/examples/reviews/portal.html' + url.search;
          next();
        });
      },
    },
  ],
  build: { rolldownOptions: { input: 'examples/reviews/portal.html' } },
});
