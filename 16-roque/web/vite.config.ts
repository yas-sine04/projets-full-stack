import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

export default defineConfig({
  plugins: [react()],
  // Compilée directement dans les ressources du serveur, qui la distribue.
  build: { outDir: "../server/src/main/resources/public", emptyOutDir: true },
  server: { proxy: { "/api": { target: "http://localhost:8093", ws: true } } },
});
