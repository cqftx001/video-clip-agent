// Shared helpers for both pages.
function formatMs(ms) {
  if (ms == null) return '--:--';
  const total = Math.floor(ms / 1000);
  const h = Math.floor(total / 3600), m = Math.floor((total % 3600) / 60), s = total % 60;
  const tenth = Math.floor((ms % 1000) / 100);
  const mm = String(m).padStart(2, '0'), ss = String(s).padStart(2, '0');
  return (h > 0 ? h + ':' + mm : mm) + ':' + ss + '.' + tenth;
}

async function getJson(url, options) {
  const res = await fetch(url, options);
  const body = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(body.message || body.error || ('HTTP ' + res.status));
  return body;
}

// Also safe inside a quoted attribute (title="...").
function escapeHtml(text) {
  const div = document.createElement('div');
  div.textContent = text;
  return div.innerHTML.replaceAll('"', '&quot;');
}
