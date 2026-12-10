// TanawPC relay: a Cloudflare Worker + one Durable Object ("room") per PC.
//
//   PC (host)    --wss--> /ws/host/<id>?key=<hostKey>
//   phone/viewer --wss--> /ws/view/<id>
//
// The relay never sees the PC password check result on its own: it forwards the
// viewer's "auth" message to the host, and only after the host answers
// "auth_ok" does this viewer start receiving screen frames.
// See ../../PROTOCOL.md for the message list.

const ID_RE = /^[0-9]{9}$/;
const MAX_VIEWERS = 4;

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const m = url.pathname.match(/^\/ws\/(host|view)\/([0-9]+)$/);
    if (m) {
      if (request.headers.get("Upgrade") !== "websocket") {
        return new Response("Expected WebSocket", { status: 426 });
      }
      if (!ID_RE.test(m[2])) return new Response("Bad ID", { status: 400 });
      const stub = env.ROOM.get(env.ROOM.idFromName(m[2]));
      return stub.fetch(request);
    }
    if (url.pathname === "/api/health") {
      return Response.json({ ok: true, app: "tanaw-relay" });
    }
    return env.ASSETS.fetch(request);
  },
};

async function sha256hex(s) {
  const buf = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function send(ws, obj) {
  try {
    ws.send(typeof obj === "string" ? obj : JSON.stringify(obj));
  } catch (_) {}
}

export class Room {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.env = env;
    // Answer app-level keepalive pings automatically, even while the Durable
    // Object is hibernating. This keeps host and viewer sockets healthy under
    // load and stops the host falsely deciding the link is dead and reconnecting
    // (which briefly shows "PC offline" to the phone).
    try {
      this.ctx.setWebSocketAutoResponse(
        new WebSocketRequestResponsePair(
          JSON.stringify({ t: "ping" }),
          JSON.stringify({ t: "pong" }),
        ),
      );
    } catch (_) {}
  }

  host(except) {
    return this.ctx.getWebSockets("host").find((w) => w !== except && w.readyState === 1) || null;
  }

  viewers(except) {
    return this.ctx.getWebSockets("view").filter((w) => w !== except && w.readyState === 1);
  }

  async fetch(request) {
    const url = new URL(request.url);
    const role = url.pathname.startsWith("/ws/host/") ? "host" : "view";
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);

    if (role === "host") {
      const key = url.searchParams.get("key") || "";
      if (key.length < 32) return new Response("Missing key", { status: 401 });
      // The first PC that uses an ID owns it: later hosts must present the same key.
      const keyHash = await sha256hex(key);
      const owner = await this.ctx.storage.get("ownerKeyHash");
      if (owner && owner !== keyHash) {
        return new Response("This ID belongs to another PC", { status: 403 });
      }
      if (!owner) await this.ctx.storage.put("ownerKeyHash", keyHash);

      for (const old of this.ctx.getWebSockets("host")) {
        try { old.close(4000, "replaced by a new connection"); } catch (_) {}
      }
      this.ctx.acceptWebSocket(server, ["host"]);
      server.serializeAttachment({ role: "host" });
      for (const v of this.viewers()) {
        const a = v.deserializeAttachment();
        a.authed = false;
        v.serializeAttachment(a);
        send(v, { t: "status", host: "online" });
        send(server, { t: "join", v: a.vid });
      }
    } else {
      if (this.viewers().length >= MAX_VIEWERS) {
        return new Response("Too many viewers", { status: 429 });
      }
      const vid = crypto.randomUUID().slice(0, 8);
      this.ctx.acceptWebSocket(server, ["view", "v:" + vid]);
      server.serializeAttachment({ role: "view", vid, authed: false });
      const h = this.host();
      send(server, { t: "hello", v: vid, host: h ? "online" : "offline" });
      if (h) send(h, { t: "join", v: vid });
    }
    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, msg) {
    const a = ws.deserializeAttachment() || {};
    if (a.role === "host") return this.fromHost(ws, msg);
    return this.fromViewer(ws, a, msg);
  }

  fromHost(ws, msg) {
    if (typeof msg !== "string") {
      // Screen frame: send to every viewer that passed the password check.
      for (const v of this.viewers()) {
        const a = v.deserializeAttachment();
        if (a && a.authed) {
          try { v.send(msg); } catch (_) {}
        }
      }
      return;
    }
    let m;
    try { m = JSON.parse(msg); } catch (_) { return; }
    if (m.t === "ping") return send(ws, { t: "pong" });
    if (!m.v) {
      // Broadcast note to all authed viewers (e.g. "screen locked").
      for (const v of this.viewers()) {
        if (v.deserializeAttachment()?.authed) send(v, msg);
      }
      return;
    }
    const target = this.ctx.getWebSockets("v:" + m.v)[0];
    if (!target) return;
    const ta = target.deserializeAttachment();
    if (m.t === "auth_ok") {
      ta.authed = true;
      target.serializeAttachment(ta);
    }
    send(target, msg);
    if (m.t === "auth_fail") {
      try { target.close(4001, "wrong password"); } catch (_) {}
    }
  }

  fromViewer(ws, a, msg) {
    if (typeof msg !== "string" || msg.length > 4096) return;
    let m;
    try { m = JSON.parse(msg); } catch (_) { return; }
    if (m.t === "ping") return send(ws, { t: "pong" });
    const h = this.host();
    if (!h) return send(ws, { t: "status", host: "offline" });
    // Before auth, only "auth" may pass through.
    if (!a.authed && m.t !== "auth") return;
    m.v = a.vid;
    send(h, m);
  }

  async webSocketClose(ws) {
    this.gone(ws);
  }

  async webSocketError(ws) {
    this.gone(ws);
  }

  gone(ws) {
    const a = ws.deserializeAttachment() || {};
    if (a.role === "host") {
      if (this.host(ws)) return; // a newer host connection already took over
      for (const v of this.viewers(ws)) {
        const va = v.deserializeAttachment();
        va.authed = false;
        v.serializeAttachment(va);
        send(v, { t: "status", host: "offline" });
      }
    } else if (a.role === "view") {
      const h = this.host(ws);
      if (h) send(h, { t: "leave", v: a.vid });
    }
  }
}
