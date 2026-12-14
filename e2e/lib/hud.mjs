// In-page test HUD. Injected into every actor window by the runner (not part of the app bundle).
// pointer-events are off except on its own buttons, so it never blocks the clicks the test performs.
export const HUD_SCRIPT = `(() => {
  if (window.__e2eHud) return;
  const esc = s => String(s ?? '').replace(/[&<>"]/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));
  const style = document.createElement('style');
  style.textContent = \`
  #e2e-hud{position:fixed;top:8px;right:8px;z-index:2147483647;width:380px;max-width:calc(100vw - 16px);
    font:12px/1.45 -apple-system,Segoe UI,Malgun Gothic,sans-serif;color:#f5f3ff;background:rgba(24,20,45,.93);
    border:1px solid #6d5bd0;border-radius:10px;box-shadow:0 6px 24px rgba(0,0,0,.35);pointer-events:none;overflow:hidden}
  #e2e-hud.min .body{display:none}
  #e2e-hud .bar{display:flex;gap:6px;align-items:center;padding:6px 8px;background:#3b2f86}
  #e2e-hud .id{font-weight:700;white-space:nowrap}
  #e2e-hud .name{flex:1;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
  #e2e-hud .body{padding:8px 10px;display:grid;gap:5px}
  #e2e-hud .row{display:flex;gap:6px}#e2e-hud .k{color:#b9adf7;min-width:52px}
  #e2e-hud .badge{padding:1px 7px;border-radius:9px;font-weight:700;white-space:nowrap}
  #e2e-hud .RUN{background:#555}#e2e-hud .PASS{background:#1f9d55}#e2e-hud .FAIL{background:#d93025}
  #e2e-hud .WAIT{background:#b7791f}#e2e-hud .exp-ok{color:#9ae6b4}#e2e-hud .exp-err{color:#fbd38d}
  #e2e-hud button{pointer-events:auto;font:inherit;color:#fff;background:#5a49c8;border:0;border-radius:6px;padding:2px 8px;cursor:pointer}
  #e2e-hud .checks{max-height:150px;overflow:auto;border-top:1px solid #4a3f99;padding-top:4px}
  #e2e-hud .checks div{white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
  #e2e-hud .ok{color:#9ae6b4}#e2e-hud .bad{color:#feb2b2}\`;
  const root = document.createElement('div'); root.id = 'e2e-hud';
  let state = {};
  function render(next) {
    state = next || state;
    const s = state;
    const exp = s.expectKind === 'error' ? '<span class="exp-err">의도된 오류</span>' : '<span class="exp-ok">정상 통과</span>';
    root.innerHTML = '<div class="bar"><span class="id">[' + esc(s.id) + ']</span><span class="name">' + esc(s.name)
      + '</span><span class="badge ' + esc(s.badge || 'RUN') + '">' + esc(s.badgeText || s.badge || 'RUN') + '</span>'
      + '<button data-cmd="pause">' + (s.paused ? '▶ 재개' : '⏸ 정지') + '</button><button data-cmd="next">다음 ▷</button>'
      + '<button data-cmd="min">▁</button></div>'
      + '<div class="body">'
      + '<div class="row"><span class="k">단계</span><span>' + esc(s.stepNo ? s.stepNo + '. ' : '') + esc(s.step) + '</span></div>'
      + '<div class="row"><span class="k">이 창</span><span>' + esc(s.actor) + '</span></div>'
      + '<div class="row"><span class="k">가상 시각</span><span>' + esc(s.clock) + '</span></div>'
      + '<div class="row"><span class="k">기대</span><span>' + exp + ' · ' + esc(s.expect) + '</span></div>'
      + (s.notice ? '<div class="row"><span class="k">상태</span><span class="badge WAIT">' + esc(s.notice) + '</span></div>' : '')
      + '<div class="checks">' + (s.checks || []).slice(-8).map(c => '<div class="' + (c.ok ? 'ok' : 'bad') + '">'
        + (c.ok ? '✔ ' : '✘ ') + esc(c.layer) + ' · ' + esc(c.label) + (c.ok ? '' : ' (기대 ' + esc(c.expected) + ' / 실제 ' + esc(c.actual) + ')')
        + '</div>').join('') + '</div>'
      + '<div class="row"><span class="k">진행</span><span>' + esc(s.progress) + '</span></div></div>';
    root.querySelectorAll('button').forEach(b => b.onclick = () => {
      if (b.dataset.cmd === 'min') { root.classList.toggle('min'); return; }
      window.__e2eCommand && window.__e2eCommand(b.dataset.cmd);
    });
  }
  window.__e2eHud = { render };
  const mount = () => { if (!document.body) return setTimeout(mount, 20); document.head.appendChild(style); document.body.appendChild(root);
    if (window.__e2eHudPull) window.__e2eHudPull().then(render); else render({}); };
  mount();
})();`;
