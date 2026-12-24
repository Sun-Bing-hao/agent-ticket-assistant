import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

export default defineConfig({
  plugins: [react()],
  server: {
    host: '0.0.0.0',
    port: 5173,
    watch: {
      usePolling: true,
      interval: 300
    },
    proxy: {
      '/assistant': 'http://localhost:8080',
      '/tickets': 'http://localhost:8080',
      '/orders': 'http://localhost:8080',
      '/knowledge': 'http://localhost:8080',
      '/products': 'http://localhost:8080'
    }
  },
  test: {
    environment: 'jsdom',
    globals: true
  }
})
