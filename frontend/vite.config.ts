import tailwindcss from '@tailwindcss/vite'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// I utvikling sendes API- og passkey-kall videre til Spring Boot.
export default defineConfig({
  plugins: [react(), tailwindcss()],
  server: {
    proxy: {
      '/api': 'http://localhost:8080',
      '/webauthn': 'http://localhost:8080',
      '/login/webauthn': 'http://localhost:8080',
    },
  },
})
