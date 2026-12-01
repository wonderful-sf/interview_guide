import {defineConfig, loadEnv} from 'vite'
import react from '@vitejs/plugin-react'

// https://vitejs.dev/config/
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '')
  const apiProxyTarget = env.VITE_API_PROXY_TARGET || 'http://localhost:8080'

  return {
    plugins: [react()],
    build: {
      rollupOptions: {
        output: {
          manualChunks: {
            'react-vendor': ['react', 'react-dom', 'react-router-dom'],
            'ui-vendor': ['framer-motion', 'lucide-react'],
            'syntax-highlighter': ['react-syntax-highlighter'],
          },
        },
      },
    },
    server: {
      host: '0.0.0.0',
      port: 5173,
      proxy: {
        '/ws': {
          target: apiProxyTarget,
          ws: true,
          changeOrigin: false,
        },
        '/api': {
          target: apiProxyTarget,
          timeout: 180000,
          proxyTimeout: 180000,
          // 保留浏览器的 Host，与 Origin 一致，避免同源上传被后端误判为跨域。
          changeOrigin: false,
          configure(proxy) {
            proxy.on('error', (_error, _request, response) => {
              if (!response || !('writeHead' in response) || response.headersSent || response.writableEnded) return;
              response.writeHead(503, { 'Content-Type': 'application/json; charset=utf-8' });
              response.end(JSON.stringify({
                code: 503,
                message: '无法连接后端服务，请确认后端已启动后重试',
                data: null,
              }));
            });
          },
        },
      },
    },
  }
});
