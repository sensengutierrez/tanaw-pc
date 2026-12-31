# TanawPC protocol (v1)

WebSocket endpoints on the relay:

- Host (PC): `wss://RELAY/ws/host/<id>?key=<hostKey>`. The first host to use an ID stores `sha256(hostKey)`; later hosts with another key get HTTP 403.
- Viewer: `wss://RELAY/ws/view/<id>`. Up to 4 viewers per PC.

The password is checked by the **PC**, not the relay. The relay only forwards frames to a viewer after the PC answered `auth_ok` for it.

## Text messages (JSON)

| From → to | Message | Meaning |
|---|---|---|
| relay → viewer | `{"t":"hello","v":"<vid>","host":"online"\|"offline"}` | on connect |
| relay → viewer | `{"t":"status","host":"online"\|"offline"}` | PC came/went; on `online` the viewer sends `auth` again |
| viewer → host | `{"t":"auth","pw":"...","login":1, ...}` | relay adds `"v"`. `pw` is the pairing password from the QR. `login:1` = this viewer can show the login screen; see "Login" for the extra fields |
| host → viewer | `{"t":"login","v":..,"mode":"setup"\|"signin","error"?}` | pairing password was right, but the account login is still needed. The socket stays open; the viewer sends `auth` again |
| viewer → host | `{"t":"logout"}` | forget this device's token |
| host → viewer | `{"t":"auth_ok","v":..,"info":{"name","monitors","version","control":bool,"cam":bool,"mic":bool}}` | `"login":bool` (an account exists) and, right after signing in, `"token"` are next to `info`. `control`: PC accepts remote mouse/keyboard. `cam`/`mic`: PC has a webcam / microphone the viewer may turn on |
| host → viewer | `{"t":"auth_fail","v":..,"reason"?:"locked"\|"login"\|"logout"}` | relay then closes with code 4001. 5 wrong tries in 5 min locks |
| viewer → host | `{"t":"set","w":1280,"q":60,"fps":8,"mon":0,"audio":true,"ar":24000,"ach":2,"mic":false,"cam":false,"camw":640,"camq":50,"camfps":10}` | screen width/quality/fps/monitor + system sound, plus optional PC `mic` and `cam` (with their own size/quality/fps). Both default off. |
| viewer → host | `{"t":"ack"}` | sent after each video frame is shown (flow control: host keeps ≤2 frames in flight) |
| host → viewers | `{"t":"note","msg":"..."}` | e.g. screen locked |
| relay → host | `{"t":"join","v":..}` / `{"t":"leave","v":..}` | viewer connected / left |
| any → relay | `{"t":"ping"}` → `{"t":"pong"}` | keepalive |
| viewer → host | `{"t":"input","a":...}` | remote control; only honoured for an authed viewer while the PC has control enabled (see below) |
| viewer → host | `{"t":"chat","msg":"..."}` | shows a visible popup on the PC (for an authed viewer). It is a message to whoever is at the PC, not a hidden channel. |

## Login (v0.39.0)

Two steps, both checked by the PC: the pairing password (`pw`, in the QR code),
then the owner's account. The relay forwards nothing but `auth` from a viewer,
and no frames to it, until the PC answers `auth_ok`.

| `auth` fields besides `pw` and `login:1` | Result |
|---|---|
| none, no account yet | `login` / `setup` |
| `user`, `pass`, `new:true` | creates the account, then `auth_ok` + `token`. Every other viewer is dropped with `auth_fail` reason `login` |
| none, account exists | `login` / `signin` |
| `user`, `pass` | `auth_ok` + `token`, or `login` with `error` |
| `token` | `auth_ok`, or `login` with `error:"expired"` |

`error`: `bad`, `locked` (5 wrong logins in 5 min; valid tokens still work),
`expired`, `exists`, `invalid` (username 3-32 characters, password 8-128), `save`.

- The PC stores the password as PBKDF2-HMAC-SHA256 (600,000 rounds, random salt)
  and each token as its SHA-256. Viewers store only the token, never the password.
- A token lasts 90 days from its last use; the 20 most recent devices are kept.
- `auth_fail` reason `login`: the account was created or reset, so reconnect and
  ask again. A viewer without `login:1` gets it whenever an account exists.
- Resetting is possible only in the TanawPC window on the PC.
- `user`/`pass` cross the relay inside TLS, like `pw`; the relay does not store them.

## Remote control (`input`)

Sent viewer → host. The PC applies these as real mouse/keyboard input (Win32
`SendInput`) **only** while the owner leaves control enabled (tray toggle; the
state is reported as `control` in `auth_ok`) and only from an authenticated
viewer. `x`/`y` are a 0..1 fraction of the watched monitor; the PC maps them
back to that monitor's pixels.

| `a` | Fields | Meaning |
|---|---|---|
| `move` | `x`,`y` | move the pointer |
| `click` | `x`,`y`,`b`? | move then click (`b` = `left` default / `right` / `middle`) |
| `double` | `x`,`y`,`b`? | move then double-click |
| `down` / `up` | `x`,`y`,`b`? | move then press / release a button (for drags) |
| `scroll` | `dy`,`dx` | mouse wheel, in WHEEL_DELTA units (±120 per notch) |
| `text` | `s` | type a Unicode string |
| `key` | `k`,`mods`?,`down`? | a named key (`enter`,`backspace`,`tab`,`escape`,`space`,`delete`,arrows,`f1`-`f12`) or a single character. `mods` (list of `ctrl`/`alt`/`shift`/`win`) wraps a tap for combos. `down` (bool) presses/releases without auto-release, for held keys. |

## Binary messages (host → viewers)

- Video: `[0x01][u16 width][u16 height][i16 cursorX][i16 cursorY]` + JPEG. Cursor is in frame pixels, −1 when off-screen.
- Audio (system sound): `[0x02][u8 channels][u32 sampleRate]` + G.711 µ-law samples, interleaved, ~60 ms per packet.
- Webcam: `[0x03][u16 width][u16 height]` + JPEG. Sent only while the viewer turned the camera on.
- Microphone: `[0x04][u8 channels][u32 sampleRate]` + G.711 µ-law. Same shape as `0x02`; sent only while the viewer turned the mic on.

All integers big-endian.

While the webcam or microphone is streaming, the PC shows a persistent on-screen
badge and a red tray state the whole time, so anyone at the PC can see it is
active. There is no hidden or indicator-free capture mode. Windows' own
camera/microphone privacy settings still apply: if desktop-app access is off,
the PC reports no camera/mic.

### Input feedback (v0.27.0)

After a key or click `input` (not moves/scrolls), at most about once a second, the host
replies `{"t":"inputinfo","fg":"<focused window title>","block":"","admin":false}`.
`block` is `"locked"` (lock/sign-in screen), `"admin"` (the focused app is elevated and
TanawPC is not, so Windows drops the input), `"off"` (remote control switched off in the
tray), or `""`. Game pad keys are sent as `{"a":"key","k":..,"down":bool,"game":true}`.
