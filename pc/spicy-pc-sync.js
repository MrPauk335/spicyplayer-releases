// SpicyPC Sync — расширение Spicetify для Spotify на ПК.
//
// Зеркалит воспроизведение из SpicyPlayer (Android) в официальный Spotify на компьютере:
// приложение публикует команду в MQTT-топик spicyplayer/v1/pc/<ID>/cmd, расширение её получает
// и вызывает Spicetify.Player.playUri() + seek(). Обратно шлёт статус (что играет) в .../status.
//
// Установка:
//   1) положить файл в %APPDATA%\spicetify\Extensions\spicy-pc-sync.js
//   2) spicetify config extensions spicy-pc-sync.js && spicetify apply
//   3) перезапустить Spotify
//
// Настройка: userId и key — из SpicyPlayer, вкладка «Spotify» → блок «Синхронизация с ПК».
(function () {
  "use strict";

  var override = (typeof globalThis !== "undefined" && globalThis.__SPICY_PC_CFG) || {};
  var CFG = {
    broker: "wss://broker.hivemq.com:8884/mqtt",
    userId: "HGS8DQ7N",    // Social ID из SpicyPlayer
    key: "23GQZC",         // ключ из SpicyPlayer
    staleMs: 60000,        // команды старше минуты игнорируются
    statusEveryMs: 5000,
  };
  for (var k in override) if (Object.prototype.hasOwnProperty.call(override, k)) CFG[k] = override[k];

  var TOPIC_CMD = "spicyplayer/v1/pc/" + CFG.userId + "/cmd";
  var TOPIC_STATUS = "spicyplayer/v1/pc/" + CFG.userId + "/status";
  var LOG = "[SpicyPC]";

  // ------------------------------------------------------------------ MQTT 3.1.1 over WebSocket

  var te = new TextEncoder();

  function utf(s) {
    var b = te.encode(String(s));
    var out = new Uint8Array(2 + b.length);
    out[0] = (b.length >> 8) & 0xff;
    out[1] = b.length & 0xff;
    out.set(b, 2);
    return out;
  }

  function concat(parts) {
    var len = 0, i;
    for (i = 0; i < parts.length; i++) len += parts[i].length;
    var out = new Uint8Array(len), off = 0;
    for (i = 0; i < parts.length; i++) { out.set(parts[i], off); off += parts[i].length; }
    return out;
  }

  function packet(header, body) {
    var len = body.length, hdr = [header];
    do {
      var d = len % 128;
      len = Math.floor(len / 128);
      if (len > 0) d |= 0x80;
      hdr.push(d);
    } while (len > 0);
    return concat([new Uint8Array(hdr), body]);
  }

  function MiniMqtt(url, clientId, opts) {
    this.url = url;
    this.clientId = clientId;
    this.opts = opts || {};
    this.ws = null;
    this.connected = false;
    this.closed = false;
    this.retry = 1000;
    this.pid = 1;
    this.topics = [];
    this.pingTimer = null;
  }

  MiniMqtt.prototype.start = function () {
    var self = this;
    this.closed = false;
    this._open();
  };

  MiniMqtt.prototype._open = function () {
    var self = this;
    if (this.closed) return;
    var ws;
    try { ws = new WebSocket(this.url, "mqtt"); } catch (e) {
      console.warn(LOG, "ws create failed", e);
      this._scheduleReconnect();
      return;
    }
    ws.binaryType = "arraybuffer";
    this.ws = ws;
    ws.onopen = function () {
      // CONNECT: protocol "MQTT", level 4, clean session, keepalive 60
      var body = concat([utf("MQTT"), new Uint8Array([4, 0x02, 0x00, 60]), utf(self.clientId)]);
      ws.send(packet(0x10, body));
    };
    ws.onmessage = function (ev) {
      var buf = ev.data;
      if (typeof buf === "string") return;
      self._onData(new Uint8Array(buf));
    };
    ws.onerror = function () { /* onclose придёт следом */ };
    ws.onclose = function () {
      var was = self.connected;
      self.connected = false;
      self._stopPing();
      if (was && self.opts.onState) { try { self.opts.onState(false); } catch (e) {} }
      self._scheduleReconnect();
    };
  };

  MiniMqtt.prototype._scheduleReconnect = function () {
    var self = this;
    if (this.closed) return;
    var delay = this.retry;
    this.retry = Math.min(30000, this.retry * 2);
    setTimeout(function () { self._open(); }, delay);
  };

  MiniMqtt.prototype._onData = function (b) {
    var pos = 0;
    while (pos < b.length) {
      var header = b[pos++];
      var len = 0, mul = 1, d;
      do {
        if (pos >= b.length) return;
        d = b[pos++];
        len += (d & 0x7f) * mul;
        mul *= 128;
      } while (d & 0x80);
      if (pos + len > b.length) return;
      var body = b.subarray(pos, pos + len);
      pos += len;
      var type = (header >> 4) & 0x0f;
      if (type === 2) { // CONNACK
        if (body.length >= 2 && body[1] === 0) {
          this.connected = true;
          this.retry = 1000;
          this._startPing();
          var self = this;
          for (var i = 0; i < this.topics.length; i++) this.subscribe(this.topics[i]);
          if (this.opts.onState) { try { this.opts.onState(true); } catch (e) {} }
        } else {
          console.warn(LOG, "connack rc", body[1]);
          try { this.ws.close(); } catch (e) {}
        }
      } else if (type === 3) { // PUBLISH
        var qos = (header >> 1) & 0x03;
        if (body.length < 2) continue;
        var tl = (body[0] << 8) | body[1];
        var p = 2 + tl;
        if (p > body.length) continue;
        var topic = new TextDecoder().decode(body.subarray(2, 2 + tl));
        if (qos > 0) p += 2;
        if (p > body.length) continue;
        var payload = new TextDecoder().decode(body.subarray(p));
        if (this.opts.onMessage) { try { this.opts.onMessage(topic, payload); } catch (e) { console.warn(LOG, "msg", e); } }
      }
    }
  };

  MiniMqtt.prototype._startPing = function () {
    var self = this;
    this._stopPing();
    this.pingTimer = setInterval(function () {
      if (self.connected && self.ws && self.ws.readyState === 1) {
        try { self.ws.send(new Uint8Array([0xC0, 0x00])); } catch (e) {}
      }
    }, 20000);
  };

  MiniMqtt.prototype._stopPing = function () {
    if (this.pingTimer) { clearInterval(this.pingTimer); this.pingTimer = null; }
  };

  MiniMqtt.prototype._send = function (bytes) {
    if (!this.connected || !this.ws || this.ws.readyState !== 1) return false;
    try { this.ws.send(bytes); return true; } catch (e) { return false; }
  };

  MiniMqtt.prototype.subscribe = function (topic) {
    if (this.topics.indexOf(topic) < 0) this.topics.push(topic);
    if (!this.connected) return;
    var id = this.pid++ & 0xffff;
    var body = concat([new Uint8Array([(id >> 8) & 0xff, id & 0xff]), utf(topic), new Uint8Array([0])]);
    this._send(packet(0x82, body));
  };

  MiniMqtt.prototype.publish = function (topic, text) {
    var body = concat([utf(topic), te.encode(String(text))]);
    return this._send(packet(0x30, body));
  };

  MiniMqtt.prototype.stop = function () {
    this.closed = true;
    this._stopPing();
    this.connected = false;
    if (this.ws) { try { this.ws.close(); } catch (e) {} this.ws = null; }
  };

  // ------------------------------------------------------------------ Spicetify glue

  function playerState() {
    var out = { online: true, playing: false, uri: "", title: "", artist: "", pos: 0, ts: Date.now() };
    try {
      var P = Spicetify.Player;
      out.playing = typeof P.isPlaying === "function" ? !!P.isPlaying() : false;
      var d = P.data || {};
      var it = d.item || {};
      out.uri = it.uri || "";
      out.title = it.name || "";
      var ar = it.artists || [];
      var names = [];
      for (var i = 0; i < ar.length; i++) if (ar[i] && ar[i].name) names.push(ar[i].name);
      out.artist = names.join(", ");
      if (typeof P.getProgress === "function") out.pos = P.getProgress() || 0;
      else if (typeof d.positionAsOfTimestamp === "number") out.pos = d.positionAsOfTimestamp;
    } catch (e) { /* Player ещё не готов */ }
    return out;
  }

  var mqtt = null;
  var lastStatusAt = 0;

  function publishStatus(force) {
    var now = Date.now();
    if (!force && now - lastStatusAt < 400) return;
    lastStatusAt = now;
    if (!mqtt || !mqtt.connected) return;
    mqtt.publish(TOPIC_STATUS, JSON.stringify(playerState()));
  }

  function resolveUri(title, artist) {
    var q = [title, artist].filter(function (x) { return x; }).join(" ").trim();
    if (!q || !Spicetify.CosmosAsync || typeof Spicetify.CosmosAsync.get !== "function") return Promise.resolve("");
    var url = "https://api.spotify.com/v1/search?type=track&limit=1&q=" + encodeURIComponent(q);
    return Spicetify.CosmosAsync.get(url).then(function (res) {
      var it = res && res.tracks && res.tracks.items && res.tracks.items[0];
      return it && it.uri ? it.uri : "";
    }).catch(function (e) {
      console.warn(LOG, "search failed", e);
      return "";
    });
  }

  function handleCommand(raw) {
    var m;
    try { m = JSON.parse(raw); } catch (e) { return Promise.resolve("bad-json"); }
    if (!m || m.key !== CFG.key) return Promise.resolve("bad-key");
    if (m.ts && Math.abs(Date.now() - m.ts) > CFG.staleMs) return Promise.resolve("stale");
    var action = m.action || "play";
    if (action === "pause") {
      try { Spicetify.Player.pause(); } catch (e) {}
      publishStatus(true);
      return Promise.resolve("paused");
    }
    var uri = (typeof m.uri === "string" && m.uri.indexOf("spotify:") === 0) ? m.uri : "";
    var p = uri ? Promise.resolve(uri) : resolveUri(m.title, m.artist);
    return p.then(function (u) {
      if (!u) { console.warn(LOG, "not resolved:", m.title, "-", m.artist); return "not-found"; }
      var pos = Math.max(0, Number(m.pos) || 0);
      return Promise.resolve(Spicetify.Player.playUri(u)).then(function () {
        if (pos > 1500) {
          setTimeout(function () {
            try { Spicetify.Player.seek(pos); } catch (e) { console.warn(LOG, "seek", e); }
          }, 1000);
        }
        setTimeout(function () { publishStatus(true); }, 1500);
        console.log(LOG, "play", u, "pos=" + pos);
        return "ok";
      }).catch(function (e) {
        console.warn(LOG, "playUri failed", e);
        return "play-failed";
      });
    });
  }

  function boot() {
    if (mqtt) return;
    var cid = "sp-pc-" + Math.random().toString(36).slice(2, 10);
    mqtt = new MiniMqtt(CFG.broker, cid, {
      onState: function (ok) {
        console.log(LOG, ok ? "connected to " + CFG.broker : "disconnected");
        if (ok) publishStatus(true);
      },
      onMessage: function (topic, payload) {
        if (topic === TOPIC_CMD) handleCommand(payload);
      },
    });
    mqtt.subscribe(TOPIC_CMD);
    mqtt.start();

    try {
      Spicetify.Player.addEventListener("songchange", function () { publishStatus(true); });
      Spicetify.Player.addEventListener("onplaypause", function () { publishStatus(true); });
    } catch (e) { console.warn(LOG, "events", e); }
    setInterval(function () { publishStatus(false); }, CFG.statusEveryMs);
  }

  boot();

  // для отладки/автотестов (в браузере просто висит на globalThis)
  if (typeof globalThis !== "undefined") {
    globalThis.__spicyPc = {
      cfg: CFG,
      mqtt: function () { return mqtt; },
      handleCommand: handleCommand,
      playerState: playerState,
      resolveUri: resolveUri,
      topicCmd: TOPIC_CMD,
      topicStatus: TOPIC_STATUS,
    };
  }
})();
