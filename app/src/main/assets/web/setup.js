// The setup screen. One page, two places: the TV (driven by the remote) and a phone that opened
// the QR link (served by the TV's phone door). Both draw from the same state, so a sign-in started
// on the phone shows on the TV as it happens. Every address here is relative: the page talks only
// to whatever served it, which is always the TV.
(() => {
  const $ = s => document.querySelector(s);
  const TV = new URLSearchParams(location.search).has('tv') || /SolidStateTV/.test(navigator.userAgent);
  const NATIVE = window.VinylTV || null;            // the TV shell's bridge (keyboard, exit)
  document.documentElement.classList.toggle('tv', TV);

  let S = null;              // the last state from the TV
  let changing = false;      // signed in already, choosing a different server
  let pwOpen = false;        // name-and-password form showing
  let busy = false;          // a request is on its way
  let startedDone = null;    // was a server already connected when this page opened?
  let leaving = false, closed = false, looked = false, doneAt = 0, sawPending = false;
  const err = { server: '', signin: '' };   // what the last step on each screen complained about

  const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
  // Plain ASCII on the wire: accents and the like travel as \u escapes, whatever reads the body.
  const wire = o => JSON.stringify(o).replace(/[\u0080-￿]/g, c => '\\u' + c.charCodeAt(0).toString(16).padStart(4, '0'));

  async function api(route, body) {
    const opt = body === undefined ? {} : { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: wire(body) };
    const r = await fetch('api/setup/' + route, opt);
    if (!r.ok) throw new Error('closed');
    return r.json();
  }
  // A step that changes something: show its answer, and its complaint if it has one.
  async function act(route, body, on) {
    if (busy) return null;
    busy = true; if (on) err[on] = ''; render();
    try {
      const r = await api(route, body || {});
      if (r.state) S = r.state;
      if (on && !r.ok) err[on] = r.error || 'That did not work';
      return r;
    } catch (e) {
      if (S && S.via === 'phone') closed = true;
      else if (on) err[on] = 'SolidState did not answer. Try again.';
      return null;
    } finally { busy = false; render(); }
  }

  // ---------- toast ----------
  let toastT = 0;
  function toast(msg, ms = 2400) { const t = $('#toast'); t.textContent = msg; t.classList.add('show'); clearTimeout(toastT); toastT = setTimeout(() => t.classList.remove('show'), ms); }

  // ---------- drawing ----------
  const stage = () => closed ? 'closed' : !S ? '' : S.pending ? 'signin' : (S.configured && !changing ? 'done' : 'server');
  const show = (el, on) => { el.hidden = !on; };
  const setText = (el, t) => { if (el.textContent !== t) el.textContent = t; };

  function render() {
    const st = stage(), phone = S && S.via === 'phone';
    show($('#stServer'), st === 'server'); show($('#stSignin'), st === 'signin');
    show($('#stDone'), st === 'done'); show($('#stClosed'), st === 'closed');
    if (!S) return;
    setText($('#where'), phone ? 'Setting up ' + S.device : '');
    document.body.classList.toggle('busy', busy);
    if (S.pending) sawPending = true;
    setText($('#errServer'), err.server);

    if (st === 'server') {
      show($('#btnKeep'), S.configured);
      show($('#btnDemo'), !S.configured); show($('#demoNote'), !S.configured);   // never in place of somebody's own server
      if (!looked) { looked = true; discover(); }
    }

    if (st === 'signin') {
      const p = S.pending, code = p.code, plex = p.kind === 'plex', jf = p.kind === 'jellyfin';
      const at = p.address ? ' at ' + p.address.replace(/^https?:\/\//, '') : '';
      setText($('#srvName'), p.name);
      setText($('#srvLine'), !plex ? ((p.product || 'Music server') + ' ' + (p.version || '')).trim() + at
        : p.stage === 'server' ? 'Choose the Plex server to play from'
        : p.stage === 'library' ? 'Choose the music library to play from' + at
        : 'Link SolidState to your Plex account');
      if (plex) pwOpen = false;                          // Plex signs in at plex.tv, never here
      else if (!p.quickConnect) pwOpen = true;           // Subsonic, or Jellyfin with Quick Connect turned off
      show($('#qc'), !!code && !pwOpen);
      if (code) {
        setText($('#qcCode'), code);
        setText($('#qcLabel'), plex ? 'Plex link code' : 'Quick Connect code');
        setText($('#qcWait'), plex ? 'Waiting for the code to be typed at plex.tv' : 'Waiting for the code to be approved');
        // The one place this page points at the internet: a link the person follows themselves. It loads nothing from there.
        const how = plex
          ? (phone
            ? `<li>Open <a href="https://plex.tv/link" target="_blank" rel="noopener noreferrer">plex.tv/link</a> on this phone or a computer.</li><li>Sign in to Plex.</li><li>Type the code above.</li>`
            : `<li>Open plex.tv/link on your phone or computer.</li><li>Sign in to Plex.</li><li>Type this code.</li>`)
          : (phone
            ? `<li>Open <a href="${esc(p.address)}/web/#/quickconnect" target="_blank" rel="noopener noreferrer">Jellyfin</a> on this phone and sign in.</li><li>Go to your user menu, then Quick Connect.</li><li>Type the code above and approve it.</li>`
            : `<li>Open Jellyfin on your phone or computer.</li><li>Go to your user menu, then Quick Connect.</li><li>Type this code and approve it.</li>`);
        const key = (phone ? 'p' : 't') + p.kind + p.address;
        if ($('#qcHow').dataset.for !== key) { $('#qcHow').innerHTML = how; $('#qcHow').dataset.for = key; }
      }
      show($('#working'), plex && p.stage === 'working');
      // Plex: a server or a library to choose. Drawn again only when the list changes, so the remote keeps its place.
      const picks = plex && (p.stage === 'server' || p.stage === 'library') ? (p.choices || []) : [];
      const pickKey = p.stage + ':' + picks.map(c => c.id).join(',');
      if ($('#choices').dataset.for !== pickKey) {
        $('#choices').dataset.for = pickKey;
        $('#choices').innerHTML = picks.map(c => `<button data-id="${esc(c.id)}"><b>${esc(c.name)}</b><span>${p.stage === 'server' ? 'Plex server' : 'Music library'}</span></button>`).join('');
      }
      show($('#pw'), pwOpen); show($('#btnLogin'), pwOpen);
      show($('#btnNewCode'), ((jf && p.quickConnect) || (plex && p.stage === 'code')) && !code && !pwOpen);
      show($('#btnPw'), jf && p.quickConnect);
      setText($('#btnPw'), pwOpen ? 'Use a Quick Connect code instead' : 'Use a name and password instead');
      // Said plainly: these two were built from their published documentation, with no server of either kind to try.
      const untried = plex || p.kind === 'emby';
      show($('#newNote'), untried);
      if (untried) setText($('#newNote'), `${plex ? 'Plex' : 'Emby'} support is new and has not been tried on a real ${plex ? 'Plex' : 'Emby'} server yet.`);
      const kept = p.kind === 'subsonic' ? 'a key made from it that this server accepts' : 'the sign-in key the server gives back';
      setText($('#pwNote'), phone
        ? `Your password goes from this phone to the TV over your home Wi-Fi, and the TV hands it to your music server once. It is not kept: the TV keeps only ${kept}, encrypted.`
        : `The password is handed to your music server once and not kept. The TV keeps only ${kept}, encrypted.`);
      setText($('#errSignin'), err.signin || p.error || '');
    }

    if (st === 'done') {
      const lib = S.library || {}, srv = S.server || {};
      // Name what is connected: "Jellyfin", "Plex", or the Subsonic server's own name ("Navidrome").
      const product = ({ jellyfin: 'Jellyfin', emby: 'Emby', plex: 'Plex' })[srv.kind] || srv.name || 'your music server';
      setText($('#doneHead'), phone ? 'All set' : 'Connected to ' + product);
      const line = [product !== srv.name ? srv.name : '', srv.user ? 'signed in as ' + srv.user : ''].filter(Boolean).join(', ');
      setText($('#doneLine'), phone ? 'Connected to ' + product + (line ? ': ' + line : '') : line.charAt(0).toUpperCase() + line.slice(1));
      const n = lib.albums || 0;
      setText($('#libLine'), phone ? 'Pick up the TV remote: your records are on the shelf.'
        : lib.syncing ? (n ? `Filling the shelf: ${n} albums so far` : 'Filling the shelf')
        : lib.error ? `${n} albums on the shelf. The last check did not work: ${lib.error}`
        : `${n} ${n === 1 ? 'album' : 'albums'} on the shelf`);
      show($('#doneRow'), !phone);
      // A sign-in that finished while this screen was up (here or on the phone): on to the records.
      if (TV && (startedDone === false || sawPending) && !leaving) {
        if (!doneAt) doneAt = Date.now();
        const waited = Date.now() - doneAt;
        if (waited > 1500 && (!lib.syncing || n > 0 || waited > 15000)) goDeck();
      }
    } else doneAt = 0;

    // the phone panel on the TV: its door is opened as soon as there is a server to connect
    const ph = TV && S.via === 'tv' && st !== 'done';
    if (!ph) phoneAsked = false; else if (!phoneAsked) openPhone();
    show($('#phone'), ph && (S.phone || phoneAsked));
    if (ph && S.phone) {
      show($('#phoneOn'), true); show($('#phoneOff'), false);
      if ($('#phoneUrl').dataset.url !== S.phone.url) { $('#phoneUrl').dataset.url = S.phone.url; $('#phoneUrl').textContent = S.phone.url.replace(/^http:\/\//, ''); $('#qr').src = 'api/setup/qr.svg?u=' + encodeURIComponent(S.phone.url.slice(-9)); }
    } else if (ph && phoneAsked) { show($('#phoneOn'), false); show($('#phoneOff'), true); }

    if (TV) keepFocus();
  }

  // ---------- finding servers on the home network ----------
  async function discover() {
    const box = $('#found');
    box.innerHTML = '<span class="looking">Looking for servers on your network</span>';
    let list = [];
    try { list = (await api('discover')).servers || []; } catch (e) {}
    box.innerHTML = list.map(s => `<button data-address="${esc(s.address)}"><b>${esc(s.name)}</b><span>${esc([s.product !== s.name ? s.product : '', s.version].filter(Boolean).join(' '))} at ${esc(s.address.replace(/^https?:\/\//, ''))}</span></button>`).join('');
    if (list.length && TV && stage() === 'server' && document.activeElement && document.activeElement.id === 'addr' && !$('#addr').value) box.querySelector('button').focus();
  }
  $('#found').addEventListener('click', e => { const b = e.target.closest('button'); if (b) check(b.dataset.address); });

  // ---------- the steps ----------
  async function check(address) {
    toast('Looking for the server');
    const r = await act('check', { address }, 'server');
    if (r && r.ok) { changing = false; pwOpen = false; err.signin = ''; $('#user').value = ''; $('#pass').value = ''; render(); }
  }
  $('#btnCheck').onclick = () => check($('#addr').value);
  $('#btnPlex').onclick = async () => {
    toast('Asking plex.tv for a code');
    const r = await act('plex/start', {}, 'server');
    if (r && r.ok) { changing = false; pwOpen = false; err.signin = ''; render(); }
  };
  $('#btnDemo').onclick = async () => {
    if (busy) return;
    toast('Connecting the demo library. This can take a moment', 60000);   // up to while it is tried again
    await act('demo', {}, 'server');
    $('#toast').classList.remove('show');
  };
  $('#choices').addEventListener('click', e => { const b = e.target.closest('button'); if (b) act('plex/choose', { id: b.dataset.id }, 'signin'); });
  $('#btnKeep').onclick = () => { changing = false; render(); };
  $('#btnOther').onclick = async () => { await act('cancel'); err.server = ''; sawPending = false; if (S && S.configured) changing = true; render(); };
  $('#btnPw').onclick = async () => {
    pwOpen = !pwOpen; err.signin = '';
    if (!pwOpen && S.pending && !S.pending.code) await act('quickconnect', {}, 'signin');
    render(); if (pwOpen) $('#user').focus();
  };
  $('#btnNewCode').onclick = () => act('quickconnect', {}, 'signin');
  $('#btnLogin').onclick = async () => {
    const r = await act('login', { user: $('#user').value, password: $('#pass').value }, 'signin');
    if (r && !r.ok) { $('#pass').value = ''; if (!S.pending) pwOpen = false; }
  };
  $('#btnDeck').onclick = () => goDeck();
  $('#btnRefresh').onclick = async () => { await act('refresh'); toast('Checking the music server for new albums'); };
  $('#btnChange').onclick = () => { changing = true; looked = false; err.server = ''; render(); $('#addr').focus(); };
  let outArmed = 0;
  $('#btnOut').onclick = async () => {
    // Twice to mean it: signing out empties the shelf on this TV.
    if (Date.now() - outArmed > 4000) { outArmed = Date.now(); toast('Press again to sign out and empty the shelf', 4000); return; }
    outArmed = 0; startedDone = false; await act('signout'); looked = false; render();
  };
  // Enter in a text box on a phone or a keyboard: the step's main button. (On the TV, OK opens the keyboard.)
  if (!TV) document.addEventListener('keydown', e => {
    if (e.key !== 'Enter' || !e.target.matches('input')) return;
    e.preventDefault();
    (e.target.id === 'addr' ? $('#btnCheck') : e.target.id === 'user' ? { click: () => $('#pass').focus() } : $('#btnLogin')).click();
  });

  function goDeck() {
    if (leaving || !TV && S && S.via === 'phone') return;
    leaving = true;
    location.href = './' + (TV ? '?tv=1' : '');
  }

  // ---------- the phone door (TV only): open while this screen shows ----------
  let phoneAsked = false;
  async function openPhone() {
    phoneAsked = true;
    try { const r = await api('phone/open', {}); if (r.state) S = r.state; } catch (e) { return; }
    render();
  }
  $('#btnPhone').onclick = openPhone;
  // The TV shell shuts the door when the app leaves the screen (Home, the screensaver): back in front, ask again.
  document.addEventListener('visibilitychange', () => { if (!document.hidden && S && !S.phone) { phoneAsked = false; render(); } });
  addEventListener('pagehide', () => { if (phoneAsked && navigator.sendBeacon) navigator.sendBeacon('api/setup/phone/close'); });

  // ---------- keeping up ----------
  let misses = 0;
  async function poll() {
    try {
      S = await api('state'); misses = 0;
      if (startedDone === null) startedDone = S.configured;
    } catch (e) {
      // The phone's page outlives the door: say so rather than sit there.
      if (++misses >= 3 && (!S || S.via === 'phone')) closed = true;
    }
    render();
    if (!closed && !leaving) setTimeout(poll, 1500);
  }

  // ---------- the remote ----------
  const visible = el => { const r = el.getBoundingClientRect(); return r.width > 0 && r.height > 0 && !el.disabled; };
  const targets = () => [...document.querySelectorAll('main button, main input')].filter(visible);
  function keepFocus() {
    const list = targets(); if (!list.length || list.includes(document.activeElement)) return;
    (list.find(e => e.matches('#found button, #choices button')) || list.find(e => e.tagName === 'INPUT') || list.find(e => e.classList.contains('primary')) || list[0]).focus();
  }
  function move(dir) {
    const list = targets(), cur = document.activeElement;
    if (!list.includes(cur)) { keepFocus(); return; }
    const a = cur.getBoundingClientRect(), ax = a.left + a.width / 2, ay = a.top + a.height / 2;
    let best = null, bestScore = Infinity;
    for (const el of list) {
      if (el === cur) continue;
      const b = el.getBoundingClientRect(), dx = b.left + b.width / 2 - ax, dy = b.top + b.height / 2 - ay;
      const side = dir === 'ArrowLeft' || dir === 'ArrowRight';
      const along = dir === 'ArrowRight' ? dx : dir === 'ArrowLeft' ? -dx : dir === 'ArrowDown' ? dy : -dy;
      // up and down line up on left edges, so a form's main button (first in its row) is the one below a text box
      const across = side ? Math.abs(dy) : Math.abs(b.left - a.left);
      if (along <= 4) continue;
      const sameLine = side ? across < a.height / 2 : Math.abs(dx) < a.width / 2;
      // sideways only along a row (or across to the phone panel); up and down take the nearest
      const score = along + across * (sameLine ? 0.5 : 2) + (side && !sameLine ? 2000 : 0);
      if (score < bestScore) { bestScore = score; best = el; }
    }
    if (best) best.focus();
  }
  // Back: one step back; false lets the TV shell handle it (Back twice leaves the app).
  function back() {
    const st = stage();
    if (st === 'signin') { $('#btnOther').click(); return true; }
    if (st === 'server' && changing) { changing = false; render(); return true; }
    if (st === 'done') { goDeck(); return true; }
    return false;
  }
  // On the TV the keyboard comes up on OK only, never because the arrows landed on a text box (the
  // shelf's search works the same way, see tv.js). A box is read-only until OK is pressed on it: a
  // read-only box takes focus without a keyboard and the TV hands the page its OK press. OK makes it
  // typeable and focuses it afresh, which brings the keyboard up; leaving the box makes it read-only again.
  let opening = false;
  function keyboardUp(el) {
    opening = true;
    el.readOnly = false;
    el.blur(); el.focus({ preventScroll: true });
    opening = false;
    for (const other of document.querySelectorAll('main input')) if (other !== el) other.readOnly = true;   // the box just left (name, on Next)
    if (NATIVE && NATIVE.keyboard) NATIVE.keyboard();
    setTimeout(() => { if (document.activeElement === el) el.scrollIntoView({ block: 'center' }); }, 500);   // clear of the keyboard
  }
  if (TV) for (const el of document.querySelectorAll('main input')) {
    el.readOnly = true;
    el.addEventListener('blur', () => { if (!opening) el.readOnly = true; });
  }
  // The keyboard's own Done/Next key: on from the box. The name leads to the password (keyboard
  // still up); the address and the password lead to the button that uses them, for OK to press.
  function doneTyping(el) {
    if (el.id === 'user') { keyboardUp($('#pass')); return; }
    const btn = el.id === 'addr' ? $('#btnCheck') : $('#btnLogin');
    if (btn && visible(btn)) btn.focus(); else move('ArrowDown');
  }
  if (TV) addEventListener('keydown', e => {
    const k = e.key, el = document.activeElement, box = el && el.tagName === 'INPUT', typing = box && !el.readOnly;
    if (k === 'Escape' || k === 'GoBack' || k === 'BrowserBack' || (k === 'Backspace' && !typing)) { if (back()) e.preventDefault(); return; }
    if (k === 'Enter' || k === ' ') {
      if (el && el.tagName === 'BUTTON') { e.preventDefault(); if (!e.repeat) el.click(); }
      else if (box && k === 'Enter') { e.preventDefault(); if (!e.repeat) { if (typing) doneTyping(el); else keyboardUp(el); } }
      return;
    }
    if (!k.startsWith('Arrow')) {
      if (box && k.length === 1 && !e.ctrlKey && !e.metaKey) el.readOnly = false;   // a real keyboard: type straight in
      return;
    }
    if (typing && (k === 'ArrowLeft' || k === 'ArrowRight')) {
      const atStart = el.selectionStart === 0 && el.selectionEnd === 0, atEnd = el.selectionStart === el.value.length;
      if (!(k === 'ArrowLeft' && atStart) && !(k === 'ArrowRight' && atEnd)) return;
    }
    e.preventDefault(); move(k);
  }, true);

  // what the TV shell calls on every page
  window.vinylTV = { back, toast, leave() {}, media() {}, voiceResult() {} };

  poll();
})();
