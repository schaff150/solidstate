// Vinyl Player, phase 1: the real library, played side by side.
// The visuals are sketch 002; the clock is now the audio itself.
const $ = s => document.querySelector(s);
const fmt = s => { s = Math.max(0, Math.floor(s)); return Math.floor(s / 60) + ':' + String(s % 60).padStart(2, '0'); };
const esc = s => String(s ?? '').replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
const wait = ms => new Promise(r => setTimeout(r, ms));
const SIDE_NAME = k => ({ A: 'Side One', B: 'Side Two', C: 'Side Three', D: 'Side Four', E: 'Side Five', F: 'Side Six' }[k] || 'Side ' + k);

let REC = null, SIDES = {}, SIDE_KEYS = [], ORDER = [], CREDITS = [], FACTS = [], SONG_FACTS = {}, SLIDES = [], LABELS = {};
const params = new URLSearchParams(location.search);
// TV mode: the Android TV shell adds SolidStateTV to its user agent; ?tv=1 forces it in a browser.
const TV = params.has('tv') || /SolidStateTV/.test(navigator.userAgent);
if (TV) document.documentElement.classList.add('tv');
async function goRecord(id, play) {
  id = String(id);
  const q = new URLSearchParams({ r: id });
  if (params.has('tv')) q.set('tv', '1');
  // play=true (voice "play X") starts it; on the TV a pick from the shelf only lays it on the platter,
  // so a side can be chosen (Flip) before Start drops the needle, as on a real deck
  if (play) q.set('auto', '1');
  else if (TV) q.set('load', '1');
  // what the shelf knows of its deck, so the next page can put that deck up before anything else
  // (always the record's own era: a fixed Deck style setting wins over it when the page opens)
  try { const d = (crateInfo(id) || {}).deck, m = JSON.parse(localStorage.vinylDecks || '{}'); if (d && !m[id] && DECK_SKIN[d]) rememberDeck(id, DECK_SKIN[d]); } catch (e) {}
  location.search = q.toString();
}

