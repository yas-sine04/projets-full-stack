import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

export default defineConfig({
  plugins: [react()],
  // En développement, l'API doit être lancée avec APP_ORIGIN=http://localhost:5173.
  server: { proxy: { "/api": { target: "http://localhost:8000", ws: true } } },
});
