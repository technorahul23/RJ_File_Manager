import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// The built app is served by the Kotlin server from 127.0.0.1 only. Nothing is loaded from
// the internet: no fonts, icons or scripts from a CDN (CLAUDE.md rule 1).
export default defineConfig({
  plugins: [react()],
  base: '/',
  build: {
    outDir: 'dist',
    emptyOutDir: true,
    sourcemap: false,
    // Keep everything in files; the Content Security Policy allows no inline code.
    assetsInlineLimit: 0,
    modulePreload: { polyfill: false },
  },
});
