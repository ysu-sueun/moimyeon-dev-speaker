import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

// Visual E2E only (e2e/scripts/stack.mjs). The normal dev server keeps using vite.config.ts.
const backend = process.env.E2E_BACKEND_PORT ?? '18080';

export default defineConfig({
  plugins: [react()],
  server: {
    host: '127.0.0.1',
    port: Number(process.env.E2E_FRONTEND_PORT ?? 15173),
    strictPort: true,
    proxy: { '/api': 'http://127.0.0.1:' + backend },
  },
});
