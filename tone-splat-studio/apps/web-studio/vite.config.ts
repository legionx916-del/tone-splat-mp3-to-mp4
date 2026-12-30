import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';
import { fileURLToPath } from 'node:url';

const workspaceRoot = fileURLToPath(new URL('../..', import.meta.url));

export default defineConfig({
  plugins: [react()],
  server: {
    host: '0.0.0.0',
    port: 3000,
    // Empty by default. The preview VM injects its exact hostname through
    // __VITE_ADDITIONAL_SERVER_ALLOWED_HOSTS for each process.
    allowedHosts: [],
    fs: { allow: [workspaceRoot] },
  },
  preview: { host: '0.0.0.0', port: 4173 },
  worker: { format: 'es' },
  optimizeDeps: {
    exclude: ['@huggingface/transformers'],
  },
  build: {
    target: 'es2022',
    chunkSizeWarningLimit: 1800,
  },
  test: {
    environment: 'node',
    include: ['src/**/*.test.ts'],
  },
});
