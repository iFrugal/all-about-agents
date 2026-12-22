import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    // In development the UI runs here and calls a local "agents serve".
    proxy: { '/api': process.env.AGENTS_API ?? 'http://127.0.0.1:8787' },
  },
  build: {
    // The server's Content-Security-Policy allows only files from our own origin, so nothing is inlined.
    assetsInlineLimit: 0,
    sourcemap: false,
  },
  test: {
    environment: 'jsdom',
    include: ['src/**/*.test.{ts,tsx}'],
    setupFiles: ['src/test-setup.ts'],
    restoreMocks: true,
  },
});
