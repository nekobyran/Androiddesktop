export function copyText(wrap, text, notice, success) {
  const scratch = document.createElement("textarea");
  scratch.value = text;
  scratch.setAttribute("readonly", "");
  scratch.setAttribute("aria-hidden", "true");
  scratch.tabIndex = -1;
  scratch.style.position = "fixed";
  scratch.style.top = "0";
  scratch.style.left = "-9999px";
  scratch.style.opacity = "0";
  scratch.style.pointerEvents = "none";
  wrap.append(scratch);
  scratch.select();
  scratch.setSelectionRange(0, text.length);
  let copied = false;
  try {
    copied = document.execCommand("copy");
  } catch (error) {
    copied = false;
  }
  scratch.remove();
  if (copied) {
    notice(success);
    return;
  }
  if (navigator.clipboard?.writeText) {
    navigator.clipboard.writeText(text).then(
      () => notice(success),
      () => notice("复制失败，请选中文字后手动复制。", true),
    );
    return;
  }
  notice("复制失败，请选中文字后手动复制。", true);
}
