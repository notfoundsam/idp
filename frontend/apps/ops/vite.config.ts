import vue from '@vitejs/plugin-vue'
import { defineConfig } from 'vitest/config'

/**
 * `ops` serves these pages from its jar at its own host, so they never go to the shared directory of `WEB_OUT_DIR` that the release
 * stages to S3: Gradle packs `dist` into `ops.jar`.
 */
export default defineConfig({
  base: '/',
  plugins: [vue()],
  define: {
    __APP_VERSION__: JSON.stringify(process.env.APP_VERSION ?? 'dev'),
  },
  build: {
    outDir: 'dist',
    emptyOutDir: true,
    // The CSP allows no data: URLs.
    assetsInlineLimit: 0,
  },
  test: {
    environment: 'happy-dom',
  },
})
