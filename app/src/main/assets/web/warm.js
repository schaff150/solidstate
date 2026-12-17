// Getting the other decks ready ahead of time, so the deck key swaps decks without the record standing still.
// TV only; loaded last and shares app.js's globals (TV, state, wait).
//
// Measured on the onn 4K Plus, 2026-12-17: the first swap to a deck held the whole screen for 0.7 to 1.2 s.
// Two things were left until that moment: the deck's pictures and typefaces were fetched and decoded, and
// (the larger part) the graphics driver built the small programs that draw the deck's shadows, gradients and
// edges. While it builds them nothing on the screen moves, and a picture fetched in advance does not help.
// So each other deck is really drawn once, a piece at a time, in a frame behind the stage at next to no
// opacity (at none at all the browser skips the drawing). The programs last as long as the app runs, so this
// is done once per launch; the pictures and typefaces belong to the page, so every page asks for those.
(() => {
  if (!TV) return;
  const PICTURES = ['s70-deck.webp', 's70-front.webp', 's70-arm.webp', 's70-overarm.webp', 'c70-metal.png',
    's80-deck.webp', 's80-arm.webp', 's80-rack.webp', 'smod-deck.webp', 'smod-arm.webp', 'smod-rack.webp'];
  const DECKS = ['s70', 's80', 'smod'], STEP = 60;
  // not while the needle is being put on or taken off (the moment everybody watches), nor while the shelf is scrolled
  const quiet = async () => { while (state === 'busy' || !document.querySelector('#crate').hidden) await wait(400); };

  // Each picture is also drawn on the page itself, two pixels big and out of sight, and stays there. A large picture
  // the page has never drawn is left out of the first frames (the record lay on a bare deck for 0.1 to 0.2 s); one it
  // has drawn before is waited for, with the old deck still turning. Staying there also keeps the files in memory (1.6 MB).
  async function fetchAll() {
    const strip = document.createElement('div');
    strip.setAttribute('aria-hidden', 'true');
    strip.style.cssText = 'position:fixed;left:0;top:0;width:40px;height:2px;pointer-events:none;z-index:-1;opacity:.004;will-change:transform';
    document.body.appendChild(strip);
    for (const src of PICTURES) {
      const i = new Image(); i.src = src;
      try { await i.decode(); } catch (e) { continue; }
      const dot = document.createElement('i');
      dot.style.cssText = `position:absolute;left:${strip.children.length * 3}px;top:0;width:2px;height:2px;background:url(${src}) center/100% 100%`;
      strip.appendChild(dot);
    }
    // the typefaces' plain Latin files; the others are fetched when a name needs them, as before
    for (const f of document.fonts) if (/^U\+0(000)?-/i.test(f.unicodeRange)) { try { await f.load(); } catch (e) {} }
  }

  async function drawDecks() {
    const now = (document.body.className.match(/skin-(\w+)/) || [])[1], at = DECKS.indexOf(now);
    const others = [1, 2].map(n => DECKS[(at + n) % 3]).filter(s => s !== now);   // in the deck key's order
    const root = document.documentElement, frame = document.createElement('iframe');
    frame.inert = true; frame.tabIndex = -1; frame.setAttribute('aria-hidden', 'true');
    frame.style.cssText = 'position:fixed;left:0;top:0;width:100vw;height:100vh;border:0;pointer-events:none;z-index:-1;opacity:.004';
    const styles = [...document.querySelectorAll('link[rel=stylesheet]')].map(l => l.outerHTML).join('');
    // a copy of the page as it looks while a record plays, with no scripts in it, and every piece out of sight to begin with
    frame.srcdoc = `<!doctype html><html class="tv" data-s70="${root.dataset.s70 || ''}"><head><base href="${location.origin}/">${styles}
      <style>*,*::before,*::after{transition:none!important;animation:none!important}
      #stage>*,#deck>*,#tvdock,#tvdock *{visibility:hidden}#stage>#deck,.go,.go *{visibility:visible!important}</style></head>
      <body class="skin-${others[0]}" data-state="playing" data-side="A">${document.querySelector('#fit').outerHTML}${document.querySelector('#tvdock').outerHTML}</body></html>`;
    const loaded = new Promise(r => { frame.onload = r; });
    document.body.appendChild(frame);
    await loaded;
    const doc = frame.contentDocument;
    doc.querySelector('#stage').classList.add('loaded');
    doc.querySelector('#tvdock').classList.add('show');
    const pieces = [...doc.querySelectorAll('#stage>:not(#deck):not(#art),#deck>*,#tvdock')];
    for (const s of others) {
      pieces.forEach(p => p.classList.remove('go'));
      doc.body.className = 'skin-' + s;
      const strip = doc.querySelector('#tvdock'); strip.className = strip.className.replace(/skin-\w+/, 'skin-' + s);
      await wait(STEP * 3);
      for (const p of pieces) {
        if (doc.defaultView.getComputedStyle(p).display === 'none') continue;
        await quiet();
        p.classList.add('go');
        await wait(STEP);
      }
    }
    frame.remove();
  }

  async function warm() {
    await quiet();
    await fetchAll();
    let done = false;
    try { done = !!sessionStorage.vinylWarm; } catch (e) {}
    if (done) return;
    await drawDecks();
    try { sessionStorage.vinylWarm = '1'; } catch (e) {}
  }
  // Once the record is on the deck and nothing is moving yet; a page with no record on it has no deck to swap.
  document.addEventListener('recordready', () => setTimeout(warm, 300), { once: true });
})();
