import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
{{TAILWIND_IMPORT}}import path from 'path';

export default defineConfig({
  plugins: {{PLUGINS_LIST}},
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src'),
    },
  },
  build: {
    chunkSizeWarningLimit: 850,
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (!id.includes('node_modules')) return;
          if (id.includes('/node_modules/react-dom/') || id.includes('/node_modules/react/') || id.includes('/node_modules/scheduler/')) {
            return 'react-vendor';
          }
          if (id.includes('/node_modules/react-router') || id.includes('/node_modules/@tanstack/react-router') || id.includes('/node_modules/wouter/')) {
            return 'router-vendor';
          }
          if (id.includes('/node_modules/framer-motion/') || id.includes('/node_modules/motion/') || id.includes('/node_modules/gsap/') || id.includes('/node_modules/lenis/')) {
            return 'motion-vendor';
          }
          if (id.includes('/node_modules/recharts/') || id.includes('/node_modules/d3-') || id.includes('/node_modules/echarts/') || id.includes('/node_modules/@tanstack/react-table')) {
            return 'data-vendor';
          }
          if (
            id.includes('/node_modules/@radix-ui/') ||
            id.includes('/node_modules/@base-ui/') ||
            id.includes('/node_modules/@base-ui-components/') ||
            id.includes('/node_modules/react-aria') ||
            id.includes('/node_modules/@ark-ui/') ||
            id.includes('/node_modules/@floating-ui/') ||
            id.includes('/node_modules/cmdk/') ||
            id.includes('/node_modules/vaul/') ||
            id.includes('/node_modules/sonner/')
          ) {
            return 'ui-vendor';
          }
          if (id.includes('/node_modules/embla-carousel') || id.includes('/node_modules/@dnd-kit/')) {
            return 'interaction-vendor';
          }
          if (id.includes('/node_modules/three/') || id.includes('/node_modules/@react-three/')) {
            return 'three-vendor';
          }
          if (id.includes('/node_modules/lucide-react/') || id.includes('/node_modules/@phosphor-icons/') || id.includes('/node_modules/@tabler/icons')) {
            return 'icons-vendor';
          }
        },
      },
    },
  },
  server: {
    host: '0.0.0.0',
    port: {{PORT}},
    allowedHosts: true{{PROXY_BLOCK}},
  },
  preview: {
    host: '0.0.0.0',
    port: {{PORT}},
    allowedHosts: true,
  },
});
