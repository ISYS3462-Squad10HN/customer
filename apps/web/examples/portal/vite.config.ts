import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

// Explicit local preview only. Never forward fixture requests to a real service.
export default defineConfig({
  define: { 'import.meta.env.DISCOVERY_FIXTURES': false },
  plugins: [
    react(),
    {
      name: 'portal-preview',
      apply: 'serve',
      transformIndexHtml: {
        order: 'pre',
        handler: (html) =>
          html.replace('/src/main.tsx', '/examples/portal/main.tsx'),
      },
      configureServer(server) {
        server.middlewares.use('/api', (req, res) => {
          res.setHeader('Content-Type', 'application/json');
          if (req.url?.startsWith('/providers/search?')) {
            res.end(
              JSON.stringify({ items: [], nextCursor: null, hasMore: false }),
            );
          } else {
            res.statusCode = 503;
            res.end('{}');
          }
        });
      },
    },
  ],
});
