const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
const animations = new WeakMap();
// Shared 200ms local page fade: fade the old page out, then fade the new page in.
const FADE_OUT_MS = 100;
const FADE_IN_MS = 100;
const EASE_OUT = "cubic-bezier(0.23, 1, 0.32, 1)";

export function cancelPageFade(page) {
  if (!page) return;
  animations.get(page)?.cancel();
  animations.delete(page);
  if (page?.dataset?.fadePointerEvents !== undefined) {
    page.style.pointerEvents = page.dataset.fadePointerEvents;
    delete page.dataset.fadePointerEvents;
  }
}

function runningFade(page, from, to, duration, easing, finish, lock = false) {
  cancelPageFade(page);
  if (reducedMotion.matches || document.documentElement.dataset.prefMotion==="reduce" || document.documentElement.hasAttribute("data-reduced-motion")) return false;
  if (typeof page?.animate !== "function" || !page.getClientRects().length) return false;
  if (lock) {
    page.dataset.fadePointerEvents = page.style.pointerEvents || "";
    page.style.pointerEvents = "none";
  }
  const animation = page.animate([{ opacity: from }, { opacity: to }], { duration, easing, fill: "both" });
  animations.set(page, animation);
  animation.onfinish = () => {
    if (animations.get(page) !== animation) return;
    cancelPageFade(page);
    if (page.isConnected) finish?.();
  };
  return true;
}

export function revealPage(page) {
  runningFade(page, 0, 1, FADE_IN_MS, EASE_OUT);
}

export function changePage(page, replace) {
  const currentOpacity = page ? Number(getComputedStyle(page).opacity) : 1;
  const swap = () => revealPage(replace());
  if (!runningFade(page, currentOpacity, 0, FADE_OUT_MS, EASE_OUT, swap, true)) swap();
}
