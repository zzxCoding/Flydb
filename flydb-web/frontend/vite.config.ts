import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  base: './',
  build: { outDir: '../target/frontend', emptyOutDir: true,
    rollupOptions: { input: { workbench: 'index.html', team: 'team.html' } } },
  server: { proxy: { '/api': 'http://127.0.0.1:8317' } },
})
