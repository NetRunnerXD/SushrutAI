/** Information architecture shared by the shell, bottom bar and desktop rail. */

export type TabId = "today" | "health" | "meds" | "me";

export const TABS: { id: TabId; href: string; key: "navToday" | "navHealth" | "navMeds" | "navMe" }[] = [
  { id: "today", href: "/", key: "navToday" },
  { id: "health", href: "/health", key: "navHealth" },
  { id: "meds", href: "/medicines", key: "navMeds" },
  { id: "me", href: "/me", key: "navMe" },
];

/** Tab roots keep the bar/rail selection and (on mobile) the bottom bar itself. */
export function tabIdOf(path: string, search = ""): TabId | null {
  if (path === "/") return "today";
  if (path === "/health" || path.startsWith("/health/")) return "health";
  if (path === "/medicines" || path === "/medicines/rx") return "meds";  // reading a prescription stays in the tab
  if (path === "/me" && !/(^|&|\?)panel=settings(&|$)/.test(search)) return "me";
  return null;
}

export function isTabScreen(path: string, search = "") {
  return tabIdOf(path, search) != null;
}
