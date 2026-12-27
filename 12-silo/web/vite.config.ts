import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

export default defineConfig({
  plugins: [react()],
  base: "/-/",
  // Compilée directement dans les ressources du serveur, qui la distribue.
  build: { outDir: "../server/src/main/resources/public", emptyOutDir: true },
  server: { proxy: { "^/(-/api/|(?!-/).)": "http://localhost:8089" } },
});