// ---------- credits (Discogs: album-level with "A1 to A5" ranges, plus per-track) ----------
function expand(spec) {
  if (!spec) return new Set(ORDER);
  const out = new Set();
  for (const part of spec.split(',').map(s => s.trim()).filter(Boolean)) {
    const m = part.split(/\s+to\s+/);
    if (m.length === 2 && ORDER.includes(m[0]) && ORDER.includes(m[1])) { for (let i = ORDER.indexOf(m[0]); i <= ORDER.indexOf(m[1]); i++) out.add(ORDER[i]); }
    else out.add(part);
  }
  return out;
}
const NOT_PLAYING = /Written|Design|Engineer|Photograph|Cover|Liner|Painting|Technician|Producer|Mastered|Lacquer|Mixed|Recorded|Art Direction|Artwork|Illustration|Management|Coordinator|Executive|Notes|Lyrics By|Music By|Composed|Arranged|Concept|Booking|Legal|Crew|Other|Directed|Remix|Compiled|Edited|Supervised|Score|Translated/;
function role(r) {
  const b = r.match(/\[(.+)\]/);
  let out = (b ? b[1] : r).replace(/"/g, '');
  return out[0].toUpperCase() + out.slice(1).toLowerCase().replace('fender rhodes', 'Fender Rhodes');
}
const PRIORITY = ['Vocals', 'Lead vocals', 'Lead guitar', 'Acoustic guitar', 'Electric guitar', 'Guitar', 'Twelve-string guitar', 'Bass', 'Bass guitar', 'Drums', 'Piano', 'Keyboards', 'Fender Rhodes', 'Organ', 'Synthesizer', 'Harmonica', 'Saxophone'];
const rank = roles => Math.min(...roles.map(r => { const i = PRIORITY.indexOf(r); return i < 0 ? 50 : i; }));
const credsFor = pos => CREDITS.filter(c => c.on.has(pos));

function playersFor(pos) {
  const people = new Map(), backing = [];
  for (const c of credsFor(pos)) {
    if (NOT_PLAYING.test(c.raw)) continue;
    if (/Backing Vocals/i.test(c.raw)) { backing.push(c.name); continue; }
    if (!people.has(c.name)) people.set(c.name, []);
    for (const r of c.raw.split(',').map(x => x.trim()).filter(Boolean)) { const rr = role(r); if (!people.get(c.name).includes(rr)) people.get(c.name).push(rr); }
  }
  const lead = REC.artist;
  const list = [...people].map(([name, roles]) => ({ name, roles: roles.sort((a, b) => rank([a]) - rank([b])) }))
    .sort((a, b) => (b.name === lead) - (a.name === lead) || rank(a.roles) - rank(b.roles));
  const leadSet = new Set(list.map(p => p.name));
  for (const p of list) if (backing.includes(p.name)) p.roles.push('backing vocals');
  return { list, onlyBacking: [...new Set(backing.filter(n => !leadSet.has(n)))] };
}
function writersFor(pos) {
  const w = [...new Set(credsFor(pos).filter(c => /Written|Words|Lyrics|Music By|Composed|Songwriter/i.test(c.raw)).map(c => c.name))];
  return w.sort((a, b) => (b === REC.artist) - (a === REC.artist));
}

// ---------- the label, printed for this pressing ----------
function hue(s) { let h = 0; for (const c of s) h = (h * 31 + c.charCodeAt(0)) % 360; return h; }
// A real label photo (cut from the Discogs gallery, centred on the spindle hole) wins;
// otherwise draw one, in the real label's colour when we know it.
function labelFor(side) { return (REC.labels || {})[side] || makeLabel(side); }
function makeLabel(side) {
  const p = REC.pressing || {}, h = hue((p.label || REC.artist) + REC.title);
  const lc = REC.label_colour;
  const bg = lc ? lc.bg : `hsl(${h},48%,${REC.deck === 'mod' ? 22 : 34}%)`, ink = lc ? lc.ink : `hsl(${h},40%,88%)`;
  const S = SIDES[side] || { tracks: [] };
  // three songs fit inside the round label; the rest is a count, so nothing runs off the paper
  const lines = S.tracks.slice(0, 3).map((t, i) => `<text x="0" y="${54 + i * 15}" font-size="12" text-anchor="middle" fill="${ink}" opacity=".9">${i + 1}. ${esc(t.title.length > 24 ? t.title.slice(0, 23) + '…' : t.title)}</text>`).join('')
    + (S.tracks.length > 3 ? `<text x="0" y="98" font-size="10.5" text-anchor="middle" fill="${ink}" opacity=".7">+ ${S.tracks.length - 3} more</text>` : '');
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="-116 -116 232 232">
    <defs><radialGradient id="g" r=".75"><stop offset="0" stop-color="#fff" stop-opacity=".16"/><stop offset="1" stop-color="#000" stop-opacity=".25"/></radialGradient>
    <path id="top" d="M-88 0 A88 88 0 0 1 88 0"/></defs>
    <circle r="116" fill="${bg}"/><circle r="116" fill="url(#g)"/><circle r="108" fill="none" stroke="${ink}" stroke-opacity=".35" stroke-width="1.2"/>
    <text font-family="Georgia,serif" font-size="19" font-weight="700" letter-spacing="3" fill="${ink}"><textPath href="#top" startOffset="50%" text-anchor="middle">${esc((p.label || '').toUpperCase().slice(0, 26))}</textPath></text>
    <text x="0" y="-40" font-family="Georgia,serif" font-size="15" text-anchor="middle" fill="${ink}">${esc(REC.artist.slice(0, 30))}</text>
    <text x="0" y="-21" font-family="Georgia,serif" font-style="italic" font-size="14" text-anchor="middle" fill="${ink}">${esc(REC.title.slice(0, 32))}</text>
    <text x="-74" y="5" font-family="Arial,sans-serif" font-size="11" fill="${ink}">${esc(p.catno || '')}</text>
    <text x="74" y="5" font-family="Arial,sans-serif" font-size="11" text-anchor="end" fill="${ink}">${side === SIDE_KEYS[0] ? 'SIDE 1' : 'SIDE ' + (SIDE_KEYS.indexOf(side) + 1)}</text>
    <text x="0" y="28" font-family="Arial,sans-serif" font-size="10" text-anchor="middle" fill="${ink}" opacity=".8">33⅓ RPM · STEREO</text>
    <g font-family="Arial,sans-serif">${lines}</g>
    <circle r="7" fill="#111"/></svg>`;
  return 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(svg);
}

// ---------- the vinyl itself: black, or the colour Discogs gives for this pressing ----------
// REC.vinyl.discs = [{colour, finish, accent}], one per disc; sides go two to a disc (A/B, C/D...).
// Static gradients only: they rasterise once and spin with the record's transform, so the TV
// pays nothing per frame for them.
function rgba(hex, a) { const n = parseInt(hex.slice(1), 16); return `rgba(${n >> 16},${(n >> 8) & 255},${n & 255},${a})`; }
function shade(hex, t) {        // t > 0 lightens towards white, t < 0 darkens towards black
  const n = parseInt(hex.slice(1), 16), to = t > 0 ? 255 : 0, k = Math.abs(t);
  return '#' + [n >> 16, (n >> 8) & 255, n & 255].map(c => Math.round(c + (to - c) * k).toString(16).padStart(2, '0')).join('');
}
function discFor(s) {
  const v = REC.vinyl;
  if (!v || !v.discs || !v.discs.length) return null;
  const all = [...new Set(REC.tracks.map(t => t.side))];
  return v.discs[Math.min(Math.floor(Math.max(0, all.indexOf(s)) / 2), v.discs.length - 1)];
}
function vinylLook(d) {
  if (!d || d.finish === 'black') return null;
  const c = d.colour, a = d.accent || shade(c, .5);
  let seed = 0; for (const ch of String(REC.id)) seed = (seed * 31 + ch.charCodeAt(0)) >>> 0;
  const rnd = () => ((seed = (seed * 1664525 + 1013904223) >>> 0) / 4294967296);
  const lit = `radial-gradient(circle at 30% 26%,${rgba('#ffffff', .12)},transparent 50%)`;
  // light coming through a see-through disc: brighter towards the lamp, a lit edge all round
  const glow = (col, mid, edge) => `radial-gradient(circle at 34% 30%,${rgba(shade(col, .35), mid + .12)},transparent 62%),`
    + `radial-gradient(circle closest-side,${rgba(col, mid)} 0 80%,${rgba(shade(col, .2), edge)} 96%,${rgba(shade(col, .6), .95)} 99%,${rgba(col, .7)} 100%)`;
  switch (d.finish) {
    case 'clear':          // you see the mat through it; a cool tint, a bright rim and highlights sell it
      return { bg: `${lit},${glow('#d6e4ec', .2, .5)}` };
    case 'translucent':
      return c === '#ecebe6' || /ghost|milk/i.test(d.name || '')
        ? { bg: `${lit},${glow('#f4f1e8', .78, .9)}` }            // ghosted/milky white: cloudy, not grey
        : { bg: `${lit},${glow(c, .58, .8)}` };
    case 'inner': {        // colour-in-colour: a wispy inner cloud in a (usually clear) body
      const body = d.clear ? '#cfdde6' : c, wisps = Array.from({ length: 6 }, () => {
        const t = rnd() * 6.283, rr = 34 + rnd() * 10, x = 50 + Math.cos(t) * rr / 2, y = 50 + Math.sin(t) * rr / 2;
        return `radial-gradient(${(14 + rnd() * 10).toFixed(0)}% ${(10 + rnd() * 8).toFixed(0)}% at ${x.toFixed(0)}% ${y.toFixed(0)}%,${rgba(a, .7)},transparent)`;
      });
      return { bg: `${lit},${wisps.join(',')},radial-gradient(circle closest-side,${a} 0 44%,${rgba(a, .55)} 52%,${rgba(a, .2)} 58%,transparent 66%),${glow(body, d.clear ? .3 : .9, .6)}` };
    }
    case 'marbled': {      // veins: arcs of the accent and a darker shade, different for every record
      const veins = Array.from({ length: 11 }, (_, k) => {
        const x = 10 + rnd() * 80, y = 10 + rnd() * 80, w = 20 + rnd() * 45, h = 10 + rnd() * 35, at = 55 + rnd() * 25;
        const col = k % 3 === 2 ? shade(c, -.45) : k % 3 === 1 ? '#f4eefc' : a, al = k % 3 === 1 ? .3 : .5;
        return `radial-gradient(${w.toFixed(0)}% ${h.toFixed(0)}% at ${x.toFixed(0)}% ${y.toFixed(0)}%,transparent ${at.toFixed(0)}%,${rgba(col, al)} ${(at + 6).toFixed(0)}%,transparent ${(at + 14 + rnd() * 10).toFixed(0)}%)`;
      });
      const clouds = Array.from({ length: 7 }, () => `radial-gradient(${(20 + rnd() * 25).toFixed(0)}% ${(10 + rnd() * 15).toFixed(0)}% at ${(15 + rnd() * 70).toFixed(0)}% ${(15 + rnd() * 70).toFixed(0)}%,${rgba(a, .55)},transparent)`);
      return { bg: `${lit},${veins.join(',')},${clouds.join(',')},${c}` };
    }
    case 'splatter': {
      const dots = Array.from({ length: 46 }, () => {
        const ang = rnd() * 6.283, rad = 36 + rnd() * 60, x = 50 + Math.cos(ang) * rad / 2, y = 50 + Math.sin(ang) * rad / 2, r = .6 + rnd() * 2.2;
        return `radial-gradient(circle at ${x.toFixed(1)}% ${y.toFixed(1)}%,${a} ${r.toFixed(1)}%,transparent ${(r + .4).toFixed(1)}%)`;
      });
      return { bg: `${lit},${dots.join(',')},${c}` };
    }
    default:               // opaque colour
      return { bg: `${lit},radial-gradient(circle closest-side,${shade(c, .05)} 0 70%,${shade(c, -.14)} 99%,${shade(c, .25)} 100%)` };
  }
}
function paintVinyl(s) {
  const d = discFor(s), look = vinylLook(d);
  for (const el of [record, fly]) {
    if (!look) { delete el.dataset.finish; el.style.removeProperty('--vinyl'); continue; }
    el.dataset.finish = d.finish;
    el.style.setProperty('--vinyl', look.bg);
  }
}

// ---------- elements + geometry ----------
const stage = $('#stage'), fit = $('#fit'), arm = $('#arm'), record = $('#record'), wrap = $('#recordWrap');
const labelImg = $('#labelImg'), fly = $('#flyrec');
// Arm geometry per deck: pivot (deck units), arm length to the stylus, and the radius the stylus parks at.
// The Eighties and Modern arms are pictures on their own pivots.
// Pivot = centre of the round arm base, L = pivot to the front of
// the cartridge, both measured on the deck pictures with the arm picture registered on top (the old 80s L ran to the
// finger-lift tip, so its needle sat ~40 units inside the groove it was playing).
const GEOM = { _: { p: [860, 176], L: 520, rest: 440 }, s80: { p: [894.3, 306.6], L: 526.9, rest: 515 }, smod: { p: [906.8, 300], L: 535.9, rest: 500 },
  // Seventies: the black needle arm turns on its own pivot,
  // hidden under the gold overarm (which is fixed: .overarm); rest is where it lies under the overarm's fingers
  s70p: { p: [897.1, 140.8], L: 580.8, rest: 430 } };
const S70_PICTURE = () => document.documentElement.dataset.s70 === 'picture';
let D = 0, L = 520, BASE = 0, R_REST = 440;
function armGeom(skin) {
  const g = GEOM[skin === 's70' && S70_PICTURE() ? 's70p' : skin] || GEOM._, dx = 430 - g.p[0], dy = 496 - g.p[1];
  D = Math.hypot(dx, dy); L = g.L; BASE = Math.atan2(dy, dx) * 180 / Math.PI; R_REST = g.rest;
}
armGeom('_');
const armAngle = r => BASE - Math.acos(Math.max(-1, Math.min(1, (L * L + D * D - r * r) / (2 * L * D)))) * 180 / Math.PI;
const R_IN = 337, R_OUT = 150, R_LOCK = 132;
const drawArm = r => arm.style.transform = `rotate(${armAngle(r)}deg)`;
// armR = where the needle sits (radius). While tracking, frame() glides it towards the song
// position and never lets it go back out, so a song change or a slow load can't make it jump.
let armR = R_REST, armFloor = 0, armAim = 0, switching = false, skipLift = false;
const setArm = r => { armR = r; drawArm(r); };

// ---------- state ----------
let state = 'idle';          // idle | busy | playing | stopped
let side = 'A', startSide = 'A', played = new Set(), t = 0, trackIdx = -1, seq = 0, onPlatter = false;
const spin = record.animate([{ transform: 'rotate(0deg)' }, { transform: 'rotate(360deg)' }], { duration: 1800, iterations: Infinity });
spin.playbackRate = 0; let spinTarget = 0, spinRate = 0;

// ---------- audio: two elements so the next song is already buffered ----------
const players = [$('#a0'), $('#a1')];
let cur = 0, ctx = null, analyser = null, anL = null, anR = null, freq = null, timeL = null, timeR = null;
function audioGraph() {
  if (ctx) return;
  try {
    ctx = new (window.AudioContext || window.webkitAudioContext)();
    const mix = ctx.createGain();
    for (const a of players) ctx.createMediaElementSource(a).connect(mix);
    analyser = ctx.createAnalyser(); analyser.fftSize = 2048; analyser.smoothingTimeConstant = 0.72;
    const split = ctx.createChannelSplitter(2);
    anL = ctx.createAnalyser(); anR = ctx.createAnalyser(); anL.fftSize = anR.fftSize = 1024;
    mix.connect(analyser); mix.connect(split); split.connect(anL, 0); split.connect(anR, 1);
    mix.connect(ctx.destination);
    freq = new Uint8Array(analyser.frequencyBinCount); timeL = new Float32Array(anL.fftSize); timeR = new Float32Array(anR.fftSize);
  } catch (e) { console.warn('no Web Audio meters', e); ctx = null; }
}
const audioUrl = tr => `/api/audio/${REC.id}/${encodeURIComponent(tr.pos)}`;
function cueFile(i, which) {
  const tr = SIDES[side].tracks[i]; const a = players[which];
  if (!tr) { a.removeAttribute('src'); return; }
  if (!a.src.endsWith(audioUrl(tr)) || a.error) { a.src = audioUrl(tr); a.load(); }
}
let playSeq = 0, cueTimer = 0;
async function playTrack(i) {
  const S = SIDES[side]; const tr = S.tracks[i]; if (!tr) return endOfSide();
  const a = players[cur], my = ++playSeq;
  clearTimeout(cueTimer);
  // until this song really plays, the needle heads for its gap instead of reading the new
  // player's currentTime (0) against the old song, which threw it back to that song's start
  switching = true; armAim = tr.start;
  cueFile(i, cur);
  a.currentTime = 0;
  if (ctx && ctx.state === 'suspended') ctx.resume().catch(() => {});   // never await: it hangs without a user gesture
  try { await a.play(); }
  catch (e) {
    if (my !== playSeq) return;                  // a newer song change took over; it owns the deck now
    if (e.name === 'NotAllowedError') { switching = false; setKicker('The browser blocked playback: press Start'); console.warn(e); state = 'stopped'; buttons(); report(); return; }
    // AbortError etc.: something paused the player mid-start (the Android WebView does this when audio
    // focus bounces at a hand-off). That is not the listener pressing Stop, so try again; the stall
    // watchdog below catches anything this misses. Giving up here left the song playing on a deck that
    // thought it was stopped, so the side never moved on to the next song.
    console.warn('play() interrupted, retrying', e);
    await wait(400); if (my !== playSeq || state !== 'playing') return;
    try { await a.play(); } catch (e2) { console.warn('retry failed, the watchdog will nudge it', e2); }
  }
  if (my !== playSeq) return;
  switching = false;
  showTrack(i);
  // Buffer the next song once this one has settled (10 s in), not in the same moment: two downloads at
  // once made a song's first seconds skip on the TV, where a high-rate file is a big one. A song too
  // short to wait that long has its neighbour buffered sooner, or at once.
  const sd = side, other = 1 - cur;
  cueTimer = setTimeout(() => { if (my === playSeq && side === sd) cueFile(i + 1, other); },
    Math.max(0, Math.min(10, tr.len - 20)) * 1000);
}
// A deck that says it is playing but whose player sits paused at a song's very start (or ended) for 3 s
// is stuck in a hand-off: start it or move on. Mid-song pauses (headphones pulled on a phone) are left alone.
let stallSince = 0;
setInterval(() => {
  const a = players[cur];
  const stuck = state === 'playing' && !switching && !checking && a && a.getAttribute('src') && !a.error && a.paused && (a.ended || a.currentTime < 0.5);
  if (!stuck) { stallSince = 0; return; }
  if (!stallSince) { stallSince = performance.now(); return; }
  if (performance.now() - stallSince < 3000) return;
  stallSince = 0; console.warn('deck stalled between songs, nudging');
  if (a.ended) a.dispatchEvent(new Event('ended')); else a.play().catch(e => console.warn('nudge failed', e));
}, 1000);
players.forEach((a, k) => a.addEventListener('ended', () => {
  if (k !== cur || state !== 'playing') return;
  const S = SIDES[side];
  if (trackIdx + 1 >= S.tracks.length) { t = S.dur; endOfSide(); return; }
  cur = 1 - cur; playTrack(trackIdx + 1);
}));
// A song that will not load: the music server is asked whether it is still there (/api/server/check).
// It is: one bad file, so the side moves on. It is not: the needle comes up and the notice says so,
// rather than skipping down the whole side. Three bad songs in a row stop the record as well.
let checking = false, failsInRow = 0;
players.forEach(a => a.addEventListener('error', () => {
  if (state === 'playing' && a === players[cur]) songFailed();
}));
players.forEach(a => a.addEventListener('playing', () => { if (a === players[cur]) failsInRow = 0; }));
async function songFailed() {
  if (checking) return;
  checking = true;
  const my = playSeq;
  setKicker('This song would not load. Asking the music server');
  const t = await serverCheck();
  checking = false;
  if (my !== playSeq || state !== 'playing') return;    // the listener moved on meanwhile
  if (t) { await stop(); return troubleNotice(t, 'playing'); }
  if (++failsInRow >= 3) {
    failsInRow = 0; await stop();
    return showTrouble('These songs would not play', 'Three songs in a row would not load, so the record has stopped. The music server is answering, so the trouble is likely in the files themselves.',
      [['Record shelf', () => { closeTrouble(); openCrate(); }], ['Close', closeTrouble]]);
  }
  setKicker('This song would not load, moving on');
  setTimeout(() => { if (my === playSeq && state === 'playing') players[cur].dispatchEvent(new Event('ended')); }, 1500);
}
function stopAudio() { players.forEach(a => a.pause()); }

// ---------- drawing ----------
function setKicker(txt) { $('#kicker').textContent = txt; }
function buttons() {
  $('#btnStart').classList.toggle('lit', state === 'playing' || state === 'busy');
  $('#btnStop').classList.toggle('lit', state === 'stopped');
  $('#rkStart').classList.toggle('lit', state === 'playing' || state === 'busy');
  document.body.dataset.state = state;
  if (window.VinylTV && VinylTV.playing) VinylTV.playing(state === 'playing' || state === 'busy');   // the TV keeps its screen on for a record, not for an idle deck
  if (MS) MS.playbackState = state === 'playing' ? 'playing' : state === 'busy' ? MS.playbackState : 'paused';
}
// Lock screen / notification / headset keys (phone and desktop; the TV shell handles its own media keys)
const MS = !TV && 'mediaSession' in navigator ? navigator.mediaSession : null;
function mediaMeta(tr) {
  if (!MS || !REC) return;
  try {
    MS.metadata = new MediaMetadata({ title: tr ? tr.title : REC.title, artist: REC.artist, album: REC.title + (tr ? ' · ' + SIDE_NAME(side) : ''),
      artwork: REC.cover ? [{ src: new URL(REC.cover, location.href).href }] : [] });
  } catch (e) {}
}
if (MS) for (const [k, f] of [['play', () => start()], ['pause', () => stop()], ['stop', () => stop()], ['nexttrack', () => skip()]]) { try { MS.setActionHandler(k, f); } catch (e) {} }
function drawSide() {
  const S = SIDES[side];
  let svg = '';
  for (const tr of S.tracks.slice(1)) {
    const r = R_IN - (R_IN - R_OUT) * (tr.start / S.dur);
    svg += `<circle r="${r.toFixed(1)}" fill="none" stroke="#000" stroke-width="3.2" opacity=".85"/><circle r="${(r - 2.2).toFixed(1)}" fill="none" stroke="#fff" stroke-width=".8" opacity=".16"/>`;
  }
  svg += `<circle r="${R_OUT - 4}" fill="none" stroke="#000" stroke-width="3" opacity=".8"/><circle r="${R_LOCK}" fill="none" stroke="#fff" stroke-width=".8" opacity=".2"/>`;
  $('#gaps').innerHTML = svg;
  labelImg.src = LABELS[side]; paintVinyl(side); document.body.dataset.side = side;
  $('#dialSide').textContent = SIDE_NAME(side).toUpperCase();
  $('#stations').innerHTML = S.tracks.map((tr, i) =>
    `<div class="st" style="left:${(tr.start / S.dur * 100).toFixed(2)}%;width:${(tr.len / S.dur * 100).toFixed(2)}%"><i>${i + 1}</i><span>${esc(tr.title)}</span></div>`).join('');
  $('#tlHead').textContent = SIDE_NAME(side) + (S.gone.length ? ` · ${S.gone.length} not in the library` : '');
  $('#tlList').innerHTML = S.tracks.map(tr => `<li><span class="n">${esc(tr.title)}</span><span class="d">${fmt(tr.len)}</span><b class="bar"><i></i></b></li>`).join('')
    + S.gone.map(tr => `<li class="gone"><span class="n">${esc(tr.title)}</span><span class="d">—</span></li>`).join('');
  trackIdx = -1;
}
const CAP = { hifi: 6, sys: 6, mod: 7, s70: 6, s80: 6, smod: 7 };
function fitTitle() {
  const h = $('#title'); h.style.fontSize = '';
  let size = parseFloat(getComputedStyle(h).fontSize); const min = size * 0.4;
  const cs = getComputedStyle(h), wraps = cs.whiteSpace !== 'nowrap', maxH = parseFloat(cs.maxHeight) || 1e9;
  const over = () => wraps ? h.scrollHeight > maxH + 6 : h.scrollWidth > h.clientWidth + 1;
  while (over() && size > min) { size *= 0.96; h.style.fontSize = size + 'px'; }
}
function renderPlayers() {
  if (trackIdx < 0) return;
  const { list, onlyBacking } = playersFor(SIDES[side].tracks[trackIdx].pos);
  if (!list.length && !onlyBacking.length) return showBand();
  const items = list.map(p => [p.name, p.roles.join(', ').replace(/^./, c => c.toUpperCase())]);
  if (onlyBacking.length) items.push(['Backing vocals', onlyBacking.join(', ')]);
  const cap = CAP[(document.body.className.match(/skin-(\w+)/) || [])[1]] || 10;
  if (items.length > cap) { const extra = items.length - cap + 1; items.length = cap - 1; items.push([`and ${extra} more`, 'players on this song']); }
  $('#plHead').textContent = 'On this track';
  $('#playerList').innerHTML = items.map(([a, b], k) => `<li class="${a === 'Backing vocals' ? 'bv' : ''}" style="animation-delay:${k * 70}ms"><b>${esc(a)}</b><span>${esc(b)}</span></li>`).join('');
}
function showTrack(i) {
  trackIdx = i; domCache.clear();
  const S = SIDES[side], tr = S.tracks[i];
  setKicker(`${SIDE_NAME(side)} · Track ${i + 1} of ${S.tracks.length}`);
  const h = $('#title'); h.textContent = tr.title; h.classList.remove('in'); void h.offsetWidth; h.classList.add('in');
  fitTitle();
  const w = writersFor(tr.pos);
  $('#writers').textContent = w.length ? 'Written by ' + w.join(' · ') : (tr.artists && tr.artists.length ? tr.artists.join(' · ') : REC.artist);
  $('#tLen').textContent = ' / ' + fmt(tr.len);
  renderPlayers();
  document.querySelectorAll('#stations .st').forEach((e, k) => e.classList.toggle('on', k === i));
  document.querySelectorAll('#tlList li:not(.gone)').forEach((e, k) => { e.classList.toggle('on', k === i); e.classList.toggle('done', k < i); });
  const note = trackNote(tr); if (note) showFact(note[0], note[1], note[2], true);
  mediaMeta(tr); report();
}
function trackNote(tr) {
  if (SONG_FACTS[tr.pos]) return [tr.title, SONG_FACTS[tr.pos], 'Wikipedia'];   // what the article says about this song
  if (tr.dur && Math.abs(tr.len - tr.dur) > 25) return ['A different take', [`This copy runs ${fmt(tr.len)}. The LP lists ${fmt(tr.dur)}, so it is another version or edit.`], 'MusicBrainz + your library'];
  if (tr.artists && tr.artists.length && tr.artists.join() !== REC.artist) return ['Performed by', [tr.artists.join(', ')], tr.artists_from];
  return null;
}
function showBand() {
  const n = new Map();
  for (const c of CREDITS) {
    if (NOT_PLAYING.test(c.raw) || /Backing Vocals/i.test(c.raw)) continue;
    const e = n.get(c.name) || { name: c.name, on: new Set(), roles: [] }; c.on.forEach(p => e.on.add(p));
    for (const r of c.raw.split(',').map(x => x.trim()).filter(Boolean)) { const rr = role(r); if (!e.roles.includes(rr)) e.roles.push(rr); }
    n.set(c.name, e);
  }
  const top = [...n.values()].sort((a, b) => b.on.size - a.on.size).slice(0, 6);
  $('#plHead').textContent = top.length ? 'The band' : 'On the record';
  const items = top.length ? top.map(p => [p.name, p.roles.sort((a, b) => rank([a]) - rank([b])).slice(0, 2).join(', ')])
    : [[REC.artist, [REC.pressing.label, REC.original_year].filter(Boolean).join(' · ')]];
  $('#playerList').innerHTML = items.map(([a, b], k) => `<li style="animation-delay:${k * 70}ms"><b>${esc(a)}</b><span>${esc(b)}</span></li>`).join('');
}

// ---------- facts + artwork rotation ----------
let factI = 0, factHold = 0;
function showFact(head, lines, src, isTrack) {
  const b = $('#factBody');
  b.classList.remove('in'); void b.offsetWidth;
  b.innerHTML = `<h4>${isTrack ? '<em>This song</em> ' : ''}${esc(head)}</h4>` + lines.map(l => `<p>${esc(l)}</p>`).join('');
  $('#factSrc').textContent = 'Source: ' + src;
  b.classList.add('in');
  factHold = performance.now() + (isTrack ? 13000 : 11000);
}
function nextFact() { if (!FACTS.length) { factHold = performance.now() + 60000; return; } const f = FACTS[factI++ % FACTS.length]; showFact(f.head, f.lines, f.src, false); }
const PANS = [['50% 0%', '50% 100%'], ['50% 100%', '50% 0%'], ['0% 50%', '100% 50%'], ['20% 0%', '60% 100%'], ['100% 0%', '80% 100%']];
let slideI = 0, slideAt = 0;
function showSlide(i) {
  if (!SLIDES.length) return;
  const s = SLIDES[i % SLIDES.length], pan = PANS[i % PANS.length];
  const f = $('#artFrame');
  const img = document.createElement('img');
  img.src = s.src; img.alt = s.cap;
  img.style.setProperty('--from', pan[0]); img.style.setProperty('--to', pan[1]);
  // the same pan as transforms (TV mode animates these: object-position repaints every frame)
  const shift = p => p.split(' ').map(s => ((50 - parseFloat(s)) / 50 * 3.5).toFixed(2) + '%');
  const [fx, fy] = shift(pan[0]), [tx, ty] = shift(pan[1]);
  img.style.setProperty('--fx', fx); img.style.setProperty('--fy', fy); img.style.setProperty('--tx', tx); img.style.setProperty('--ty', ty);
  img.onerror = () => { SLIDES = SLIDES.filter(x => x !== s); img.remove(); slideAt = 0; };
  f.appendChild(img);
  requestAnimationFrame(() => img.classList.add('in'));
  const old = [...f.querySelectorAll('img')].slice(0, -1);
  setTimeout(() => old.forEach(o => o.remove()), 1800);
  $('#artCap').textContent = s.cap;
  slideAt = performance.now() + (SLIDES.length > 1 ? 11000 : 1e9);
}

// ---------- sequences ----------
async function cueAndPlay(my) {
  spinTarget = 1; setKicker('Platter up to speed'); sfx('motor');
  audioGraph();
  cueFile(0, cur);                               // start buffering while the arm moves
  await wait(1300); if (my !== seq) return;
  arm.classList.add('lifted'); setKicker('Cueing the arm'); sfx('lift');
  await wait(350); if (my !== seq) return;
  setArm(R_IN + 6); sfx('travel');
  await wait(1700); if (my !== seq) return;
  arm.classList.remove('lifted'); setKicker('Needle down'); sfx('drop', .35);   // lands as the arm finishes lowering
  await wait(900); if (my !== seq) return;
  // the needle sits in the lead-in groove; frame() glides it in to the first song from there
  t = 0; armFloor = 0; trackIdx = -1; switching = false; skipLift = false;
  state = 'playing'; arm.classList.add('tracking'); buttons();
  await playTrack(0);
}
async function armHome(my) {
  arm.classList.remove('tracking'); arm.classList.add('lifted'); sfx('up');
  await wait(450); if (my !== seq) return false;
  setArm(R_REST); sfx('travel');
  await wait(1700); if (my !== seq) return false;
  arm.classList.remove('lifted'); sfx('rest', .3);
  return true;
}
function flyRecord(toPlatter) {
  const k = stage.getBoundingClientRect().width / 1920, s0 = stage.getBoundingClientRect();
  const rel = el => { const r = el.getBoundingClientRect(); return { x: (r.left + r.width / 2 - s0.left) / k, y: (r.top + r.height / 2 - s0.top) / k, w: r.width / k }; };
  const b = rel(wrap), a = rel($('#peek'));
  const A = `translate(${a.x}px,${a.y}px) scale(${a.w / 700})`, B = `translate(${b.x}px,${b.y}px) scale(${b.w / 700})`;
  const mid = `translate(${(a.x + b.x) / 2}px,${Math.min(a.y, b.y) - 70}px) scale(${(a.w + b.w) / 1400 * 1.1}) rotate(${toPlatter ? 140 : -140}deg)`;
  fly.querySelector('img').src = LABELS[side]; paintVinyl(side);
  fly.style.display = 'block';
  const an = fly.animate(toPlatter ? [{ transform: A, opacity: 0 }, { transform: mid, opacity: 1 }, { transform: B + ' rotate(300deg)', opacity: 1 }] : [{ transform: B, opacity: 1 }, { transform: mid, opacity: 1 }, { transform: A + ' rotate(-300deg)', opacity: 0 }],
    { duration: 2200, easing: 'cubic-bezier(.5,.05,.3,1)', fill: 'forwards' });
  return an.finished.then(() => { fly.style.display = 'none'; an.cancel(); });
}
// Out of the sleeve and onto the platter, needle still up. Shared by start() and load().
let loading = false, startAfterLoad = false;
async function putOnPlatter(my) {
  side = startSide; played = new Set(); drawSide();
  setKicker('Out of the sleeve'); sfx('sleeve');
  document.body.classList.add('out');
  await flyRecord(true); if (my !== seq) return false;
  onPlatter = true; document.body.classList.add('loaded'); sfx('recOn');
  return true;
}
// Lay the record on the platter and wait for Start (a TV shelf pick). State stays 'idle' during the
// flight so Start/Flip still read right; Start pressed mid-flight drops the needle once it lands.
async function load() {
  if (onPlatter || loading || state !== 'idle' || !SIDE_KEYS.length) return;
  const my = ++seq; loading = true; startAfterLoad = false;
  const ok = await putOnPlatter(my);
  loading = false; if (!ok) return;
  state = 'stopped'; buttons(); readyText(); report();
  if (startAfterLoad) start();
}
function readyText() {
  setKicker(`On the platter · ${SIDE_NAME(side)}`);
  $('#writers').textContent = SIDE_KEYS.length > 1 ? 'Flip to choose a side · Start drops the needle' : 'Start drops the needle';
}
async function start() {
  if (loading) { startAfterLoad = true; return; }
  if (state === 'playing' || state === 'busy' || !SIDE_KEYS.length) return;
  audioGraph();                                  // must happen inside the click for autoplay rules
  const my = ++seq; state = 'busy'; buttons();
  if (!onPlatter && !(await putOnPlatter(my))) return;
  await cueAndPlay(my);
}
async function stop() {
  if (loading) { startAfterLoad = false; return; }
  if (state === 'idle' || state === 'stopped') return;
  const my = ++seq; state = 'busy'; buttons(); setKicker('Lifting the needle');
  stopAudio();
  if (!(await armHome(my))) return;
  spinTarget = 0; sfx('off'); state = 'stopped'; buttons(); setKicker(`Stopped · ${SIDE_NAME(side)}`); report();
}
async function flipTo(next, my) {
  setKicker('Flipping the record'); sfx('recOff');
  await wrap.animate([{ transform: 'perspective(1400px) translateY(0) scale(1) rotateY(0)' }, { transform: 'perspective(1400px) translateY(-60px) scale(1.12) rotateY(90deg)' }], { duration: 700, easing: 'ease-in', fill: 'forwards' }).finished;
  side = next; drawSide();
  await wrap.animate([{ transform: 'perspective(1400px) translateY(-60px) scale(1.12) rotateY(-90deg)' }, { transform: 'perspective(1400px) translateY(0) scale(1) rotateY(0)' }], { duration: 800, easing: 'ease-out', fill: 'forwards' }).finished;
  wrap.getAnimations().forEach(a => a.cancel()); sfx('recOn');
  return my === seq;
}
const nextSideKey = from => SIDE_KEYS[(SIDE_KEYS.indexOf(from) + 1) % SIDE_KEYS.length];
async function flip() {
  if (loading || state === 'busy' || SIDE_KEYS.length < 2) return;
  const other = nextSideKey(onPlatter ? side : startSide);
  if (!onPlatter) { startSide = other; setKicker(`Ready · will start on ${SIDE_NAME(other)}`); $('#peek img').src = LABELS[other]; return; }
  const my = ++seq, was = state; state = 'busy'; buttons(); stopAudio();
  if (was === 'playing') { setKicker('Lifting the needle'); if (!(await armHome(my))) return; }
  if (was === 'playing') sfx('off');
  spinTarget = 0; await wait(was === 'playing' ? 900 : 200); if (my !== seq) return;
  if (!(await flipTo(other, my))) return;
  // a playing record carries on with the new side; one sitting still stays still until Start
  if (was === 'playing') { await cueAndPlay(my); return; }
  state = 'stopped'; buttons(); readyText(); report();
}
function runoutFor(s) {
  const ro = (REC.runout || []).filter(r => !/label/i.test(r.desc || ''));
  if (!ro.length) return null;
  const k = SIDE_KEYS.indexOf(s);
  const mine = ro.filter(r => new RegExp(`(^|[^a-z])${s}([^a-z]|$)|side\\s*${k + 1}\\b`, 'i').test(r.desc || ''));
  const pick = mine[0] || (ro.length === SIDE_KEYS.length ? ro[k] : null);
  return pick ? pick.value.replace(/\s+/g, ' ').trim() : null;
}
async function endOfSide() {
  const my = ++seq; state = 'busy'; buttons();
  played.add(side);
  arm.classList.remove('tracking'); setArm(R_LOCK); sfx('lock', .5);
  setKicker('Run-out groove');
  const etch = runoutFor(side), h = $('#title');
  if (etch) { h.textContent = etch; h.classList.add('etch'); fitTitle(); $('#writers').textContent = 'Etched in the dead wax of your pressing'; }
  else { $('#writers').textContent = `End of ${SIDE_NAME(side).toLowerCase()}`; }
  showBand();
  // the run-out groove ticks round a couple more times, then the auto-return trips
  for (const ms of [1800, 1800, 600]) { await wait(ms); if (my !== seq) { h.classList.remove('etch'); return; } if (ms > 1000) sfx('lock'); }
  h.classList.remove('etch'); sfx('ret');
  await wait(350); if (my !== seq) return;
  if (!(await armHome(my))) return;
  const next = SIDE_KEYS.map((_, i) => SIDE_KEYS[(SIDE_KEYS.indexOf(side) + 1 + i) % SIDE_KEYS.length]).find(s => !played.has(s));
  spinTarget = 0; sfx('off'); await wait(1000); if (my !== seq) return;
  if (next) { if (!(await flipTo(next, my))) return; await cueAndPlay(my); return; }
  setKicker('Back in the sleeve'); $('#title').textContent = REC.title; fitTitle();
  $('#writers').textContent = SIDE_KEYS.length > 1 ? 'Every side played' : 'Side played';
  onPlatter = false; document.body.classList.remove('loaded'); sfx('recOff');
  await flyRecord(false); sfx('sleeve'); document.body.classList.remove('out');
  state = 'idle'; startSide = SIDE_KEYS[0]; side = SIDE_KEYS[0]; $('#peek img').src = LABELS[side]; buttons(); idleText(); report();
}
async function skip() {                          // lift the needle and drop it on the next song
  if (state !== 'playing') return;
  const S = SIDES[side];
  if (trackIdx + 1 >= S.tracks.length) { stopAudio(); t = S.dur; skipLift = false; arm.classList.remove('lifted'); endOfSide(); return; }
  // lift the needle, carry it to the next gap, and drop it there once it arrives (frame())
  if (!skipLift) { skipLift = true; arm.classList.add('lifted'); sfx('up'); }
  players[cur].pause(); cur = 1 - cur; await playTrack(trackIdx + 1);
}

// ---------- meters: real levels from the audio ----------
const spec = $('#spectrum'); for (let i = 0; i < 26; i++) spec.appendChild(document.createElement('i'));
const bars = [...spec.children], bandV = bars.map(() => 0);
let vu = [0, 0];
const rms = buf => { let s = 0; for (let i = 0; i < buf.length; i++) s += buf[i] * buf[i]; return Math.sqrt(s / buf.length); };
function meters(dt) {
  const live = state === 'playing' && analyser && !players[cur].paused;
  if (live) { analyser.getByteFrequencyData(freq); anL.getFloatTimeDomainData(timeL); anR.getFloatTimeDomainData(timeR); }
  for (let c = 0; c < 2; c++) {
    const target = live ? Math.min(1, rms(c ? timeR : timeL) * 2.6) : 0;
    vu[c] += (target - vu[c]) * Math.min(1, dt * (target > vu[c] ? 14 : 5));
    (c ? $('#vuR') : $('#vuL')).style.setProperty('--v', vu[c].toFixed(3));
  }
  const nyq = ctx ? ctx.sampleRate / 2 : 22050, n = freq ? freq.length : 1;
  for (let i = 0; i < bars.length; i++) {
    let target = 0;
    if (live) {               // log-spaced bands, 40 Hz to 16 kHz
      const f0 = 40 * Math.pow(400, i / bars.length), f1 = 40 * Math.pow(400, (i + 1) / bars.length);
      const b0 = Math.floor(f0 / nyq * n), b1 = Math.max(b0 + 1, Math.ceil(f1 / nyq * n));
      let m = 0; for (let b = b0; b < b1 && b < n; b++) m = Math.max(m, freq[b]);
      target = Math.pow(m / 255, 1.6);
    }
    bandV[i] += (target - bandV[i]) * Math.min(1, dt * (target > bandV[i] ? 22 : 6));
    bars[i].style.setProperty('--v', bandV[i].toFixed(3));
  }
}

// ---------- main loop ----------
const domCache = new Map();
function setText(sel, v) { if (domCache.get(sel) !== v) { domCache.set(sel, v); $(sel).textContent = v; } }
function setVar(sel, name, v) { const k = sel + name; if (domCache.get(k) !== v) { domCache.set(k, v); $(sel).style.setProperty(name, v); } }
function setStyle(el, prop, v) { if (el && el.style[prop] !== v) el.style[prop] = v; }
let last = performance.now();
function frame(now) {
  const gap = now - last, dt = Math.min(0.1, gap / 1000); last = now;
  spinRate += (spinTarget - spinRate) * Math.min(1, dt * 1.6);
  spin.playbackRate = spinRate < 0.004 ? 0 : spinRate;
  if (state === 'playing' && arm.classList.contains('tracking') && SIDES[side]) {
    const S = SIDES[side];
    // where the needle should be: each song's own progress (against the file's real length, so
    // it reaches the gap drawn on the record just as the song ends), held while the next loads
    let at = armAim;
    if (trackIdx >= 0 && !switching) {
      const tr = S.tracks[trackIdx], a = players[cur];
      const len = isFinite(a.duration) && a.duration > 0 ? a.duration : tr.len;
      at = tr.start + tr.len * Math.min(1, (a.currentTime || 0) / len);
    }
    armFloor = Math.max(armFloor, at);           // a needle only ever travels inwards
    t = armFloor;
    const goal = R_IN - (R_IN - R_OUT) * Math.min(1, t / S.dur);
    const cap = (skipLift ? 40 : 5) * dt;        // glide (lead-in ~1.5 s), never snap
    // back from a hidden tab or a locked phone (no frames ran): nobody saw the needle, so put it where it is
    if (gap > 1000 && !skipLift) armR = goal;
    else armR += Math.max(-cap, Math.min(cap, (goal - armR) * Math.min(1, dt * 3)));
    drawArm(armR + (skipLift ? 0 : Math.sin(now / 290) * 0.8));
    if (skipLift && !switching && Math.abs(goal - armR) < 0.6) { skipLift = false; arm.classList.remove('lifted'); sfx('drop'); }
  }
  if (state === 'playing' && trackIdx >= 0 && !switching) {
    const S = SIDES[side], tr = S.tracks[trackIdx], a = players[cur];
    const within = Math.min(isFinite(a.duration) && a.duration > 0 ? a.duration : tr.len, a.currentTime || 0);
    const p = Math.max(0, Math.min(1, (R_IN - armR) / (R_IN - R_OUT)));   // the dial follows the needle
    // write the DOM only when a value changes: identical writes still cost a layout and repaint
    // per frame, which the TV's GPU feels (measured ~50 fps instead of 60 on the LED deck)
    setText('#tElapsed', fmt(within));
    setText('#tLeft', `${fmt(S.dur - t)} left on ${SIDE_NAME(side).toLowerCase()}`);
    setVar('#dial', '--p', p.toFixed(4));
    const li = document.querySelectorAll('#tlList li:not(.gone)')[trackIdx]; if (li) setStyle(li.querySelector('.bar i'), 'width', (within / tr.len * 100).toFixed(1) + '%');
  }
  meters(dt);
  if (now > factHold) nextFact();
  if (now > slideAt && SLIDES.length) showSlide(++slideI);
  requestAnimationFrame(frame);
}

// SolidState stands alone: there is no shared now-playing hub to report to and no remote commands.
// The deck's sequences still call report() at each change of state, so it stays as a no-op.
function report() {}

// ---------- trouble: one notice over the deck ----------
// What the in-app service says went wrong ({kind, detail}: see Trouble.kt) on a card over the deck, with up
// to two buttons. Everything here hangs off the HTTP answers, so each case can be tried from a browser console.
const TROUBLE_HEAD = { unreachable: 'No answer from the music server', signedout: 'The music server turned down the sign-in',
  gone: 'No longer on the music server', other: 'The music server had a problem' };
const TROUBLE_SAY = {
  unreachable: 'The music server is not answering. Check that it is switched on and that the TV is on the same network.',
  signedout: 'The music server no longer accepts this sign-in. Sign in again from Settings.',
  gone: 'The music server no longer has this album.',
  other: 'The music server could not be asked just now. Try again in a moment.',
};
// An answer that was not ok, as {kind, detail}. No answer at all means the in-app service itself did not answer.
async function said(res) {
  if (!res) return { kind: 'other', detail: 'SolidState did not answer. Try again in a moment.' };
  let j = {};
  try { j = await res.json(); } catch (e) {}
  const st = res.status;
  const kind = TROUBLE_SAY[j.kind] ? j.kind : st === 404 ? 'gone' : st === 401 || st === 403 ? 'signedout' : st === 502 || st === 503 || st === 504 ? 'unreachable' : 'other';
  return { kind, detail: TROUBLE_SAY[j.kind] && j.detail ? String(j.detail) : TROUBLE_SAY[kind] };
}
// Is the music server there? Null when it is, else what is wrong.
async function serverCheck() {
  let r = null;
  try { r = await fetch('/api/server/check', { cache: 'no-store' }); } catch (e) {}
  return r && r.ok ? null : said(r);
}
let troubleFrom = null, troubleOnBack = null;
const troubleOpen = () => !$('#trouble').hidden;
// buttons: up to two [label, action]; onBack runs when Back (TV) or Esc closes the notice instead of a button.
function showTrouble(head, text, buttons, onBack) {
  if (!troubleOpen()) troubleFrom = document.activeElement;
  $('#trouble').dataset.who = '';                 // update.js marks its own notices, to know when another took the card
  $('#troubleHead').textContent = head; $('#troubleText').textContent = text;
  const row = $('#troubleRow'); row.innerHTML = '';
  for (const [label, fn] of buttons) {
    const b = document.createElement('button'); b.type = 'button'; b.textContent = label; b.onclick = () => fn(); row.appendChild(b);
  }
  troubleOnBack = onBack || null;
  $('#trouble').hidden = false;
  document.documentElement.classList.add('trouble-open');
  const first = row.querySelector('button'); if (first) first.focus({ preventScroll: true });
  document.dispatchEvent(new Event('troubleopen'));
}
function hideTrouble() {
  if (!troubleOpen()) return;
  $('#trouble').hidden = true;
  document.documentElement.classList.remove('trouble-open');
  troubleOnBack = null;
  const from = troubleFrom; troubleFrom = null;
  if (from && from.isConnected && from !== document.body && from.focus) from.focus({ preventScroll: true });
  else if ($('#trouble').contains(document.activeElement)) document.activeElement.blur();
}
// Back or Esc: the notice goes, and what it was in front of carries on (at the start: the record shelf)
function closeTrouble() { const then = troubleOnBack; hideTrouble(); if (then) then(); }
// where: 'start' (the record did not load when the page opened) or 'playing' (the needle is up by now)
function troubleNotice(t, where) {
  const head = TROUBLE_HEAD[t.kind] || TROUBLE_HEAD.other;
  const shelf = ['Record shelf', () => { hideTrouble(); openCrate(); }];
  const settings = ['Settings', () => { hideTrouble(); openSettings(where === 'start' ? () => openCrate() : null); }];
  const second = t.kind === 'signedout' ? settings : shelf;
  if (where === 'start') return showTrouble(head, t.detail, [['Try again', () => { hideTrouble(); boot(); }], second], () => openCrate());
  // Try again only asks; the record waits for Start, so nothing plays by surprise
  showTrouble(head, t.detail, [['Try again', async () => {
    $('#troubleText').textContent = 'Asking the music server again…';
    const again = await serverCheck();
    if (!troubleOpen()) return;
    if (!again) { hideTrouble(); setKicker('The music server is answering again · Start to play'); return; }
    $('#troubleHead').textContent = TROUBLE_HEAD[again.kind] || TROUBLE_HEAD.other; $('#troubleText').textContent = again.detail;
  }], second]);
}

// ---------- the record shelf ----------
// SHELF_STATE is /api/health: the album count, whether the list is being filled, and whether the last refresh
// worked. SHELF_TROUBLE is set when there is no list on the TV at all and the music server did not give one.
let SHELF = [], SHELF_V = null, SHELF_STATE = {}, SHELF_TROUBLE = null, shelfSay = '', shelfAsking = false;
// The shelf comes from the list kept on the TV, which is refreshed from the music server in the
// background: ask again whenever that list has changed since this page last read it.
async function loadShelf() {
  try { SHELF_STATE = (await (await fetch('/api/health')).json()) || {}; } catch (e) { SHELF_STATE = {}; }
  const v = SHELF_STATE.shelf ?? null;
  if (SHELF.length && v === SHELF_V && !SHELF_TROUBLE) return;
  // filling for the very first time: the shelf shows that, rather than waiting for the whole list
  if (SHELF_STATE.syncing && !SHELF_STATE.albums && !SHELF.length) return;
  let r = null;
  try { r = await fetch('/api/records'); } catch (e) {}
  if (r && r.ok) { SHELF = await r.json(); SHELF_V = v; SHELF_TROUBLE = null; }
  else SHELF_TROUBLE = await said(r);
}
// How much goes on the shelf at once matters on a TV: thousands of albums must open and scroll as quickly as a
// hundred. So the order is worked out once per list, and the TV draws only the rows round the focus (shelfRows).
const shelfKey = r => (r.artist.replace(/^the\s+/i, '') + ' ' + (r.year || '') + ' ' + r.title).toLowerCase();
// The shelf's order, chosen with Sort on its top row and kept on this device: by artist (the default),
// by album title, or by year either way. "The" is passed over, as on the spines; records with no year go last.
const SHELF_SORTS = { artist: 'Artist', album: 'Album', old: 'Oldest', new: 'Newest' };
let shelfSort = (() => { try { return SHELF_SORTS[localStorage.vinylShelfSort] ? localStorage.vinylShelfSort : 'artist'; } catch (e) { return 'artist'; } })();
const bareTitle = r => String(r.title || '').replace(/^the\s+/i, '').toLowerCase();
const collate = new Intl.Collator().compare;
let SORTED = { of: null, by: '', list: [] };
function shelfSorted() {
  if (SORTED.of === SHELF && SORTED.by === shelfSort) return SORTED.list;
  const byYear = shelfSort === 'old' || shelfSort === 'new';
  const keyed = SHELF.map(r => ({ r, key: shelfKey(r), title: shelfSort === 'album' ? bareTitle(r) : '', year: byYear ? parseInt(r.year, 10) || 0 : 0 }));
  keyed.sort((a, b) => {
    if (a.r.playable !== b.r.playable) return b.r.playable - a.r.playable;
    if (a.year !== b.year) return !a.year ? 1 : !b.year ? -1 : shelfSort === 'old' ? a.year - b.year : b.year - a.year;
    return (a.title !== b.title && collate(a.title, b.title)) || collate(a.key, b.key);
  });
  SORTED = { of: SHELF, by: shelfSort, list: keyed.map(k => k.r) };
  return SORTED.list;
}
// Where a record stands in that order, as the jump strip names it (tv.js): its letter, or its decade by year.
const PLAIN_LETTER = { 'Æ': 'A', 'Ø': 'O', 'Œ': 'O', 'Ł': 'L', 'Đ': 'D', 'Ð': 'D', 'Þ': 'T', 'ẞ': 'S' };
function shelfMark(r) {
  if (shelfSort === 'old' || shelfSort === 'new') { const y = parseInt(r.year, 10) || 0; return y ? Math.floor(y / 10) * 10 + 's' : 'No year'; }
  const first = String.fromCodePoint((shelfSort === 'album' ? bareTitle(r) : shelfKey(r)).normalize('NFD').codePointAt(0) || 35).toUpperCase();
  const c = PLAIN_LETTER[first] || first;
  return /^[A-Z]$/.test(c) ? c : /\p{L}/u.test(c) ? '…' : '#';      // … is every other alphabet, after Z
}
const sortOpen = () => !$('#crateSortMenu').hidden;
function showSortChoice() {
  $('#crateSort').textContent = 'Sort · ' + SHELF_SORTS[shelfSort];
  $('#crateSortMenu').querySelectorAll('[data-sort]').forEach(b => { b.classList.toggle('on', b.dataset.sort === shelfSort); b.setAttribute('aria-checked', b.dataset.sort === shelfSort); });
}
function openSort() {
  $('#crateSortMenu').hidden = false; $('#crateSort').setAttribute('aria-expanded', 'true');
  ($('#crateSortMenu').querySelector('.on') || $('#crateSortMenu').querySelector('button')).focus({ preventScroll: true });
}
function closeSort(refocus) {
  if (!sortOpen()) return;
  $('#crateSortMenu').hidden = true; $('#crateSort').setAttribute('aria-expanded', 'false');
  if (refocus) $('#crateSort').focus({ preventScroll: true });
}
// A new order: the shelf is drawn again from its top, and the focus stays on Sort (Down for the records)
function setSort(s) {
  if (!SHELF_SORTS[s]) return;
  shelfSort = s; try { localStorage.vinylShelfSort = s; } catch (e) {}
  showSortChoice(); closeSort(true);
  drawCrate($('#crateFind').value); $('#crateGrid').scrollTop = 0;
}
$('#crateSort').onclick = () => sortOpen() ? closeSort(true) : openSort();
$('#crateSortMenu').addEventListener('click', e => { const b = e.target.closest('[data-sort]'); if (b) setSort(b.dataset.sort); });
document.addEventListener('click', e => { if (sortOpen() && !e.target.closest('.crate-sort')) closeSort(false); });
showSortChoice();
function shelfMatch(q) {
  const words = (q || '').toLowerCase().replace(/[^a-z0-9 ]+/g, ' ').split(/\s+/).filter(Boolean);
  if (!words.length) return shelfSorted();
  const hay = r => r.hay ??= (r.artist + ' ' + r.title).toLowerCase().replace(/[^a-z0-9 ]+/g, ' ');
  return shelfSorted().filter(r => words.every(w => hay(r).includes(w)));
}
let shelfNote = '';
const crateNote = txt => { $('#crateCount').textContent = txt; };
const isNow = r => REC && String(r.id) === String(REC.id);
function tile(r, i) {
  const sub = [r.artist, r.year].filter(Boolean).join(' · ');
  return `<div class="rec ${r.playable ? '' : 'off'} ${isNow(r) ? 'now' : ''}" tabindex="0" data-i="${i}" data-id="${esc(r.id)}" data-ok="${r.playable ? 1 : ''}" data-cover="${esc(r.cover || '')}">
    <img loading="lazy" src="${r.playable && r.cover ? r.cover : ''}" alt=""><b>${esc(r.title)}</b><span>${esc(sub)}</span></div>`;
}
let BY_ID = { of: null, map: null };
function crateInfo(id) {
  if (BY_ID.of !== SHELF) BY_ID = { of: SHELF, map: new Map(SHELF.map(r => [String(r.id), r])) };
  return BY_ID.map.get(String(id));
}
// VIEW is what is on the shelf now, in order; a sleeve's data-i is its place in it. On the TV only the rows from
// ROWS.from up to ROWS.to are in the page, with an empty block above and below standing in for the rest, so the
// scroll position means the same as if every row were there. A desktop browser gets them all.
const SHELF_COLS = 6;                                  // the TV grid's columns (tv.css .crate-grid)
let VIEW = [], ROWS = { from: 0, to: 0, step: 0, gap: 0 };
const shelfRowCount = () => Math.ceil(VIEW.length / SHELF_COLS);
const shelfHtml = (from, to) => VIEW.slice(from * SHELF_COLS, to * SHELF_COLS).map((r, k) => tile(r, from * SHELF_COLS + k)).join('');
function shelfGaps() {
  const grid = $('#crateGrid'), gaps = grid.querySelectorAll('.crate-gap'), one = grid.querySelector('.rec');
  if (gaps.length !== 2 || !one) return;
  const size = () => [ROWS.from, shelfRowCount() - ROWS.to].forEach((n, k) => { gaps[k].hidden = !n; gaps[k].style.height = Math.max(0, n * ROWS.step - ROWS.gap) + 'px'; });
  size();                                              // before measuring: a shelf too short for a moment loses its scroll position
  const was = ROWS.step;
  ROWS.gap = parseFloat(getComputedStyle(grid).rowGap) || 0;
  ROWS.step = (parseFloat(getComputedStyle(one).height) || 0) + ROWS.gap;   // the laid-out height: the focused sleeve is drawn larger
  if (ROWS.step !== was) size();
}
function shelfDraw(from, to) {
  ROWS.from = from; ROWS.to = to;
  $('#crateGrid').innerHTML = '<div class="crate-gap" hidden></div>' + shelfHtml(from, to) + '<div class="crate-gap" hidden></div>';
  shelfGaps();
}
// Have the rows on screen in the page, and row `want` with everything between (the scroll may still be gliding
// towards it), or only the rows round `want` when it is far off: then the scroll jumps there.
function shelfRows(want) {
  const n = shelfRowCount(), grid = $('#crateGrid');
  if (!TV || !n || (!ROWS.from && ROWS.to >= n)) return;
  if (!ROWS.step || ROWS.step <= ROWS.gap) shelfGaps();
  if (!ROWS.step) return;
  let lo = Math.floor(grid.scrollTop / ROWS.step), hi = Math.floor((grid.scrollTop + grid.clientHeight) / ROWS.step);
  if (want !== undefined) {
    if (want < lo - 30 || want > hi + 30) lo = hi = want;
    else { lo = Math.min(lo, want); hi = Math.max(hi, want); }
  }
  if (Math.max(0, lo - 3) >= ROWS.from && Math.min(n, hi + 4) <= ROWS.to) return;
  const from = Math.max(0, Math.min(n - 1, lo) - 8), to = Math.min(n, hi + 9);
  if (from >= ROWS.to || to <= ROWS.from) { shelfDraw(from, to); return; }
  const [top, bottom] = grid.querySelectorAll('.crate-gap');
  // take away the rows that fell out of range, then add the new ones at either end: a sleeve that stays is not touched
  for (let k = (from - ROWS.from) * SHELF_COLS; k > 0; k--) top.nextElementSibling.remove();
  for (let k = VIEW.slice(to * SHELF_COLS, ROWS.to * SHELF_COLS).length; k > 0; k--) bottom.previousElementSibling.remove();
  if (from < ROWS.from) top.insertAdjacentHTML('afterend', shelfHtml(from, ROWS.from));
  if (to > ROWS.to) bottom.insertAdjacentHTML('beforebegin', shelfHtml(ROWS.to, to));
  ROWS.from = from; ROWS.to = to;
  shelfGaps();
}
/** The sleeve at a place on the shelf, put into the page first if need be. */
function shelfTile(i) {
  if (!(i >= 0 && i < VIEW.length)) return null;
  shelfRows(Math.floor(i / SHELF_COLS));
  return $(`#crateGrid .rec[data-i="${i}"]`);
}
if (TV) {
  let due = 0;
  $('#crateGrid').addEventListener('scroll', () => { due ||= requestAnimationFrame(() => { due = 0; shelfRows(); }); }, { passive: true });
  addEventListener('resize', () => { if (!$('#crate').hidden) { shelfGaps(); shelfRows(); } });
}
// Nothing on the shelf: say why, and what to do about it, where the records would be.
function shelfEmpty() {
  const st = SHELF_STATE, t = SHELF_TROUBLE;
  const who = st.server && !/^your /i.test(st.server) ? st.server : '';
  const btn = (act, label) => `<button type="button" data-shelf="${act}">${esc(label)}</button>`;
  const card = (head, text, btns) => `<div class="crate-empty"><h3>${esc(head)}</h3><p>${esc(text)}</p>${btns ? `<div class="crate-empty-row">${btns}</div>` : ''}</div>`;
  if (shelfAsking) return card('Checking for new albums…', `Asking ${who || 'your music server'} for its album list.`, '');
  if (st.syncing) return card('Filling the shelf…', `Reading the album list from ${who || 'your music server'}. The records appear here as soon as it is done.`, '');
  if (t) return card(TROUBLE_HEAD[t.kind] || TROUBLE_HEAD.other, t.detail + ' The shelf fills once it answers.',
    btn('retry', 'Try again') + btn('settings', 'Settings'));
  return card('No albums yet', `SolidState shows the albums in ${who ? who + '’s' : 'your music server’s'} music library. Add music there, then press Check for new albums.`,
    btn('refresh', 'Check for new albums') + btn('settings', 'Settings'));
}
function drawCrate(q, only) {
  const empty = !only && !String(q || '').trim() && !SHELF.length;
  const picked = only && new Set(only), list = picked ? shelfSorted().filter(r => picked.has(r)) : shelfMatch(q);
  // "Not on your shelf" only when a search really found nothing
  shelfNote = list.length ? `${list.length} ${list.length === 1 ? 'record' : 'records'}` : empty ? '' : 'Not on your shelf';
  crateNote(shelfNote);
  VIEW = list;
  if (empty || !list.length) $('#crateGrid').innerHTML = empty ? shelfEmpty() : '';
  else if (TV) { $('#crateGrid').scrollTop = 0; shelfDraw(0, Math.min(shelfRowCount(), 30)); }   // 180 albums and under: every one
  else $('#crateGrid').innerHTML = list.map(tile).join('');
  // One quiet line when the last refresh did not work: the shelf as it was last seen. Or a word about a record that went.
  const stale = SHELF.length && SHELF_STATE.error
    ? (SHELF_STATE.kind === 'signedout' ? 'The music server no longer accepts this sign-in. This is the shelf as last seen; sign in again from Settings.'
      : 'The music server did not answer just now. This is the shelf as last seen.') : '';
  const line = shelfSay || stale;
  $('#crateNote').textContent = line; $('#crateNote').hidden = !line;
  document.dispatchEvent(new Event('shelfdrawn'));     // tv.js: the jump strip
  return list;
}
// Drawn again while the remote is on it: the same sleeve keeps the focus when it is still there.
function redrawShelf() {
  const at = document.activeElement, id = at && at.closest && at.closest('#crateGrid .rec') ? at.dataset.id : null;
  const grid = $('#crateGrid'), top = grid.scrollTop;
  drawCrate($('#crateFind').value);
  const i = id ? VIEW.findIndex(r => String(r.id) === id) : -1;
  if (i >= 0) {
    if (TV) shelfRows(Math.floor(top / (ROWS.step || 1)));
    grid.scrollTop = top;
    const back = shelfTile(i);
    back.focus({ preventScroll: true });
    if (TV) back.scrollIntoView({ block: 'nearest' });   // albums that came in before it moved it along
  }
  else document.dispatchEvent(new CustomEvent('shelfchanged', { detail: [] }));   // tv.js puts the focus back on the shelf
}
// While the shelf fills (or after Check for new albums, for `ms`), look again every 2 s and redraw on any change.
let shelfPoll = 0;
function watchShelf(ms) {
  clearTimeout(shelfPoll);
  const until = Date.now() + (ms || 0);
  const sig = () => [SHELF_V, SHELF.length, !!SHELF_TROUBLE, !!SHELF_STATE.syncing, SHELF_STATE.error, shelfAsking].join('|');
  const tick = async () => {
    if ($('#crate').hidden) { shelfAsking = false; return; }
    const was = sig();
    await loadShelf();
    if (Date.now() >= until) shelfAsking = false;
    const typing = document.activeElement === $('#crateFind') && !$('#crateFind').readOnly;
    if (sig() !== was && !typing) redrawShelf();
    if (SHELF_STATE.syncing || shelfAsking) shelfPoll = setTimeout(tick, 2000);
  };
  shelfPoll = setTimeout(tick, 2000);
}
async function shelfAction(a) {
  if (a === 'settings') return openSettings(document.activeElement);
  shelfAsking = true; SHELF_TROUBLE = null; redrawShelf();
  if (a === 'refresh') {
    try { await fetch('/api/setup/refresh', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' }); } catch (e) {}
    return watchShelf(6000);
  }
  await loadShelf();                                   // 'retry': ask for the list again, once
  shelfAsking = false; redrawShelf();
  if (SHELF_STATE.syncing) watchShelf();
}
async function openCrate() {
  await loadShelf();
  closeSort(false);
  $('#crate').hidden = false;                          // first: drawing measures a sleeve
  drawCrate($('#crateFind').value); shelfSay = '';
  if (!TV) $('#crateFind').focus();
  $('#crateFind').oninput = e => drawCrate(e.target.value);
  document.dispatchEvent(new Event('crateopen'));
  if (SHELF_STATE.syncing) watchShelf();
}
$('#crateGrid').addEventListener('click', e => {
  const b = e.target.closest('[data-shelf]'); if (b) { shelfAction(b.dataset.shelf); return; }
  const r = e.target.closest('.rec'); if (r && r.dataset.ok) goRecord(r.dataset.id);
});
$('#crateGrid').addEventListener('keydown', e => { if (e.key === 'Enter') { const r = e.target.closest('.rec'); if (r && r.dataset.ok) goRecord(r.dataset.id); } });
$('#crateBtn').onclick = openCrate; $('#crateClose').onclick = () => $('#crate').hidden = true;
// Settings: a panel over the page (settings.js), so the record keeps playing. Focus comes back here.
$('#crateSetup').onclick = () => openSettings($('#crateSetup'));

// ---------- wiring ----------
// the deck's own keys click (start() first: on the desktop it builds the audio graph inside the click)
// Modern has one START/STOP key on the deck, Eighties a START/STOP bar on its front panel: both toggle
const toggleDeck = () => ((state === 'playing' || state === 'busy') ? stop : start)();
const oneKey = () => /skin-smod/.test(document.body.className) || (S70_PICTURE() && /skin-s70/.test(document.body.className));   // the picture Seventies has one knob
$('#btnStart').onclick = () => { (oneKey() ? toggleDeck : start)(); DeckSfx.button(); }; $('#btnStop').onclick = () => { stop(); DeckSfx.button(); }; $('#btnFlip').onclick = () => { flip(); DeckSfx.button(); };
$('#rkStart').onclick = () => { toggleDeck(); DeckSfx.button(); }; $('#rkFlip').onclick = () => { flip(); DeckSfx.button(); };
// retired decks: the 1970s hi-fi -> Seventies; the 1980s/2000s classic consoles -> Eighties/Modern (2026-12-10)
const SKIN_ALIAS = { hifi: 's70', sys: 's80', mod: 'smod' };
function setSkin(s) {
  s = SKIN_ALIAS[s] || s;
  // the new deck's colours go on at once (.swapping in style.css): fading to them painted the same parts again
  // on every frame of the fade, while the TV was busiest
  const root = document.documentElement.classList;
  root.add('swapping'); requestAnimationFrame(() => requestAnimationFrame(() => root.remove('swapping')));
  document.body.className = document.body.className.replace(/skin-\w+/, 'skin-' + s);
  const parked = !arm.classList.contains('tracking') && state !== 'busy';
  armGeom(s); if (parked) setArm(R_REST); else drawArm(armR);
  document.querySelectorAll('[data-skin]').forEach(b => b.classList.toggle('on', b.dataset.skin === s));
  if (state === 'playing') renderPlayers();
  fitTitle();
}
document.querySelectorAll('#skins button').forEach(b => b.onclick = () => setSkin(b.dataset.skin));
// the controls outside the deck: the top bar in a desktop browser (anything with data-act)
const sfxOn = () => (parseFloat(localStorage.vinylSfx ?? '1') || 0) > 0;
function controls() { document.querySelectorAll('[data-act=sounds]').forEach(b => b.classList.toggle('on', sfxOn())); }
document.addEventListener('click', e => {
  const b = e.target.closest('[data-act]'); if (!b) return;
  const a = b.dataset.act;
  if (a === 'toggle') toggleDeck();               // start() inside the click: it builds the audio graph
  else if (a === 'flip') flip(); else if (a === 'next') skip(); else if (a === 'records') openCrate();
  else if (a === 'sounds') { localStorage.vinylSfx = sfxOn() ? '0' : '1'; controls(); }
});
controls();
$('#full').onclick = () => document.fullscreenElement ? document.exitFullscreen() : document.documentElement.requestFullscreen();
addEventListener('keydown', e => {
  if (TV) return;                                // tv.js drives the remote
  if (troubleOpen()) { if (e.key === 'Escape') { e.preventDefault(); closeTrouble(); } return; }
  if (settingsOpen()) return;                    // settings.js has the keys (Esc closes it)
  if (!$('#crate').hidden) { if (e.key === 'Escape') { if (sortOpen()) closeSort(true); else $('#crate').hidden = true; } return; }
  if (e.key === ' ') { e.preventDefault(); (state === 'playing' ? stop : start)(); }
  else if (e.key === 'f' || e.key === 'F') flip();
  else if (e.key === 'n' || e.key === 'N') skip();
  else if (e.key === 'r' || e.key === 'R') openCrate();
  else if ('123'.includes(e.key)) setSkin(['s70', 's80', 'smod'][+e.key - 1]);
});
const embedded = window.self !== window.top;
if (embedded) { document.documentElement.style.height = 'auto'; document.body.style.height = 'auto'; }
function resize() {
  const barH = document.fullscreenElement || TV ? 0 : $('#bar').offsetHeight;
  // clientWidth/Height, not innerWidth: Android WebView widens innerWidth to fit an oversized
  // stage, so scaling from it feeds back on itself (the TV showed a 1.75x zoomed quarter).
  const de = document.documentElement, W = de.clientWidth || innerWidth, H = de.clientHeight || innerHeight;
  const k = embedded ? W / 1920 : Math.min(W / 1920, (H - barH) / 1080);
  stage.style.transform = `scale(${k})`;
  fit.style.width = 1920 * k + 'px'; fit.style.height = 1080 * k + 'px';
}
addEventListener('resize', resize); document.addEventListener('fullscreenchange', resize); resize();

function idleText() {
  domCache.clear(); drawSide(); showBand(); setKicker('Ready'); slideI = 0; showSlide(0);
  $('#dial').style.setProperty('--p', 0);
  $('#title').textContent = REC.title; fitTitle(); $('#writers').textContent = 'Press Start to put the record on';
  $('#tElapsed').textContent = ''; $('#tLen').textContent = '';
  const n = SIDE_KEYS.length, words = ['No sides', 'One side', 'Two sides', 'Three sides', 'Four sides', 'Five sides', 'Six sides'];
  const ds = SIDE_KEYS.map(k => fmt(SIDES[k].dur));
  $('#tLeft').textContent = `${words[n] || n + ' sides'} · ${ds.length > 1 ? ds.slice(0, -1).join(', ') + ' and ' + ds[ds.length - 1] : ds[0] || ''}`;
}

// ---------- which deck, and what shows while a record is fetched ----------
// The deck is settled before the record arrives, so the page never opens on one deck and jumps to
// another: from the last time this record was open (kept below), else from what the shelf knows of it.
const DECK_SKIN = { hifi: 's70', sys: 's80', mod: 'smod' };
const skinNow = () => (document.body.className.match(/skin-(\w+)/) || [])[1];
const undecided = () => document.body.classList.contains('undecided');
function decide(skin) { setSkin(skin); document.body.classList.remove('undecided'); }
// Settings > Deck style: unset follows each record's era (the default), or one deck for every record.
// vinylDecks below always keeps each record's own era deck, so "Match the record" can go back to it.
const deckPref = () => { try { const p = localStorage.vinylDeckPref || ''; return /^(s70|s80|smod)$/.test(p) ? p : ''; } catch (e) { return ''; } };
const deckFor = deck => params.get('skin') || deckPref() || DECK_SKIN[deck] || 's70';
// the setting changed: the deck on screen follows at once
function applyDeckPref() { if (REC) setSkin(deckFor(REC.deck)); else if (deckPref()) decide(deckPref()); }
function rememberDeck(rid, skin) {
  try {
    const m = JSON.parse(localStorage.vinylDecks || '{}');
    if (m[rid] === skin) return;
    delete m[rid]; m[rid] = skin;
    const keys = Object.keys(m); if (keys.length > 500) delete m[keys[0]];
    localStorage.vinylDecks = JSON.stringify(m);
  } catch (e) {}
}
// The first opening of an album goes online for its pressing and takes a few seconds. Its cover goes
// up at once, with a note saying what is being fetched, so the screen never looks stuck.
function fetching(rid) {
  $('#artFrame').querySelectorAll('img.early').forEach(i => i.remove());
  const img = new Image(), body = $('#factBody');
  img.alt = ''; img.className = 'early'; img.onerror = () => img.remove(); img.src = `/api/records/${encodeURIComponent(rid)}/cover`;
  $('#artFrame').appendChild(img); requestAnimationFrame(() => img.classList.add('in'));
  let shown = false, head = 'Fetching the record', line = '';
  const draw = () => { body.innerHTML = `<h4><i class="fetchspin"></i>${esc(head)}</h4>` + (line ? `<p>${esc(line)}</p>` : ''); };
  const note = (h, l) => { head = h; line = l; if (shown) draw(); };
  // after a moment, so a record that is already known (it opens at once) never flashes the note
  const show = setTimeout(() => { shown = true; draw(); $('#factSrc').textContent = ''; body.classList.remove('in'); void body.offsetWidth; body.classList.add('in'); }, 350);
  fetch(`/api/records/${encodeURIComponent(rid)}/brief`).then(r => r.ok ? r.json() : null).then(b => {
    if (!b || REC) return;
    if (undecided()) decide(deckFor(b.deck));
    $('#albumLine').innerHTML = `<b>${esc(b.artist)}</b><span class="sep"> · </span>${esc(b.title)}`;
    setKicker(b.known ? 'Fetching the record' : 'Fetching the pressing');
    if (!b.known) note('Fetching sides, credits and sleeve notes', 'Looking up the original LP. This happens once for each album; after that it opens straight away.');
  }).catch(() => {});
  return () => { clearTimeout(show); if (shown) { body.classList.remove('in'); body.innerHTML = ''; } };
}

// ---------- boot: load one record ----------
async function boot() {
  let rid = params.get('r') || localStorage.vinylLastRecord || '';
  if (!undecided()) setSkin(skinNow());           // known from last time: set the arm for that deck
  if (!rid) {
    let h = {};
    try { h = await (await fetch('/api/health')).json(); } catch (e) {}
    // the shelf is filling for the first time: show it filling rather than wait here for the whole list
    if (h && h.syncing && !h.albums) { if (undecided()) decide(deckPref() || 's70'); return openCrate(); }
    let res = null;
    try { res = await fetch('/api/records'); } catch (e) {}
    if (!res || !res.ok) { if (undecided()) decide(deckPref() || 's70'); return troubleNotice(await said(res), 'start'); }
    const shelf = await res.json(); const ok = shelf.filter(r => r.playable);
    if (!ok.length) { if (undecided()) decide(deckPref() || 's70'); return openCrate(); }          // nothing to play yet: the shelf says why
    const pick = ok[Math.floor(Math.random() * ok.length)];
    rid = pick.id; decide(deckFor(pick.deck));
  }
  const fetched = fetching(rid);
  let res = null;
  try { res = await fetch('/api/records/' + encodeURIComponent(rid)); } catch (e) {}
  fetched();
  if (!res || !res.ok) {
    if (undecided()) decide(deckPref() || 's70');
    $('#albumLine').textContent = '';
    const t = await said(res);
    // Only a record the music server no longer has is forgotten. One it could not be asked for is kept
    // for next time, and the notice says what is wrong (Try again, the shelf, or Settings to sign in again).
    if (t.kind === 'gone') { localStorage.removeItem('vinylLastRecord'); setKicker('Ready'); shelfSay = t.detail; return openCrate(); }
    setKicker('The record did not load');
    return troubleNotice(t, 'start');
  }
  REC = await res.json(); localStorage.vinylLastRecord = REC.id;
  document.title = `${REC.artist} · ${REC.title} · SolidState`;
  ORDER = REC.tracks.map(t => t.pos);
  CREDITS = [
    ...REC.credits.map(c => ({ name: c.name, raw: c.role, on: expand(c.tracks) })),
    ...REC.tracks.flatMap(t => (t.credits || []).map(c => ({ name: c.name, raw: c.role, on: new Set([t.pos]) }))),
  ];
  SIDES = {};
  for (const tr of REC.tracks) {
    const S = (SIDES[tr.side] ||= { tracks: [], gone: [], dur: 0 });
    if (!tr.available) { S.gone.push(tr); continue; }
    const len = tr.file_dur || tr.dur || 180;
    S.tracks.push({ ...tr, len, start: S.dur }); S.dur += len;
  }
  SIDE_KEYS = Object.keys(SIDES).filter(k => SIDES[k].tracks.length);
  side = startSide = SIDE_KEYS[0] || 'A';
  for (const k of SIDE_KEYS) LABELS[k] = labelFor(k);
  labelImg.src = LABELS[side]; fly.querySelector('img').src = LABELS[side]; $('#peek img').src = LABELS[side];
  paintVinyl(side);
  const p = REC.pressing || {};
  $('#albumLine').innerHTML = `<b>${esc(REC.artist)}</b><span class="sep"> · </span>${esc(REC.title)} · ${esc([p.label, REC.original_year].filter(Boolean).join(' '))}`;
  // records open on the deck for their era, or on the one Settings > Deck style asks for
  if (!params.get('skin')) rememberDeck(REC.id, DECK_SKIN[REC.deck] || 's70');
  const skin = deckFor(REC.deck);
  // tells the TV's control strip the record is on the deck (it waits for this: see tv.js)
  const ready = () => document.dispatchEvent(new Event('recordready'));
  if (undecided() || skinNow() === skin) { decide(skin); setTimeout(ready, 0); }
  else {
    // The lookup found the album is from another era than its tags said (a reissue): fade to its deck.
    const st = $('#stage'); st.classList.add('swap');
    setTimeout(() => { setSkin(skin); st.classList.remove('swap'); ready(); }, 380);
  }
  SLIDES = [{ src: REC.cover, cap: 'Front cover' }];
  setArm(R_REST); buttons(); idleText(); nextFact(); mediaMeta(null);
  requestAnimationFrame(frame);
  fetch(`/api/records/${REC.id}/extras`).then(r => r.json()).then(x => {
    if (x.slides && x.slides.length) { SLIDES = x.slides; slideI = 0; showSlide(0); }
    FACTS = x.facts || []; SONG_FACTS = x.songs || {}; factI = 0; if (state !== 'playing') nextFact();
  }).catch(() => {});
  document.fonts && document.fonts.ready.then(fitTitle);
  if (params.has('auto')) setTimeout(start, 600);
  else if (params.has('load')) setTimeout(load, 600);
}
boot();
