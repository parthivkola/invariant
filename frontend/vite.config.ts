import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

const backendUrl = process.env.INVARIANT_BACKEND_URL ?? 'http://127.0.0.1:8080';
// The local proxy gives the browser and health endpoint the same origin.
const proxy = {
  '/actuator/health': backendUrl,
  '/api/v1': backendUrl,
  '/oauth2': backendUrl,
  '/login/oauth2/code': backendUrl,
};

export default defineConfig({
  plugins: [react()],
  server: {
    host: '127.0.0.1',
    strictPort: true,
    proxy,
  },
  preview: {
    host: '127.0.0.1',
    strictPort: true,
    proxy,
  },
});
