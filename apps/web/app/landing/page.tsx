import type { Metadata } from "next";
import { Landing } from "@/components/landing/Landing";

export const metadata: Metadata = {
  title: "Health help in your language",
  description: "SushrutAI listens in Hindi, Bengali, English and other Indian languages, asks one careful question at a time, and tells you when something needs a doctor. Web and Android.",
};

/** Public marketing page (A2 "Midnight Orbit Story"). "/" stays the Today home. */
export default function LandingPage() {
  return <Landing />;
}
