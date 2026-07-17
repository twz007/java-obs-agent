package io.obsagent.chat;

/**
 * Minimal self-contained chat UI (single HTML page, no external deps) served at GET /chat.
 * The agent substitutes __TOKEN__ so the browser's fetch can auth to POST /chat.
 */
public final class ChatPage {
  private static final String HTML = """
<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>obs-agent chat</title>
<style>
  body { font-family: system-ui, -apple-system, sans-serif; max-width: 860px; margin: 24px auto; padding: 0 16px; color: #222; }
  h2 { margin: 0 0 4px; }
  .hint { color: #888; font-size: 0.85em; margin-bottom: 12px; }
  #log { border: 1px solid #ddd; border-radius: 8px; height: 440px; overflow-y: auto; padding: 12px; background: #fafafa; margin-bottom: 10px; }
  .row { margin: 8px 0; white-space: pre-wrap; word-wrap: break-word; }
  .u { color: #0066cc; }
  .b { color: #222; background: #eef6ff; padding: 6px 8px; border-radius: 6px; display: inline-block; max-width: 92%; }
  .t { color: #888; font-size: 0.82em; }
  form { display: flex; gap: 8px; }
  input { flex: 1; padding: 10px; border: 1px solid #ccc; border-radius: 6px; font-size: 14px; }
  button { padding: 10px 20px; border: 0; background: #0066cc; color: #fff; border-radius: 6px; cursor: pointer; font-size: 14px; }
  button:disabled { background: #aaa; }
</style></head>
<body>
<h2>obs-agent chat</h2>
<div class="hint">Ask about the live Java service. The agent calls its tools (recent_metrics, slow_calls, search_logs, thread_dump, watch_method, trace_request) to answer.</div>
<div id="log"></div>
<form id="f"><input id="msg" placeholder="e.g. why is /v3/api-docs slow? any recent errors? trace OrderService..." autocomplete="off" autofocus><button id="send">Send</button></form>
<script>
const T = "__TOKEN__";
const log = document.getElementById('log');
const send = document.getElementById('send');
const add = (cls, text) => { const d = document.createElement('div'); d.className = 'row ' + cls; d.textContent = text; log.appendChild(d); log.scrollTop = log.scrollHeight; return d; };
document.getElementById('f').onsubmit = async (e) => {
  e.preventDefault();
  const m = document.getElementById('msg').value.trim();
  if (!m) return;
  document.getElementById('msg').value = '';
  add('u', 'You: ' + m);
  const think = add('t', 'thinking...');
  send.disabled = true;
  try {
    const r = await fetch('/chat', { method: 'POST', headers: {'Content-Type':'application/json','Authorization':'Bearer '+T}, body: JSON.stringify({message:m}) });
    const j = await r.json();
    think.remove();
    if (!r.ok) { add('t', 'error ' + r.status + ': ' + (j.error || JSON.stringify(j))); }
    else {
      add('b', 'Agent: ' + (j.answer || '(no answer)'));
      if (j.toolCalls && j.toolCalls.length) add('t', 'tools called: ' + j.toolCalls.map(t => t.name).join(', '));
    }
  } catch (err) { think.textContent = 'error: ' + err; }
  finally { send.disabled = false; document.getElementById('msg').focus(); }
};
</script>
</body></html>
""";

  public static String render(String token) {
    return HTML.replace("__TOKEN__", token == null ? "" : token);
  }

  private ChatPage() {}
}
