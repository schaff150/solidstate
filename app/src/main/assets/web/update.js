// New versions of SolidState: the GitHub build only. The in-app service says which build this is
// (/api/update); the Play build answers "play" and nothing here shows. The service does the work
// (Updater.kt); this page only shows it.
// At open: when a newer version is known, a notice on the trouble card (app.js showTrouble), so the remote
// works it as it does any notice: the arrows, OK, and Back for Later. Not over a playing record: then it
// waits for the next open. Settings > About: Check for updates, and Update when a version is known.
// Classic script after app.js and settings.js (uses $, state, showTrouble, hideTrouble, troubleOpen, settingsOpen).
(() => {
  let U = null, mine = false, drawn = '', poll = 0;
  async function get() {
    try { const r = await fetch('/api/update', { cache: 'no-store' }); if (r.ok) U = await r.json(); } catch (e) {}
    return U;
  }
  async function post(what) {
    try {
      const r = await fetch('/api/update/' + what, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' });
      if (r.ok) U = await r.json();
    } catch (e) {}
    return U;
  }
  const github = () => !!U && U.channel === 'github' && !U.byPlay;
  const spinning = () => state === 'playing' || state === 'busy';
  const named = () => 'SolidState ' + (U.available ? U.available.name : '');

  // ---------- the notice ----------
  // Drawn from the service's stage, and drawn afresh only when the stage (or its sentence) changes, so the
  // remote's place on the buttons holds while the download counts up.
  function card(head, text, buttons, onBack) {
    showTrouble(head, text, buttons, onBack);
    $('#trouble').dataset.who = 'update';
  }
  function draw() {
    if (!mine || !U) return;
    // another notice took the card (trouble with the music server): leave it be
    if (drawn && (!troubleOpen() || $('#trouble').dataset.who !== 'update')) { mine = false; stopPoll(); return; }
    const key = U.stage + '|' + (U.say || '');
    if (key === drawn) {
      if (U.stage === 'downloading') $('#troubleText').textContent = `Downloading: ${U.percent}%`;
      return;
    }
    drawn = key;
    const later = ['Later', putOff], again = ['Try again', updateNow];
    switch (U.stage) {
      case 'downloading': return card('Getting ' + named(), `Downloading: ${U.percent}%`, [['Cancel', putOff]], putOff);
      // Behind Android's install prompt, and seen for a moment after Install before Android closes SolidState:
      // no buttons, so it never looks like a question (Back still puts it off, should Android not answer).
      case 'installing': case 'confirm': return card('Installing ' + named(),
        'SolidState closes while the TV installs the new version. Open it again from the home screen when it is done.', [], putOff);
      case 'allow': return card('One step first', U.say, [['Continue', updateNow], later], putOff);
      case 'allowing': return card('One step first', U.say, [later], putOff);
      case 'manual': return card('One step first', U.say, [again, later], putOff);
      case 'failed': return card('The update did not work', U.say, [again, ['Close', putOff]], putOff);
      case 'done': return card('SolidState is up to date', U.say, [['Close', putOff]], putOff);
      default:
        if (!U.available) { mine = false; stopPoll(); if ($('#trouble').dataset.who === 'update') hideTrouble(); return; }
        return card(named() + ' is ready', U.available.notes || 'A new version of SolidState is ready to install.',
          [['Update now', updateNow], later], putOff);
    }
  }
  function stopPoll() { clearInterval(poll); poll = 0; }
  function startPoll() { if (!poll) poll = setInterval(async () => { await get(); draw(); }, 700); }
  function show() { mine = true; drawn = ''; draw(); startPoll(); }
  async function updateNow() { await post('install'); draw(); }
  // Later, Cancel, Close and Back: quiet about this version for a day (a newer one speaks up at once)
  async function putOff() {
    mine = false; stopPoll();
    if ($('#trouble').dataset.who === 'update') hideTrouble();
    await post('later');
    about();
  }

  // When the page opens (and each time the app comes back to the front): the service's check at open may
  // still be running, so it is asked again for a little while.
  async function atOpen(tries) {
    await get();
    if (!github() || mine) return;
    if (U.stage === 'checking' && tries < 20) { setTimeout(() => atOpen(tries + 1), 1500); return; }
    if (!U.available || U.quiet || U.stage !== 'idle') return;
    if (spinning() || troubleOpen() || settingsOpen()) return;   // a record is on: next time
    show();
  }
  // after the launch card has gone (tv.js: at least 2.1 s)
  setTimeout(() => atOpen(0), 3500);
  document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible') setTimeout(() => atOpen(0), 1500); });

  // ---------- Settings > About ----------
  function about() {
    const box = $('#setUpdate');
    box.hidden = !(U && U.channel === 'github');
    if (box.hidden) return;
    const busy = U.stage === 'checking';
    $('#setUpdateLine').textContent = U.byPlay ? 'Updates for this copy of SolidState come from Google Play.'
      : busy ? 'Checking for updates…'
      : U.available ? `Version ${U.available.name} is available.`
      : U.told || '';
    $('#setUpdateCheck').hidden = !!U.byPlay;
    $('#setUpdateNow').hidden = !U.available || !!U.byPlay;
  }
  window.updateAbout = async () => { await get(); about(); };
  $('#setUpdateCheck').onclick = async () => {
    $('#setUpdateLine').textContent = 'Checking for updates…';
    await post('check');
    for (let i = 0; i < 40 && U && U.stage === 'checking'; i++) { await new Promise(r => setTimeout(r, 500)); await get(); }
    if (!U) $('#setUpdateLine').textContent = 'SolidState did not answer. Try again.';
    else about();
  };
  // the notice opens over Settings; Later or Back returns to this button
  $('#setUpdateNow').onclick = async () => {
    await post('install');
    if (!github() || (!U.available && U.stage === 'idle')) return about();
    mine = true; drawn = ''; draw(); startPoll();
  };
})();
