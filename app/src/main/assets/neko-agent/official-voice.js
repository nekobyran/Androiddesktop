export function installVoice({ input, send, notice, getState }) {
  const mic = document.getElementById("voice-input");
  const status = document.getElementById("voice-status");
  const messages = {
    system: "请在系统语音窗口中说话",
    permission: "请允许使用麦克风",
    preparing: "正在启动系统语音输入…",
    listening: "正在听，说完停顿或再点一次结束",
    finishing: "正在转成文字…",
  };
  let session = null;
  function display(phase) {
    const listening = phase === "listening";
    mic.disabled = phase === "finishing" || phase === "permission" || phase === "system";
    mic.setAttribute("aria-pressed", String(listening));
    mic.title = listening ? "结束录音" : phase === "preparing" ? "结束语音输入" : "语音输入";
    mic.setAttribute("aria-label", mic.title);
    mic.querySelector("use").setAttribute("href", listening ? "#i-stop" : "#i-mic");
    status.textContent = messages[phase] || "";
    status.hidden = !status.textContent;
  }
  mic.addEventListener("click", () => {
    send("composer-voice", { sessionId: getState().sessionId });
  });
  function cancel() {
    if (session === null) return;
    send("composer-voice-cancel", { sessionId: session });
    session = null;
    display("idle");
  }
  document.addEventListener("visibilitychange", () => {
    if (document.hidden && mic.getAttribute("aria-pressed") === "true") cancel();
  });
  input.form.addEventListener("submit", cancel, true);
  return {
    refresh(enabled) {
      if (!enabled || (session !== null && session !== getState().sessionId)) cancel();
      mic.hidden = !enabled;
    },
    receive(event) {
      if (event.sessionId !== getState()?.sessionId || mic.hidden) return;
      session = event.state === "idle" ? null : event.sessionId;
      display(event.state);
      if (event.error) notice(event.error, true);
      if (event.keyboard) {
        input.focus();
        send("composer-keyboard", { sessionId: event.sessionId });
      }
      if (event.text) {
        input.setRangeText(event.text, input.selectionStart, input.selectionEnd, "end");
        input.dispatchEvent(new Event("input", { bubbles: true }));
        input.focus();
      }
    }
  };
}
