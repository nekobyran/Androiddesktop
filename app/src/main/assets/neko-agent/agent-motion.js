const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
const animations = new WeakMap();

export function cancelPageFade(page) {
  if (!page) return;
  animations.get(page)?.cancel();
  animations.delete(page);
}

function runningFade(page, from, to, duration, easing, finish) {
  cancelPageFade(page);
  if (reducedMotion.matches || document.documentElement.hasAttribute("data-reduced-motion")) return false;
  if (typeof page?.animate !== "function" || !page.getClientRects().length) return false;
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
  runningFade(page, 0, 1, 145, "ease-out");
}

export function changePage(page, replace) {
  const currentOpacity = page ? Number(getComputedStyle(page).opacity) : 1;
  const swap = () => revealPage(replace());
  if (!runningFade(page, currentOpacity, 0, 85, "ease-in", swap)) swap();
}
