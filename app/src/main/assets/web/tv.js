// TV mode: drive the player from an Android TV remote (D-pad, OK, Back, media keys, mic).
// Loaded after app.js and settings.js and shares their globals (TV, start, stop, flip, skip, openCrate,
// drawCrate, openSettings, showTrouble, ...). Layers from the top: the trouble notice, the Settings panel, the shelf, the dock.
// Desktop pages never enter this file's code paths unless ?tv=1 is set.
(() => {
  if (!TV) return;
  const NATIVE = window.VinylTV || null;          // Java bridge from the TV shell (voice search, exit)
  document.documentElement.classList.toggle('tv-native', !!NATIVE);
  // The launch card is in index.html and shown before the first paint (html.splash, set by the inline
  // head script once per app launch). Here it only leaves: at least 2.1 s after navigation for the
  // animation, and not before the page has loaded (fonts, artwork), so the deck appears whole. 6 s cap.
  const sp = document.getElementById('tvsplash');
  if (sp && document.documentElement.classList.contains('splash')) {
    let gone = false;
    const leave = () => {
      if (gone) return; gone = true;
      setTimeout(() => {
        sp.classList.add('out');
        setTimeout(() => { sp.remove(); document.documentElement.classList.remove('splash'); }, 800);
      }, Math.max(0, 2100 - performance.now()));
    };
    if (document.readyState === 'complete') leave(); else addEventListener('load', leave, { once: true });
    setTimeout(leave, Math.max(0, 6000 - performance.now()));
  } else if (sp) sp.remove();
  if (params.has('auto') || params.has('load')) {   // a reload must not start or reload the record again
    const q = new URLSearchParams(location.search); q.delete('auto'); q.delete('load');
    history.replaceState(null, '', location.pathname + '?' + q.toString());
  }

  // ---------- the dock: the on-screen remote for the deck ----------
  // the three era decks first, then the classic 80s / 2000s decks (the old 1970s hi-fi is retired)
  const SKINS = ['s70', 's80', 'smod'], SKIN_NAME = { s70: 'Seventies', s80: 'Eighties', smod: 'Modern' };
  const dock = document.createElement('nav');
  dock.id = 'tvdock';
  dock.innerHTML = `
    <button data-act="crate"><svg viewBox="0 0 24 24"><path d="M4 4h3v16H4zM9 4h3v16H9zM14.5 4.6l2.9-.8 4.2 15.4-2.9.8z"/></svg><span>Records</span></button>
    <button data-act="play" class="big"><svg class="i-play" viewBox="0 0 24 24"><path d="M7 4l13 8-13 8z"/></svg><svg class="i-stop" viewBox="0 0 24 24"><path d="M6 6h12v12H6z"/></svg><span class="l-play">Start</span><span class="l-stop">Stop</span></button>
    <button data-act="flip"><svg viewBox="0 0 24 24"><path d="M12 4a8 8 0 0 1 7.7 6H22l-3.5 4-3.5-4h2.6A6 6 0 0 0 6.3 9L4.6 7.9A8 8 0 0 1 12 4zm-6.5 6 3.5 4H6.4a6 6 0 0 0 11.3 1l1.7 1.1A8 8 0 0 1 4.3 14H2z"/></svg><span>Flip</span></button>
    <button data-act="next"><svg viewBox="0 0 24 24"><path d="M5 5l9 7-9 7zM15 5h3v14h-3z"/></svg><span>Next song</span></button>
    <button data-act="deck"><svg viewBox="0 0 24 24"><circle cx="11" cy="12" r="8" fill="none" stroke="currentColor" stroke-width="2"/><circle cx="11" cy="12" r="2"/><path d="M19 3l2 1-4 9-1.6-.8z"/></svg><span class="deckname"></span></button>
    <button data-act="settings"><svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="8.2" fill="none" stroke="currentColor" stroke-width="3" stroke-dasharray="3.22 3.22"/><circle cx="12" cy="12" r="5.6" fill="none" stroke="currentColor" stroke-width="3.4"/></svg><span>Settings</span></button>
    <div class="hint">OK to choose · Back to hide</div>`;
  document.body.appendChild(dock);
  const dockBtns = [...dock.querySelectorAll('button')];
  let dockTimer = 0, chosen = false;
  const dockOpen = () => dock.classList.contains('show');
  // While a record is still being fetched the remote cannot call the dock up. It can again once the
  // record is on the deck, or the shelf has opened instead (no record could be loaded: Records must
  // work after that), or 30 s have passed, so a lookup that hangs never locks the remote out.
  let deckReady = !!REC;
  const setReady = () => { deckReady = true; };
  document.addEventListener('recordready', setReady, { once: true });
  document.addEventListener('crateopen', setReady, { once: true });
  document.addEventListener('troubleopen', setReady, { once: true });   // after the notice, the arrows may call up the dock
  setTimeout(setReady, 30000);
  // Called up, the dock stays put (moving along it included) until a button is chosen, or Back/Down.
  // Once something is chosen it goes 1.5 s later while a record spins (the user's call), 5 s when stopped.
  function showDock(focusPrimary) {
    if (settingsOpen() || troubleOpen()) return;   // never over the Settings panel or the trouble notice
    const wasOpen = dockOpen();
    if (!wasOpen) dress();
    dock.classList.add('show');
    dock.dataset.state = state;
    if (focusPrimary || !dock.contains(document.activeElement)) dock.querySelector('[data-act=play]').focus();
    if (!wasOpen) { chosen = false; clearTimeout(dockTimer); }
  }
  const DOCK_HOLD_PLAYING = 1500, DOCK_HOLD_STOPPED = 5000;
  const spinning = () => state === 'playing' || state === 'busy';
  function holdDock() { if (!chosen) return; clearTimeout(dockTimer); dockTimer = setTimeout(hideDock, spinning() ? DOCK_HOLD_PLAYING : DOCK_HOLD_STOPPED); }
  function choose() { chosen = true; holdDock(); }
  function hideDock() { dock.classList.remove('show'); clearTimeout(dockTimer); chosen = false; if (dock.contains(document.activeElement)) document.activeElement.blur(); }
  const currentSkin = () => (document.body.className.match(/skin-(\w+)/) || [])[1] || 's70';
  function act(a) {
    const still = state === 'stopped' || state === 'idle';   // record sitting still (or in the sleeve)
    if (a === 'play' || a === 'flip' || a === 'next') setTimeout(DeckSfx.button, 0);   // the dock is the deck's own control strip: its keys click
    if (a === 'crate') { hideDock(); openCrate(); }
    // Settings opens over the deck and the record plays on; closing it brings the dock back on this key
    else if (a === 'settings') {
      hideDock();
      openSettings(() => { dock.querySelector('[data-act=settings]').focus(); showDock(false); });
    }
    else if (a === 'play') (state === 'playing' || state === 'busy' ? stop : start)();
    else if (a === 'flip') flip();
    else if (a === 'next') skip();
    // The deck key swaps the deck for the record on the platter, for this visit only: it changes neither
    // Settings > Deck style nor the record's remembered era deck, so the record opens as before next time.
    else if (a === 'deck') { setSkin(SKINS[(SKINS.indexOf(currentSkin()) + 1) % SKINS.length]); setTimeout(() => toast(SKIN_NAME[currentSkin()]), DRESS_AFTER); }
    // flipping a still record is choosing a side, not the final choice: keep the dock up for Start
    if (a === 'flip' && still) { setTimeout(() => { dock.dataset.state = state; }, 60); return; }
    if (a !== 'crate' && a !== 'settings') { setTimeout(() => { dock.dataset.state = state; }, 60); choose(); }
  }
  dockBtns.forEach(b => b.addEventListener('click', () => act(b.dataset.act)));
  // The dock wears the deck's look through a skin-* class of its own, put on a moment after the deck's. It is the
  // costliest single thing on the screen to draw again, and the record stands still while a swap is drawn, so the
  // two are drawn one after the other (about 25 ms less in one go on the onn 4K Plus).
  // The note with the deck's name waits with it.
  const DRESS_AFTER = 200;
  let dressT = 0;
  function dress() {
    const s = 'skin-' + currentSkin();
    if (dock.classList.contains(s)) return;
    dock.classList.add('dressing');
    dock.classList.remove(...[...dock.classList].filter(c => /^skin-/.test(c))); dock.classList.add(s);
    dock.querySelector('.deckname').textContent = SKIN_NAME[currentSkin()];
    requestAnimationFrame(() => requestAnimationFrame(() => dock.classList.remove('dressing')));
  }
  dress();
  new MutationObserver(() => { clearTimeout(dressT); dressT = setTimeout(dress, DRESS_AFTER); }).observe(document.body, { attributes: true, attributeFilter: ['class'] });
  // keep the Start/Stop label in step with the deck; once a button was chosen and the record starts, switch to the short hold
  new MutationObserver(() => { dock.dataset.state = state; if (dockOpen()) holdDock(); }).observe(document.body, { attributes: true, attributeFilter: ['data-state'] });

  // ---------- toast ----------
  const tst = document.createElement('div'); tst.id = 'tvtoast'; document.body.appendChild(tst);
  let tstT = 0;
  function toast(msg, ms = 2200) { tst.textContent = msg; tst.classList.add('show'); clearTimeout(tstT); tstT = setTimeout(() => tst.classList.remove('show'), ms); }

  // ---------- the shelf, rebuilt for the remote ----------
  const crate = $('#crate'), find = $('#crateFind'), grid = $('#crateGrid');
  const head = crate.querySelector('.crate-head');
  // Only the grid scrolls. scrollIntoView on a sleeve also scrolled the shelf itself (overflow:hidden still
  // scrolls from code), which pushed the top row partly off the screen when the shelf opened mid-list.
  crate.addEventListener('scroll', () => { if (crate.scrollTop) crate.scrollTop = 0; });
  const mic = document.createElement('button');
  mic.id = 'crateMic'; mic.innerHTML = '<svg viewBox="0 0 24 24"><path d="M12 14a3 3 0 0 0 3-3V5a3 3 0 0 0-6 0v6a3 3 0 0 0 3 3zm5-3a5 5 0 0 1-10 0H5a7 7 0 0 0 6 6.9V21h2v-3.1A7 7 0 0 0 19 11z"/></svg>';
  mic.setAttribute('aria-label', 'Search by voice');   // a mic alone, so the top row fits: the line at the bottom says what it does
  head.insertBefore(mic, find);
  const clear = document.createElement('button'); clear.id = 'crateClear'; clear.textContent = 'Show all'; clear.hidden = true;
  head.insertBefore(clear, head.querySelector('.crate-sort'));
  find.placeholder = 'Type to search';
  const glow = document.createElement('div'); glow.className = 'crate-glow'; crate.prepend(glow);
  const detail = document.createElement('div'); detail.className = 'crate-detail'; crate.appendChild(detail);
  mic.onclick = () => voice();
  clear.onclick = () => { setSearch(''); focusFirstTile(); };
  function setSearch(q) { find.value = q; drawCrate(q); clear.hidden = !q; }
  // The on-screen keyboard comes up on OK only, never because the arrows passed over the search box.
  // The box is read-only until OK is pressed on it: a read-only box takes focus without a keyboard,
  // and the TV hands the page its OK press (on a box that can be typed in, the TV keeps OK to itself,
  // and with inputmode=none it then showed nothing: seen on the onn 4K Plus, 2026-12-12). OK makes it
  // typeable and focuses it afresh, which brings the keyboard up; leaving the box makes it read-only again.
  let opening = false;
  find.readOnly = true;
  function keyboardUp() {
    opening = true;
    find.readOnly = false;
    find.blur(); find.focus({ preventScroll: true });   // focused afresh, so the WebView sees a box to type in
    opening = false;
    if (NATIVE && NATIVE.keyboard) NATIVE.keyboard();   // belt and braces: the WebView usually shows it by itself
  }
  find.addEventListener('blur', () => { if (!opening) find.readOnly = true; });
  find.addEventListener('input', () => { clear.hidden = !find.value; });
  function focusFirstTile() {
    const now = VIEW.findIndex(isNow), i = now >= 0 ? now : Math.max(0, VIEW.findIndex(r => r.playable));
    const t = shelfTile(i) || grid.querySelector('[data-shelf]');
    if (t) { t.focus({ preventScroll: true }); t.scrollIntoView({ block: 'center' }); } else mic.focus();
  }
  document.addEventListener('crateopen', () => setTimeout(focusFirstTile, 30));
  // a new album turned up and the shelf was redrawn under the remote: don't leave focus on nothing
  document.addEventListener('shelfchanged', e => {
    if ((e.detail || []).length) toast('New on the shelf: ' + e.detail[0], 3500);
    if (!crate.hidden && !troubleOpen() && !crate.contains(document.activeElement)) focusFirstTile();
  });
  // YouTube Music results land a moment later: if nothing on the shelf matched, focus the first of them
  let wantTiles = false;                                // OK in the search box / voice: go to the results
  document.addEventListener('cratemore', () => {
    if (crate.hidden || grid.contains(document.activeElement) && document.activeElement.classList.contains('rec')) return;
    if (document.activeElement === find && !wantTiles) return;   // still typing
    wantTiles = false;
    const t = grid.querySelector('.rec[data-ok="1"]'); if (t) { t.focus(); t.scrollIntoView({ block: 'center' }); }
  });
  // stop painting the deck behind the opaque shelf (tv.css .crate-open)
  new MutationObserver(() => document.documentElement.classList.toggle('crate-open', !crate.hidden))
    .observe(crate, { attributes: true, attributeFilter: ['hidden'] });
  let glowFor = '';
  grid.addEventListener('focusin', e => {
    const r = e.target.closest('.rec');
    if (!r) { if (e.target.closest('[data-shelf]')) detail.innerHTML = ''; return; }   // the empty shelf's own buttons say enough
    const rec = crateInfo(r.dataset.id); if (!rec) return;
    const now = REC && String(rec.id) === String(REC.id);
    const i = +r.dataset.i, edge = !jump.hidden && (i % SHELF_COLS === SHELF_COLS - 1 || i === VIEW.length - 1);
    markJump(i);
    detail.innerHTML = `<b>${esc(rec.title)}</b><span>${esc(rec.artist)}${rec.year ? ' · ' + rec.year : ''}</span><em>${edge ? 'Right to jump along the shelf · ' : ''}${rec.playable ? (now ? 'On the deck now · OK to put it back on side one' : 'OK to put it on the deck') : 'Not in the library'}</em>`;
    if (rec.playable && rec.cover && glowFor !== rec.cover) { glowFor = rec.cover; glow.style.backgroundImage = `url("${rec.cover}")`; }
  });

  // ---------- the jump strip: A to Z (or the decades, sorted by year) down the right-hand side ----------
  // Right from the end of a row goes to it; up and down bring each letter's first record into view; OK or Left
  // goes to that record, Back to the one it was left from. Only on a shelf long enough to need it.
  const JUMP_FROM = 60;                                 // more albums than this: ten rows
  const jump = document.createElement('div'); jump.className = 'crate-jump'; jump.hidden = true; crate.appendChild(jump);
  let marks = [], cameFrom = 0;                         // [{ name, at: its first record's place, n: how many }]
  document.addEventListener('shelfdrawn', () => {
    const by = new Map();
    if (VIEW.length > JUMP_FROM) VIEW.forEach((r, i) => { const m = shelfMark(r), g = by.get(m); if (g) g.n++; else by.set(m, { name: m, at: i, n: 1 }); });
    marks = [...by.values()];
    const held = jump.contains(document.activeElement);
    jump.hidden = marks.length < 2;
    crate.classList.toggle('has-jump', !jump.hidden);
    jump.style.top = grid.offsetTop + 'px';
    jump.innerHTML = jump.hidden ? '' : marks.map((m, k) => `<button type="button" data-k="${k}" tabindex="-1">${m.name === 'No year' ? '?' : esc(m.name)}</button>`).join('');
    shelfGaps();                                         // the strip takes a little width, so the sleeves' height changed
    if (held) focusFirstTile();                          // the list was refreshed under the remote
  });
  function markAt(i) { let k = 0; marks.forEach((m, j) => { if (m.at <= i) k = j; }); return k; }
  function markJump(i) {
    if (jump.hidden) return;
    const b = jump.children[markAt(i)], was = jump.querySelector('.on');
    if (b !== was) { if (was) was.classList.remove('on'); b.classList.add('on'); }
  }
  function toJump(i) { cameFrom = i; jump.children[markAt(i)].focus({ preventScroll: true }); }
  function fromJump(i) { const t = shelfTile(i); t.focus({ preventScroll: true }); t.scrollIntoView({ block: 'center' }); }
  // still on the letter it came in by: the record it came from, not that letter's first
  const jumpTo = k => k === markAt(cameFrom) ? cameFrom : marks[k].at;
  jump.addEventListener('focusin', e => {
    const k = +e.target.dataset.k, m = marks[k], i = jumpTo(k);
    markJump(m.at);
    const t = shelfTile(i); if (t) t.scrollIntoView({ block: i === cameFrom ? 'nearest' : 'start' });
    const first = VIEW[m.at], what = m.name === '…' ? 'Other alphabets' : m.name === '#' ? 'Numbers and signs' : m.name;
    detail.innerHTML = `<b>${esc(what)}</b><span>${m.n} ${m.n === 1 ? 'record' : 'records'} · from ${esc(first.artist)}, ${esc(first.title)}</span><em>Up and down to jump · OK to go there</em>`;
  });
  jump.addEventListener('click', e => { const b = e.target.closest('button'); if (b) fromJump(jumpTo(+b.dataset.k)); });

  // ---------- voice (the TV shell's speech recogniser) ----------
  function voice() {
    if (NATIVE && NATIVE.voice) { NATIVE.voice(); return; }
    toast('Voice search works in the TV app. Type instead.'); find.focus();
  }
  const COMMANDS = [[/^(stop|pause|lift( the needle)?)$/, () => stop()], [/^(start|play|resume|put it on)$/, () => start()],
    [/^(flip|flip (it|the record)( over)?|turn (it )?over|other side)$/, () => flip()], [/^(next|next (song|track)|skip)$/, () => skip()],
    [/^(records|shelf|the shelf|record shelf|show records)$/, () => openCrate()]];
  async function voiceResult(text) {
    text = String(text || '').trim(); if (!text) return;
    if (troubleOpen()) hideTrouble();
    if (settingsOpen()) closeSettings();            // what was said is about records: out of Settings first
    const low = text.toLowerCase().replace(/[.!?]+$/, '');
    for (const [re, fn] of COMMANDS) if (re.test(low)) { toast('“' + text + '”'); crate.hidden = true; fn(); return; }
    const play = /^(play|put on)\s+/.test(low);
    const q = low.replace(/^(play|put on|find|search( for)?|show( me)?)\s+/, '').replace(/^(the )?(album|record)\s+/, '').replace(/\s+by\s+/, ' ');
    await loadShelf();
    let hits = shelfMatch(q).filter(r => r.playable);
    if (!hits.length) {                                // fall back to any word matching, best first
      const words = q.split(/\s+/).filter(w => w.length > 2);
      hits = SHELF.filter(r => r.playable).map(r => [r, words.filter(w => (r.artist + ' ' + r.title).toLowerCase().includes(w)).length]).filter(x => x[1]).sort((a, b) => b[1] - a[1]).map(x => x[0]);
    }
    if (play && hits.length === 1) { toast('Putting on ' + hits[0].title); goRecord(hits[0].id, true); return; }
    toast(hits.length ? `“${text}” · ${hits.length} on the shelf` : `Nothing on the shelf for “${text}”`, 3000);
    if (crate.hidden) await openCrate();
    find.value = hits.length ? q : ''; clear.hidden = !find.value;
    drawCrate('', hits.length ? hits : null);
    focusFirstTile();
  }

  // ---------- spatial navigation ----------
  const visible = el => { const r = el.getBoundingClientRect(); return r.width > 0 && r.height > 0 && !el.hidden && !el.disabled; };
  const setPanel = $('#settings'), trouble = $('#trouble');
  function candidates() {
    if (troubleOpen()) return [...trouble.querySelectorAll('button')].filter(visible);
    if (settingsOpen()) return [...setPanel.querySelectorAll('button, [tabindex="0"]')].filter(visible);
    if (!crate.hidden && sortOpen()) return [...$('#crateSortMenu').querySelectorAll('button')].filter(visible);
    // the shelf's top row and what is just below it; from one sleeve to the next moveShelf counts instead
    if (!crate.hidden) return [...head.querySelectorAll('button, input'), ...[...grid.querySelectorAll('.rec')].slice(0, SHELF_COLS), ...grid.querySelectorAll('[data-shelf]')].filter(visible);
    if (dockOpen()) return dockBtns.filter(visible);
    return [];
  }
  // Among the sleeves the next one is known by its place, so nothing is measured: with thousands of records on
  // the shelf, measuring every one at each press made the arrows lag. Returns false to leave it to move().
  function moveShelf(dir) {
    const at = document.activeElement;
    if (jump.contains(at)) {
      const k = +at.dataset.k, to = dir === 'ArrowDown' ? k + 1 : dir === 'ArrowUp' ? k - 1 : -1;
      if (dir === 'ArrowLeft') fromJump(jumpTo(k)); else if (jump.children[to]) jump.children[to].focus({ preventScroll: true });
      return true;
    }
    if (head.contains(at)) { if (dir === 'ArrowDown') shelfTile(0); return false; }
    if (!VIEW.length) return false;
    const on = at.closest('#crateGrid .rec');
    let to;
    if (!on) to = Math.min(VIEW.length - 1, Math.ceil(grid.scrollTop / (ROWS.step || 1)) * SHELF_COLS);   // the sleeve it was on was scrolled away
    else {
      const i = +on.dataset.i, col = i % SHELF_COLS, last = VIEW.length - 1;
      if (dir === 'ArrowLeft') to = col ? i - 1 : i;
      else if (dir === 'ArrowRight') { if (col < SHELF_COLS - 1 && i < last) to = i + 1; else { if (!jump.hidden) toJump(i); return true; } }
      else if (dir === 'ArrowDown') to = i + SHELF_COLS <= last ? i + SHELF_COLS : i - col + SHELF_COLS <= last ? last : i;   // a short last row: its last one
      else if (i < SHELF_COLS) return false;                 // up from the first row: the buttons at the top
      else to = i - SHELF_COLS;
      if (to === i) return true;
    }
    const t = shelfTile(to), far = Math.abs(Math.floor(to / SHELF_COLS) * ROWS.step - grid.scrollTop) > 5 * grid.clientHeight;
    t.focus({ preventScroll: true });
    t.scrollIntoView({ block: 'nearest', behavior: far ? 'auto' : 'smooth' });   // a key held down can outrun the glide: catch up at once
    return true;
  }
  function move(dir) {
    if (!crate.hidden && !troubleOpen() && !settingsOpen() && !sortOpen() && moveShelf(dir)) return true;
    const list = candidates(); if (!list.length) return false;
    const cur = document.activeElement;
    if (!list.includes(cur)) { (troubleOpen() || settingsOpen() ? list[0] : crate.hidden ? dockBtns[1] : list.find(e => e.classList.contains('rec')) || list[0]).focus(); return true; }
    const a = cur.getBoundingClientRect(), ax = a.left + a.width / 2, ay = a.top + a.height / 2;
    let best = null, bestScore = Infinity;
    for (const el of list) {
      if (el === cur) continue;
      const b = el.getBoundingClientRect(), bx = b.left + b.width / 2, by = b.top + b.height / 2;
      const dx = bx - ax, dy = by - ay;
      const along = dir === 'ArrowRight' ? dx : dir === 'ArrowLeft' ? -dx : dir === 'ArrowDown' ? dy : -dy;
      const across = dir === 'ArrowRight' || dir === 'ArrowLeft' ? Math.abs(dy) : Math.abs(dx);
      if (along <= 4) continue;
      // rows/columns first: in a grid, stay in the same row when going sideways
      const sameLine = dir === 'ArrowRight' || dir === 'ArrowLeft' ? across < a.height / 2 : across < a.width / 2;
      const score = along + across * (sameLine ? 0.5 : 3) + (sameLine ? 0 : 400);
      if (score < bestScore) { bestScore = score; best = el; }
    }
    if (best) { best.focus({ preventScroll: true }); best.scrollIntoView({ block: 'nearest', behavior: 'smooth' }); return true; }
    return false;
  }

  // ---------- Back ----------
  // Returns true when the page used the press; the shell exits the app on false.
  // The Settings panel closes first (focus goes back to what opened it). On the shelf Back climbs:
  // a sleeve -> the first button at the top ("Search by voice"), from where Right reaches the search
  // box and Settings -> clear the search, if there is one -> close the shelf. It never lands in the
  // search box itself: that used to bring up the TV's keyboard, and a second Back went typing into it.
  function headFirst() { return [mic, ...head.querySelectorAll('button')].find(visible) || find; }
  function toHead() {
    grid.scrollTop = 0; crate.scrollTop = 0;
    headFirst().focus({ preventScroll: true });
    headHint();
  }
  function headHint() {
    const at = document.activeElement;
    const leave = '<em>' + (find.value ? 'Back to show all' : 'Back for the deck') + '</em>';
    if (sortOpen()) { detail.innerHTML = '<b>Sort the shelf</b><span>Up and down to choose · OK to sort</span><em>Back to leave it as it is</em>'; return; }
    if (at === mic) { detail.innerHTML = '<b>Search by voice</b><span>OK and say an artist or album · Right to type instead · Down for the records</span>' + leave; return; }
    if (at === $('#crateSort')) { detail.innerHTML = '<b>Sort the shelf</b><span>OK to put the records in order by artist, album or year · Down for the records</span>' + leave; return; }
    const way = at === find ? 'OK to type · the mic to say it' : at === mic ? 'Right for search and Settings' : 'Left and right for search and Settings';
    detail.innerHTML = `<b>${at === find ? 'Search the shelf' : 'The top of the shelf'}</b><span>${way} · Down for the records</span><em>${find.value ? 'Back to show all' : 'Back for the deck'}</em>`;
  }
  head.addEventListener('focusin', headHint);       // the line at the bottom follows the arrows along the top row
  function back() {
    if (troubleOpen()) { closeTrouble(); return true; }   // the notice goes; at the start the shelf opens behind it
    if (settingsOpen()) { closeSettings(); return true; }
    if (!crate.hidden) {
      if (sortOpen()) { closeSort(true); headHint(); return true; }   // the Sort menu closes, its order unchanged
      if (jump.contains(document.activeElement)) { fromJump(cameFrom); return true; }   // off the strip, back to the record it was left from
      if (!head.contains(document.activeElement)) { toHead(); return true; }
      if (find.value) {
        const was = document.activeElement;
        setSearch('');
        if (!visible(was) || !head.contains(document.activeElement)) headFirst().focus({ preventScroll: true });   // "Show all" just went
        headHint(); return true;
      }
      crate.hidden = true; return true;
    }
    if (dockOpen()) { hideDock(); return true; }
    return false;
  }

  // ---------- keys ----------
  addEventListener('keydown', e => {
    const k = e.key, inCrate = !crate.hidden, typing = document.activeElement === find;
    if (k === 'Escape' || k === 'GoBack' || k === 'BrowserBack' || (k === 'Backspace' && !typing)) { if (back()) e.preventDefault(); return; }
    // media keys work from anywhere
    if (k === 'MediaPlayPause') { e.preventDefault(); (state === 'playing' || state === 'busy' ? stop : start)(); return; }
    if (k === 'MediaPlay') { e.preventDefault(); start(); return; }
    if (k === 'MediaPause' || k === 'MediaStop') { e.preventDefault(); stop(); return; }
    if (k === 'MediaTrackNext' || k === 'MediaFastForward') { e.preventDefault(); skip(); return; }
    if (k === 'MediaTrackPrevious' || k === 'MediaRewind') { e.preventDefault(); flip(); return; }
    if (k === 'BrowserSearch' || k === 'Find') { e.preventDefault(); voice(); return; }
    // OK on a button: click it ourselves. The browser's own Enter-to-click needs a keypress that
    // remote key events don't always carry; preventDefault stops a second click when it does.
    if ((k === 'Enter' || k === ' ') && document.activeElement && document.activeElement.tagName === 'BUTTON'
        && (dock.contains(document.activeElement) || crate.contains(document.activeElement) || setPanel.contains(document.activeElement) || trouble.contains(document.activeElement))) {
      e.preventDefault(); if (!e.repeat) document.activeElement.click(); return;
    }
    // The notice on top: the arrows move between its buttons, and OK on nothing lands on its first one
    if (troubleOpen()) {
      e.preventDefault();
      if (k.startsWith('Arrow')) move(k); else if (k === 'Enter' && !trouble.contains(document.activeElement)) move('ArrowRight');
      return;
    }
    // Settings on top: the arrows move round its buttons and lines; nothing reaches the shelf or the dock
    if (settingsOpen()) { if (k.startsWith('Arrow')) { e.preventDefault(); move(k); } return; }
    if (!k.startsWith('Arrow') && k !== 'Enter' && k !== ' ') {
      // a real keyboard: type straight into search (the box has to be typeable before the letter lands)
      if (inCrate && k.length === 1 && /\S/.test(k) && !e.ctrlKey && !e.metaKey) { find.readOnly = false; if (!typing) find.focus(); }
      return;
    }
    if (inCrate) {
      // Left/Right move the caret only while the box is being typed in; otherwise they move along the top row
      if (typing && !find.readOnly && (k === 'ArrowLeft' || k === 'ArrowRight')) {
        const atStart = find.selectionStart === 0 && find.selectionEnd === 0, atEnd = find.selectionStart === find.value.length;
        if (!(k === 'ArrowLeft' && atStart) && !(k === 'ArrowRight' && atEnd)) return;
      }
      if (typing && k === 'Enter') {
        e.preventDefault();
        if (find.readOnly) { keyboardUp(); return; }   // OK on the box: the keyboard, nothing else
        wantTiles = !grid.querySelector('.rec'); focusFirstTile(); return;   // done typing: on to the results
      }
      if (k.startsWith('Arrow')) { e.preventDefault(); move(k); }
      return;                                           // Enter on tiles/buttons: their own handlers
    }
    if (!dockOpen()) { e.preventDefault(); if (deckReady) showDock(true); return; }   // first press only wakes the dock
    chosen = false; clearTimeout(dockTimer);           // moving along it again: stay up until the next choice
    if (k === 'ArrowDown') { e.preventDefault(); hideDock(); return; }
    if (k === 'ArrowUp') { e.preventDefault(); return; }
    if (k.startsWith('Arrow')) { e.preventDefault(); move(k); }
  }, true);

  // leaving the app (Home button): lift the needle so nothing plays unseen
  function leave() { if (state === 'playing' || state === 'busy') stop(); }

  function media(m) {
    if (m === 'playpause') (state === 'playing' || state === 'busy' ? stop : start)();
    else if (m === 'play') start(); else if (m === 'stop') stop(); else if (m === 'next') skip(); else if (m === 'flip') flip();
  }

  window.vinylTV = { back, voiceResult, leave, toast, showDock, media };
  // Once the record is on the deck the dock comes up: not before, since its keys have nothing to act on
  // and it would sit over the note saying what is being fetched. Until then the arrows and OK do not
  // call it up either (see deckReady). After "play X" (auto) that counts as the choice; after a shelf
  // pick (load) it stays up with Start focused, so Flip is one press away while the record sits on the platter.
  const firstDock = () => { if (crate.hidden && !troubleOpen() && !dockOpen()) { showDock(true); if (params.has('auto')) choose(); } };
  addEventListener('load', () => setTimeout(() => {
    if (REC) firstDock(); else document.addEventListener('recordready', firstDock, { once: true });
  }, 900));
})();
