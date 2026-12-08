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
| host → viewer | `{"t":"auth_ok","v":..,"info":{"name","monitors","version","control":false}}` | |
| host → viewer | `{"t":"auth_fail","v":..,"reason"?:"locked"}` | relay then closes with code 4001. 5 wrong tries in 5 min locks |
| viewer → host | `{"t":"set","w":1280,"q":60,"fps":8,"mon":0,"audio":true,"ar":24000,"ach":2}` | max width, JPEG quality, fps cap, monitor, sound |
| viewer → host | `{"t":"ack"}` | sent after each video frame is shown (flow control: host keeps ≤2 frames in flight) |
| host → viewers | `{"t":"note","msg":"..."}` | e.g. screen locked |
| relay → host | `{"t":"join","v":..}` / `{"t":"leave","v":..}` | viewer connected / left |
| any → relay | `{"t":"ping"}` → `{"t":"pong"}` | keepalive |
| viewer → host | `{"t":"input",...}` | reserved for mouse/keyboard control (not implemented yet) |

## Binary messages (host → viewers)

- Video: `[0x01][u16 width][u16 height][i16 cursorX][i16 cursorY]` + JPEG. Cursor is in frame pixels, −1 when off-screen.
- Audio: `[0x02][u8 channels][u32 sampleRate]` + G.711 µ-law samples, interleaved, ~60 ms per packet.

All integers big-endian.
