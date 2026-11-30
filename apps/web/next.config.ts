import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  reactStrictMode: true,
  // Phones on the home network: main.py passes this PC's LAN addresses so the dev server answers them.
  allowedDevOrigins: (process.env.SUSHRUT_DEV_ORIGINS ?? "").split(",").filter(Boolean),
  poweredByHeader: false,
  async redirects() {
    // old flat routes -> new information architecture
    return [
      { source: "/triage", destination: "/ask/check", permanent: false },
      { source: "/prescriptions", destination: "/medicines/rx", permanent: false },
      { source: "/reports", destination: "/health", permanent: false },
      { source: "/profile", destination: "/me", permanent: false },
      { source: "/records", destination: "/health", permanent: false },
      { source: "/context", destination: "/health?view=context", permanent: false },
      { source: "/chats", destination: "/history", permanent: false },
      { source: "/sos", destination: "/emergency", permanent: false },
    ];
  },
  async headers() {
    const headers = [
      { key: "X-Content-Type-Options", value: "nosniff" },
      { key: "Referrer-Policy", value: "no-referrer" },
      { key: "Permissions-Policy", value: "microphone=(self), camera=(self), geolocation=(self)" },
      { key: "X-Frame-Options", value: "SAMEORIGIN" },   // the desktop layout frames its own pages
    ];
    // Hosted builds (NEXT_PUBLIC_API_URL set, e.g. on Vercel): HTTPS only, and the page may talk only to itself and
    // the SushrutAI API (https + wss for live voice). Local development on the home network keeps working without it.
    // Cleaned the same way as lib/api.ts: no scheme → https, spaces/quotes/trailing slash dropped
    let api = (process.env.NEXT_PUBLIC_API_URL ?? "").trim().replace(/^["']|["']$/g, "").replace(/\/+$/, "");
    if (api && !/^https?:\/\//i.test(api)) api = `https://${api}`;
    if (api) {
      let origin: string;
      try {
        origin = new URL(api).origin;
      } catch {
        throw new Error("NEXT_PUBLIC_API_URL is not a web address. Set it to the API's address, for example " +
          "https://sushrutai-api.onrender.com/api/v1 (Vercel → Project → Settings → Environment Variables), then redeploy.");
      }
      const ws = origin.replace(/^http/, "ws");
      headers.push(
        { key: "Strict-Transport-Security", value: "max-age=31536000; includeSubDomains" },
        {
          key: "Content-Security-Policy",
          value: [
            "default-src 'self'",
            `connect-src 'self' ${origin} ${ws}`,
            "script-src 'self' 'unsafe-inline' blob:",   // Next.js inline bootstrap; blob: for the audio worklet
            "style-src 'self' 'unsafe-inline'",
            "img-src 'self' data: blob:",
            "media-src 'self' data: blob:",
            "font-src 'self' data:",
            "worker-src 'self' blob:",
            "frame-src 'self' blob:",             // PDF reports shown from a blob
            "object-src 'none'",
            "frame-ancestors 'self'",
            "base-uri 'self'",
            "form-action 'self'",
          ].join("; "),
        },
      );
    }
    return [{ source: "/(.*)", headers }];
  },
};

export default nextConfig;
