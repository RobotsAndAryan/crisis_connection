import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    host: true,
  },
  preview: {
    port: 4173,
    host: true,
  },
  build: {
    rollupOptions: {
      output: {
        manualChunks: {
          firebase: [
            'firebase/app',
            'firebase/ai',
            'firebase/app-check',
            'firebase/firestore',
            'firebase/auth',
            'firebase/remote-config',
          ],
          react: ['react', 'react-dom'],
        },
      },
    },
  },
});
