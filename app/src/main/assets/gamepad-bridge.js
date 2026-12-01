// Remplace navigator.getGamepads() par la manette lue côté Android (window.AndroidPad).
(function () {
  if (window.__pdPad || !window.AndroidPad) return;
  var B = window.AndroidPad;
  var last = "", cache = null;

  var actuator = {
    type: "dual-rumble",
    effects: ["dual-rumble"],
    canPlayEffectType: function (t) { return t === "dual-rumble"; },
    playEffect: function (type, p) {
      p = p || {};
      try { B.rumble(Math.round(p.duration || 200), +p.strongMagnitude || 0, +p.weakMagnitude || 0); } catch (e) {}
      return Promise.resolve("complete");
    },
    reset: function () {
      try { B.rumble(0, 0, 0); } catch (e) {}
      return Promise.resolve("complete");
    }
  };

  function read() {
    var s;
    try { s = B.state(); } catch (e) { return null; }
    if (s === last) return cache;
    last = s;
    var p = s.split(";");
    if (p[0] !== "1" || p.length < 5) { cache = null; return null; }
    var bv = p[3].split(",").map(Number);
    var buttons = bv.map(function (v) { return { pressed: v > 0.12, touched: v > 0, value: v }; });
    cache = {
      id: p[1],
      index: 0,
      connected: true,
      mapping: "standard",
      timestamp: +p[2],
      buttons: buttons,
      axes: p[4].split(",").map(Number),
      vibrationActuator: actuator,
      hapticActuators: []
    };
    return cache;
  }

  var getPads = function () { return [read(), null, null, null]; };
  try {
    Object.defineProperty(Navigator.prototype, "getGamepads", { configurable: true, writable: true, value: getPads });
  } catch (e) {}
  try {
    Object.defineProperty(navigator, "getGamepads", { configurable: true, writable: true, value: getPads });
  } catch (e) {}

  function fire(connected) {
    var g = read() || { index: 0, id: "", connected: false, mapping: "standard", buttons: [], axes: [] };
    var ev = new Event(connected ? "gamepadconnected" : "gamepaddisconnected");
    try { Object.defineProperty(ev, "gamepad", { value: g }); } catch (e) {}
    window.dispatchEvent(ev);
  }

  window.__pdPad = { event: fire };

  // Annonce la manette déjà branchée (manette intégrée : toujours là).
  var announce = function () { if (read()) fire(true); };
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", announce, { once: true });
  else setTimeout(announce, 0);
})();
