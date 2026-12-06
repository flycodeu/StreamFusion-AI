import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  base: '/node/static/webui/',
  build: {
    outDir: '../node-agent/app/console/static/webui',
    emptyOutDir: true,
    sourcemap: false,
    rolldownOptions: {
      output: {
        codeSplitting: {
          groups: [
            { name: 'vue-vendor', test: /node_modules[\\/](?:@?vue|vue-router)[\\/]/ },
            { name: 'element-icons', test: /node_modules[\\/]@element-plus[\\/]icons-vue[\\/]/ },
            { name: 'element-plus', test: /node_modules[\\/]element-plus[\\/]/ },
            { name: 'zrender-vendor', test: /node_modules[\\/]zrender[\\/]/ },
            { name: 'echarts-vendor', test: /node_modules[\\/]echarts[\\/]/ },
          ],
        },
      },
    },
  },
  server: {
    host: '127.0.0.1',
    port: 8190,
    strictPort: true,
    proxy: {
      '^/node/(?:api|static)(?:/|$)': {
        target: 'http://127.0.0.1:8100',
        xfwd: true,
      },
      '^/health$': {
        target: 'http://127.0.0.1:8100',
        xfwd: true,
      },
    },
  },
})
