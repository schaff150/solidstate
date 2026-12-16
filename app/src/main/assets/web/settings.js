// Settings: a panel over the deck page, so the record keeps playing under it (setup.html is a page of
// its own, and going there stops the record; only "Change server or sign out" does). Opened from the
// dock's Settings key on the TV and the shelf's Settings button; Back (TV) or Esc closes it and focus
// goes back to whatever opened it. tv.js treats the open panel as the top layer for the remote.
// Classic script, loaded after app.js (it uses $, TV, controls, audioGraph, deckPref, applyDeckPref)
// and before tv.js. Its only globals are openSettings, closeSettings and settingsOpen.
(() => {
  const panel = $('#settings'), body = $('#setBody');
  const rowDeck = $('#setDeck'), rowSfx = $('#setSfx'), rowSize = $('#setSize');
  const DECK_NAME = { s70: 'Seventies', s80: 'Eighties', smod: 'Modern' };
  let backTo = null, poll = 0;

  const isOpen = () => !panel.hidden;
  function open(from) {
    if (isOpen()) return;
    backTo = from || document.activeElement;
    panel.hidden = false;
    document.documentElement.classList.add('settings-open');   // the deck stops painting behind it on the TV
    drawPicks(); loadServer(); loadStorage(); if (window.updateAbout) updateAbout();
    clearInterval(poll); poll = setInterval(loadServer, 3000);   // the album count moves while the shelf fills
    body.scrollTop = 0;
    const first = body.querySelector('button:not([hidden])'); if (first) first.focus({ preventScroll: true });
  }
  function close() {
    if (!isOpen()) return;
    panel.hidden = true; clearInterval(poll); clearArmed = 0;
    document.documentElement.classList.remove('settings-open');
    const to = backTo; backTo = null;
    if (typeof to === 'function') to();
    else if (to && to.isConnected && to.focus) to.focus({ preventScroll: true });
    else if (panel.contains(document.activeElement)) document.activeElement.blur();
  }

  // ---------- toast (its own, so it shows on the desktop too) ----------
  let toastT = 0;
  function toast(msg, ms = 2600) { const t = $('#setToast'); t.textContent = msg; t.classList.add('show'); clearTimeout(toastT); toastT = setTimeout(() => t.classList.remove('show'), ms); }

  async function post(url, body) {
    const r = await fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body || {}) });
    if (!r.ok) throw new Error('answered ' + r.status);
    return r.json();
  }
  const mark = (row, v) => row.querySelectorAll('button').forEach(b => b.setAttribute('aria-pressed', String(b.dataset.v === v)));

  // ---------- music server: worded as the setup screen's "done" stage ----------
  async function loadServer() {
    let S;
    try { S = await (await fetch('/api/setup/state')).json(); } catch (e) { return; }
    const lib = S.library || {}, srv = S.server;
    $('#setRefresh').hidden = !S.configured;
    if (!srv) { $('#setServer').textContent = 'No music server connected'; $('#setWho').textContent = ''; $('#setShelf').textContent = ''; return; }
    const product = ({ jellyfin: 'Jellyfin', emby: 'Emby', plex: 'Plex' })[srv.kind] || srv.name || 'your music server';
    $('#setServer').textContent = 'Connected to ' + product;
    const line = [product !== srv.name ? srv.name : '', srv.user ? 'signed in as ' + srv.user : ''].filter(Boolean).join(', ');
    $('#setWho').textContent = line.charAt(0).toUpperCase() + line.slice(1);
    const n = lib.albums || 0;
    $('#setShelf').textContent = lib.syncing ? (n ? `Filling the shelf: ${n} albums so far` : 'Filling the shelf')
      : lib.error ? `${n} albums on the shelf. The last check did not work: ${lib.error}`
      : `${n} ${n === 1 ? 'album' : 'albums'} on the shelf`;
  }
  $('#setRefresh').onclick = async () => {
    try { await post('/api/setup/refresh'); toast('Checking the music server for new albums'); setTimeout(loadServer, 800); }
    catch (e) { toast('SolidState did not answer. Try again.'); }
  };
  $('#setChange').onclick = () => { location.href = 'setup.html' + (TV ? '?tv=1' : ''); };

  // ---------- deck style and deck sounds (kept in this page's own storage) ----------
  const SFX_STEPS = [0, 0.5, 1, 2];
  function drawPicks() {
    mark(rowDeck, deckPref());
    const v = parseFloat(localStorage.vinylSfx ?? '1'), now = isNaN(v) ? 1 : v;
    mark(rowSfx, String(SFX_STEPS.reduce((a, b) => Math.abs(b - now) < Math.abs(a - now) ? b : a)));
  }
  rowDeck.addEventListener('click', e => {
    const b = e.target.closest('button'); if (!b) return;
    try { if (b.dataset.v) localStorage.vinylDeckPref = b.dataset.v; else localStorage.removeItem('vinylDeckPref'); } catch (err) {}
    applyDeckPref(); drawPicks();
    toast(b.dataset.v ? `Every record on the ${DECK_NAME[b.dataset.v]} deck` : 'Each record on the deck of its era');
  });
  rowSfx.addEventListener('click', e => {
    const b = e.target.closest('button'); if (!b) return;
    localStorage.vinylSfx = b.dataset.v;
    controls();                                   // the desktop bar's Deck sounds toggle follows
    drawPicks();
    audioGraph();                                 // inside the click, as start() does: a desktop needs it before any sound
    DeckSfx.button();                             // so the new level is heard
  });

  // ---------- storage ----------
  const mb = b => b <= 0 ? '0 MB' : b < 1048576 ? 'under 1 MB' : Math.round(b / 1048576) + ' MB';
  function drawStorage(s) {
    $('#setPictures').textContent = `Sleeve pictures: ${mb(s.pictures.used)} of ${mb(s.pictures.cap)}`;
    $('#setConverted').textContent = `Converted songs: ${mb(s.converted.used)} of ${mb(s.converted.cap)}`;
    mark(rowSize, s.size);
    $('#setVersion').textContent = 'version ' + s.version;
  }
  async function loadStorage() {
    try { const r = await fetch('/api/settings'); if (!r.ok) throw new Error(); drawStorage(await r.json()); }
    catch (e) { $('#setPictures').textContent = 'Sizes are not available just now'; $('#setConverted').textContent = ''; }
  }
  rowSize.addEventListener('click', async e => {
    const b = e.target.closest('button'); if (!b) return;
    try { drawStorage(await post('/api/settings', { size: b.dataset.v })); toast('Storage size: ' + b.textContent); }
    catch (err) { toast('SolidState did not answer. Try again.'); }
  });
  let clearArmed = 0;
  $('#setClear').onclick = async () => {
    // Twice to mean it, like Sign out on the setup screen
    if (Date.now() - clearArmed > 4000) { clearArmed = Date.now(); toast('Press again to clear the pictures and converted songs', 4000); return; }
    clearArmed = 0;
    try { drawStorage(await post('/api/settings/clear')); toast('Cleared. They come back as records need them.'); }
    catch (err) { toast('SolidState did not answer. Try again.'); }
  };

  $('#setClose').onclick = () => close();
  // the desktop: Esc closes (tv.js handles Back on the TV)
  addEventListener('keydown', e => { if (!TV && isOpen() && e.key === 'Escape' && !document.documentElement.classList.contains('trouble-open')) { e.preventDefault(); close(); } });

  window.openSettings = open;
  window.closeSettings = close;
  window.settingsOpen = isOpen;
})();
