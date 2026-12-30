import { defineConfig, type Plugin } from 'vitest/config';
import react from '@vitejs/plugin-react';
import { readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const workspaceRoot = fileURLToPath(new URL('../..', import.meta.url));
const require = createRequire(import.meta.url);
const ortDist = path.dirname(require.resolve('onnxruntime-web/webgpu'));
const ORT_FILES = ['ort-wasm-simd-threaded.mjs', 'ort-wasm-simd-threaded.wasm'];

/**
 * Serve a self-hosted, non-asyncify onnxruntime-web WASM pair at /ort/.
 * The default asyncify build is 28.7 MB and exceeds the 25 MiB static host file limit;
 * the plain SIMD build is 14.8 MB and runtime wasmPaths in lyrics.worker.ts points at it.
 */
function ortWasmAssets(): Plugin {
  return {
    name: 'tonesplat-ort-wasm-assets',
    configResolved(config) {
      outDir = path.resolve(config.root, config.build.outDir);
      isBuild = config.command === 'build';
    },
    configureServer(server) {
      server.middlewares.use('/ort/', (req, res, next) => {
        const name = (req.url ?? '').split('?')[0].replace(/^\//, '');
        if (!ORT_FILES.includes(name)) return next();
        res.setHeader('Content-Type', name.endsWith('.wasm') ? 'application/wasm' : 'text/javascript');
        res.end(readFileSync(path.join(ortDist, name)));
      });
    },
    generateBundle() {
      for (const name of ORT_FILES) {
        this.emitFile({ type: 'asset', fileName: `ort/${name}`, source: readFileSync(path.join(ortDist, name)) });
      }
    },
    closeBundle() {
      if (!isBuild || !outDir) return;
      const assetsDir = path.join(outDir, 'assets');
      for (const name of readdirSync(assetsDir)) {
        const file = path.join(assetsDir, name);
        if (/^ort-wasm-simd-threaded.*\.wasm$/.test(name)) {
          rmSync(file, { force: true });
          continue;
        }
        if (!name.endsWith('.js')) continue;
        const code = readFileSync(file, 'utf8');
        const next = code.replace(/\/assets\/ort-wasm-simd-threaded[^"'`\\]*\.wasm/g, '/ort/ort-wasm-simd-threaded.wasm');
        if (next !== code) writeFileSync(file, next);
      }
    },
  };
}

let outDir = '';
let isBuild = false;

export default defineConfig({
  plugins: [react(), ortWasmAssets()],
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
