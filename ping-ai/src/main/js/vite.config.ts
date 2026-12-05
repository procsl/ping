import path from 'node:path';
import {defineConfig} from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';

// 构建产物落模块级 target/dist（Q49），随后由 pom 复制到 META-INF/resources/assets/ai/；
// 薄壳 META-INF/resources/ai/index.html 直接复用构建产物 index.html（引用 /assets/ai/ 资源）
export default defineConfig({
    plugins: [react(), tailwindcss()],
    base: '/assets/ai/',
    build: {
        // 本配置位于 src/main/js/，outDir 默认相对 root——用绝对路径落模块 target/dist
        outDir: path.resolve(__dirname, '../../../target/dist'),
        emptyOutDir: true,
    },
    server: {
        port: 5173,
        fs: {
            allow: ['..', '../..'],
        },
        proxy: {
            '/v1/channel/ai': {target: 'ws://localhost:10001', ws: true},
            '/v1/ai': {target: 'http://localhost:10001'},
        },
    },
});
