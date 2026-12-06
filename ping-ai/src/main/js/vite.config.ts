import path from 'node:path';
import {defineConfig} from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';

export default defineConfig({
    plugins: [react(), tailwindcss()],
    base: '/assets/ai/',
    build: {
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
