import type { Metadata, Viewport } from "next";
import {
  Fraunces, Nunito, Noto_Sans,
  Noto_Sans_Bengali, Noto_Sans_Gujarati, Noto_Sans_Kannada,
  Noto_Sans_Gurmukhi, Noto_Sans_Malayalam, Noto_Sans_Oriya, Noto_Sans_Tamil, Noto_Sans_Telugu,
  Noto_Nastaliq_Urdu,
} from "next/font/google";
import "./globals.css";
import { Shell } from "@/components/Shell";
import { PREFS_BOOT } from "@/lib/prefs-boot";

const SPLASH_BOOT = `(function(){try{var s=document.getElementById("sushrut-splash");if(!s)return;if(sessionStorage.getItem("sushrut.splash")==="1"||/(?:^|[?&])shot=/.test(location.search)||location.pathname.indexOf("/landing")===0)s.remove();else s.removeAttribute("hidden");}catch(e){}})();`;

// The splash is painted by the server HTML and then shown, animated and removed by plain DOM code (the boot
// script above and LogoSplash). React must not own it: when React rendered this element itself, the boot script's
// changes made hydration fail ("server rendered HTML didn't match the client") and React then crashed in
// insertBefore/removeChild. So React renders only an empty host; the splash and its script are raw HTML inside it,
// which React leaves alone (and a script there runs during page load, before hydration).
const SPLASH_HTML =
  `<div id="sushrut-splash" class="logo-splash is-logo" hidden role="dialog" aria-label="SushrutAI" aria-live="polite">` +
  `<img class="splash-logo" src="/brand/logo-mark.png" alt="" width="160" height="160" decoding="sync" fetchpriority="high">` +
  `<div class="splash-orb-wrap" aria-hidden="true"></div></div>` +
  `<script>${SPLASH_BOOT}</script>`;

// Fraunces + Nunito are the UI faces. Noto_Sans covers Latin + Devanagari (Hindi, Marathi, etc.).
// Remaining Indic scripts are loaded as fallbacks only (unicode-range), not as the UI family.
// Mukta and the extra Noto_Sans_Devanagari family are no longer loaded.
const fraunces = Fraunces({
  display: "swap", subsets: ["latin"], variable: "--font-fraunces",
  axes: ["SOFT", "WONK", "opsz"],
});
const nunito = Nunito({
  display: "swap", subsets: ["latin", "latin-ext"], variable: "--font-nunito",
});
const noto = Noto_Sans({ display: "swap", weight: ["400", "600", "700"], subsets: ["latin", "devanagari"], variable: "--font-noto" });
const beng = Noto_Sans_Bengali({ display: "swap", weight: ["400", "600", "700"], subsets: ["bengali"], variable: "--font-noto-beng" });
const taml = Noto_Sans_Tamil({ display: "swap", weight: ["400", "600", "700"], subsets: ["tamil"], variable: "--font-noto-taml" });
const telu = Noto_Sans_Telugu({ display: "swap", weight: ["400", "600", "700"], subsets: ["telugu"], variable: "--font-noto-telu" });
const gujr = Noto_Sans_Gujarati({ display: "swap", weight: ["400", "600", "700"], subsets: ["gujarati"], variable: "--font-noto-gujr" });
const knda = Noto_Sans_Kannada({ display: "swap", weight: ["400", "600", "700"], subsets: ["kannada"], variable: "--font-noto-knda" });
const mlym = Noto_Sans_Malayalam({ display: "swap", weight: ["400", "600", "700"], subsets: ["malayalam"], variable: "--font-noto-mlym" });
const orya = Noto_Sans_Oriya({ display: "swap", weight: ["400", "600", "700"], subsets: ["oriya"], variable: "--font-noto-orya" });
const guru = Noto_Sans_Gurmukhi({ display: "swap", weight: ["400", "600", "700"], subsets: ["gurmukhi"], variable: "--font-noto-guru" });
const urdu = Noto_Nastaliq_Urdu({ display: "swap", weight: ["400", "600", "700"], subsets: ["arabic"], variable: "--font-noto-urdu" });
const fontVars = [fraunces, nunito, noto, beng, taml, telu, gujr, knda, mlym, orya, guru, urdu].map((f) => f.variable).join(" ");

export const metadata: Metadata = {
  title: { default: "SushrutAI", template: "%s · SushrutAI" },
  description: "Health help in your language. Information only — not a substitute for a doctor.",
  manifest: "/manifest.webmanifest",
};

export const viewport: Viewport = {
  width: "device-width", initialScale: 1, viewportFit: "cover", interactiveWidget: "resizes-content",
  themeColor: [
    { media: "(prefers-color-scheme: light)", color: "#F7F9F8" },
    { media: "(prefers-color-scheme: dark)", color: "#070D1F" },
  ],
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="en" className={fontVars} data-palette="midnight" suppressHydrationWarning>
      <head>
        <link rel="preload" as="image" href="/brand/logo-mark.png" fetchPriority="high" />
        <script dangerouslySetInnerHTML={{ __html: PREFS_BOOT }} />
      </head>
      <body>
        <div id="sushrut-splash-host" suppressHydrationWarning dangerouslySetInnerHTML={{ __html: SPLASH_HTML }} />
        <Shell>{children}</Shell>
      </body>
    </html>
  );
}
