import { createServer } from 'vite';

// 在普通Node进程运行完整Vite/PostCSS配置；仅代理目标是本地HTTP替身。
const server = await createServer({
  configFile: './vite.config.ts', logLevel: 'error', cacheDir: 'node_modules/.vite-proxy-test',
  server: { host: '127.0.0.1', port: 0, open: false,
    proxy: { '/api': { target: process.argv[2] } } },
});
await server.listen();
process.send?.({ url: `http://127.0.0.1:${server.httpServer.address().port}` });
const close = async () => { await server.close(); process.exit(0); };
process.on('SIGTERM', close);
process.on('disconnect', close);
