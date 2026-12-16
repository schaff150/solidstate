// Deck sounds: the mechanical noises of a real turntable (motor, arm, needle, record, keys), every one
// synthesised with Web Audio, nothing sampled (ported from sketch 003). No hiss or crackle under the
// music, ever: the needle-down thump carries a split second of hiss and that's all.
// Classic script, loaded before app.js; it borrows app.js's AudioContext (`ctx`) at call time.
// Volume: localStorage.vinylSfx (0 = off, 1 = normal, up to 2); default 1.
const DeckSfx = (() => {
  let bus = null, noiseBuf = null;
  const rnd = (a, b) => a + Math.random() * (b - a);
  function ready() {
    if (typeof ctx === 'undefined') return false;
    // on the desktop the graph is only built inside a real click (autoplay rules); the TV shell allows it any time
    if (!ctx) { if (!TV) return false; audioGraph(); if (!ctx) return false; }
    if (ctx.state === 'suspended') ctx.resume().catch(() => {});   // never await (hangs without a gesture)
    if (!bus) {
      // own path to the speakers: the music's analysers (VU, spectrum) never see the deck noises
      const comp = ctx.createDynamicsCompressor(); comp.threshold.value = -8; comp.ratio.value = 5; comp.attack.value = .002; comp.release.value = .12;
      bus = ctx.createGain(); bus.connect(comp); comp.connect(ctx.destination);
      noiseBuf = ctx.createBuffer(1, ctx.sampleRate * 2, ctx.sampleRate);
      const d = noiseBuf.getChannelData(0); for (let i = 0; i < d.length; i++) d[i] = Math.random() * 2 - 1;
    }
    const v = Math.max(0, Math.min(2, parseFloat(localStorage.vinylSfx ?? '1')));
    bus.gain.value = .5 * (isNaN(v) ? 1 : v);
    return bus.gain.value > 0;
  }
  function env(g, t, dur, peak, a = .002) {
    g.gain.setValueAtTime(0.0001, t); g.gain.linearRampToValueAtTime(peak, t + a); g.gain.exponentialRampToValueAtTime(0.0001, t + Math.max(dur, a + .005));
  }
  function noise(t, dur, { type = 'bandpass', f = 1000, f2, q = 1, g = .5, a = .002 } = {}) {
    const s = ctx.createBufferSource(); s.buffer = noiseBuf; s.loop = true;
    const fl = ctx.createBiquadFilter(); fl.type = type; fl.frequency.setValueAtTime(f, t); if (f2) fl.frequency.exponentialRampToValueAtTime(f2, t + dur); fl.Q.value = q;
    const gn = ctx.createGain(); env(gn, t, dur, g, a);
    s.connect(fl); fl.connect(gn); gn.connect(bus); s.start(t, Math.random() * 1.5); s.stop(t + dur + .05);
  }
  function tone(t, dur, { f = 100, f2, g = .5, type = 'sine', a = .002 } = {}) {
    const o = ctx.createOscillator(); o.type = type; o.frequency.setValueAtTime(f, t); if (f2) o.frequency.exponentialRampToValueAtTime(f2, t + dur);
    const gn = ctx.createGain(); env(gn, t, dur, g, a);
    o.connect(gn); gn.connect(bus); o.start(t); o.stop(t + dur + .05);
  }
  const pop = (t, g = .4) => noise(t, .005, { f: rnd(1500, 6500), q: 2, g: g * rnd(.4, 1), a: .0005 });
  const SFX = {
    click(t) {                     // light plastic push button: press, then the release
      noise(t, .018, { f: 3200, q: 1.2, g: .9 }); tone(t, .05, { f: 190, f2: 90, g: .8 });
      noise(t + .09, .012, { f: 4200, q: 1.5, g: .4 }); tone(t + .09, .03, { f: 240, f2: 160, g: .3 });
    },
    key(t) {                       // the console's big ivory keys: heavier, with a spring
      noise(t, .03, { f: 1800, q: .9, g: .9 }); tone(t, .1, { f: 125, f2: 58, g: 1 }); tone(t + .005, .14, { f: 1450, g: .07, type: 'triangle' });
      noise(t + .15, .02, { f: 2600, q: 1.2, g: .45 }); tone(t + .15, .05, { f: 170, f2: 100, g: .4 });
    },
    motor(t) {                     // motor switch and platter spin-up
      tone(t, .12, { f: 85, f2: 45, g: 1 }); noise(t, .04, { f: 900, q: .8, g: .8 });
      tone(t + .05, 1.7, { f: 38, f2: 60, g: .2, type: 'triangle', a: .5 }); noise(t + .05, 1.5, { type: 'lowpass', f: 240, g: .28, a: .5 });
    },
    lift(t) {                      // arm lifts off its rest
      noise(t, .02, { f: 2600, q: 1.5, g: .55 }); tone(t, .05, { f: 300, f2: 220, g: .28 }); noise(t + .03, .32, { f: 700, q: .7, g: .14, a: .1 });
    },
    travel(t) {                    // arm swings across (the mechanism under the plate)
      noise(t, 1.5, { type: 'lowpass', f: 260, g: .7, a: .3 });
      for (let i = 0; i < 24; i++) noise(t + .08 + i * .056, .008, { f: 2200, q: 2.5, g: .5 + (i % 4 === 0 ? .3 : 0) });
    },
    drop(t) {                      // needle down: thump, a split second of hiss, a few pops in the lead-in
      tone(t, .17, { f: 95, f2: 46, g: 1 }); noise(t, .012, { f: 5000, q: 1, g: .9 });
      noise(t + .01, .38, { type: 'highpass', f: 3500, g: .36, a: .02 });
      for (let i = 0; i < 5; i++) pop(t + rnd(.05, .6), .5);
    },
    up(t) { noise(t, .01, { f: 4500, q: 1.2, g: .65 }); tone(t, .07, { f: 140, f2: 70, g: .5 }); pop(t + .03, .3); },   // needle out of the groove
    rest(t) { noise(t, .015, { f: 1500, q: 1.5, g: .5 }); tone(t, .05, { f: 220, f2: 150, g: .38 }); },                  // arm settles on its rest
    off(t) {                       // motor off, platter runs down
      tone(t, .1, { f: 80, f2: 44, g: .9 }); noise(t, .035, { f: 800, q: .8, g: .7 }); noise(t + .03, 1.2, { type: 'lowpass', f: 220, f2: 60, g: .22, a: .05 });
    },
    recOff(t) {                    // record lifts off the spindle
      tone(t, .09, { f: 250, f2: 540, g: .55, type: 'triangle' }); noise(t, .05, { f: 1100, q: 2, g: .65 }); tone(t + .05, .28, { f: 72, f2: 54, g: .32, a: .03 });
    },
    recOn(t) {                     // record slides down the spindle onto the mat
      noise(t, .08, { f: 2400, q: 3, g: .4, a: .03 }); tone(t + .08, .15, { f: 110, f2: 58, g: .95 }); noise(t + .08, .03, { f: 800, q: 1, g: .55 });
    },
    sleeve(t) { noise(t, .5, { f: 2800, q: .6, g: .34, a: .22 }); noise(t + .1, .34, { type: 'highpass', f: 5000, g: .14, a: .12 }); },   // in/out of the sleeve
    lock(t) { tone(t, .06, { f: 120, f2: 58, g: .6 }); noise(t, .012, { f: 3000, q: 1.2, g: .6 }); noise(t + .02, .25, { type: 'highpass', f: 4000, g: .1 }); },   // run-out groove tick
    ret(t) {                       // auto-return trips
      tone(t, .1, { f: 72, f2: 44, g: 1 }); noise(t, .04, { f: 650, q: .8, g: .8 }); tone(t + .13, .08, { f: 95, f2: 55, g: .6 }); noise(t + .13, .02, { f: 1400, q: 1, g: .5 });
    },
  };
  // play(name, delaySeconds): scheduled on the audio clock, so a busy frame never makes a sound late
  function play(name, delay = 0) {
    try { if (!SFX[name] || !ready()) return; SFX[name](ctx.currentTime + .01 + delay); } catch (e) { console.warn('deck sound', name, e); }
  }
  // the deck's own buttons: the Seventies 2 console has big ivory piano keys, the others plain push buttons
  const button = () => play(/skin-s70/.test(document.body.className) ? 'key' : 'click');
  return { play, button };
})();
const sfx = DeckSfx.play;
