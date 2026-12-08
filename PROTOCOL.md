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
| viewer → host | `{"t":"auth","pw":"..."}` | relay adds `"v"` |
| host → viewer | `{"t":"auth_ok","v":..,"info":{"name","monitors","version","control":false,"cam":bool,"mic":bool}}` | `cam`/`mic`: PC has a webcam / microphone the viewer may turn on |
| host → viewer | `{"t":"auth_fail","v":..,"reason"?:"locked"}` | relay then closes with code 4001. 5 wrong tries in 5 min locks |
| viewer → host | `{"t":"set","w":1280,"q":60,"fps":8,"mon":0,"audio":true,"ar":24000,"ach":2,"mic":false,"cam":false,"camw":640,"camq":50,"camfps":10}` | screen width/quality/fps/monitor + system sound, plus optional PC `mic` and `cam` (with their own size/quality/fps). Both default off. |
| viewer → host | `{"t":"ack"}` | sent after each video frame is shown (flow control: host keeps ≤2 frames in flight) |
| host → viewers | `{"t":"note","msg":"..."}` | e.g. screen locked |
| relay → host | `{"t":"join","v":..}` / `{"t":"leave","v":..}` | viewer connected / left |
| any → relay | `{"t":"ping"}` → `{"t":"pong"}` | keepalive |
| viewer → host | `{"t":"input",...}` | reserved for mouse/keyboard control (not implemented yet) |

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
