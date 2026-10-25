import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// Built output goes straight into Spring's static resources, so `java -jar` serves the UI at /.
// In dev (`npm run dev` on :5173) the proxy forwards API + WebSocket calls to the Spring app.
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      '/api': 'http://localhost:8080',
      '/ws': { target: 'http://localhost:8080', ws: true },
    },
  },
  build: {
    outDir: '../src/main/resources/static',
    emptyOutDir: true,
  },
})
