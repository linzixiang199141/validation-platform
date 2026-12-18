import { defineConfig } from "vite";
import vue from "@vitejs/plugin-vue";
/** 开发环境通过同源代理访问平台；生产部署由 MVC 静态入口提供。 */
export default defineConfig({
  plugins: [vue()],
  base: "/studio-vue/",
  server: {
    port: 5174,
    strictPort: true,
    proxy: {
      "/studio/docs": {
        target: process.env.VALIDATION_API_TARGET || "http://127.0.0.1:9080",
        changeOrigin: false,
      },
      "/notifications": {
        target: process.env.VALIDATION_API_TARGET || "http://127.0.0.1:9080",
        changeOrigin: false,
      },
      "/operations": {
        target: process.env.VALIDATION_API_TARGET || "http://127.0.0.1:9080",
        changeOrigin: false,
      },
      "/observability": {
        target: process.env.VALIDATION_API_TARGET || "http://127.0.0.1:9080",
        changeOrigin: false,
      },
      "/findings": {
        target: process.env.VALIDATION_API_TARGET || "http://127.0.0.1:9080",
        changeOrigin: false,
      },
      "/designer": {
        target: process.env.VALIDATION_API_TARGET || "http://127.0.0.1:9080",
        changeOrigin: false,
      },
    },
  },
  build: { sourcemap: false, assetsDir: "assets" },
});
