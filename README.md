# TanawPC

Tingnan (at pakinggan) ang screen ng Windows PC mo mula sa phone, kahit nasa ibang lugar ka.

```
 Windows PC (TanawPC.exe, background)  ──wss──▶  Relay (Cloudflare, libre)  ◀──wss──  Phone (browser ngayon, APK sunod)
```

- **host/**: ang Windows program (Go, isang `.exe`, walang installer, walang admin).
  - Tumatakbo sa background, walang tray icon. Makikita at mapapatay sa Task Manager bilang "TanawPC". Walang popup.
  - Kusang nagbubukas pag nag-login ka sa Windows, at kusang nagre-reconnect pag nagising mula sa sleep o nagpalit ng Wi-Fi.
  - Nagse-stream lang ng screen at tunog **habang may nanonood** (nagiging pula ang icon), kaya tipid sa data at CPU.
  - Kusang nag-a-update mula sa GitHub Releases (sinusuri ang SHA-256 bago palitan).
- **relay/**: Cloudflare Worker + Durable Object na nagpapasa ng data sa pagitan ng PC at phone. Ito rin ang nagse-serve ng web viewer.
- **app/**: ang Android app (Kotlin + Jetpack Compose). List ng mga PC, scan-to-connect via QR, auto-rotate/landscape, screenshot (naka-save sa Pictures/TanawPC), at auto-update mula GitHub Releases.
- **PROTOCOL.md**: listahan ng mga mensahe (para sa APK at sa remote control mamaya).

## Paano gamitin

1. I-download ang `TanawPC.exe` sa [Releases](../../releases/latest) at i-double-click sa PC. Kokopyahin nito ang sarili sa
   `%LOCALAPPDATA%\Programs\TanawPC` at bubukas ang window ng TanawPC.
2. Sa window ng TanawPC (buksan ulit anumang oras gamit ang TanawPC shortcut sa Start/Desktop): i-click ang **Ipakita ang QR code**: nasa ilalim ng QR ang **PC ID** at **Password** (may Kopyahin button). Para buksang muli ang window kahit nakatago, pindutin ang **Ctrl** at i-type ang **5253** (mababago ang sequence sa window).
3. Sa phone, buksan ang relay URL (hal. `https://tanaw-relay.<pangalan-mo>.workers.dev`), ilagay ang ID at password, Kumonekta.
   Natatandaan ito ng phone, kaya sa susunod diretso na.

4. **Login:** pagbukas ng window ng TanawPC sa PC, gagawa ka muna ng username at password (o sa phone, sa unang connect). Hihingin ito tuwing bubuksan ang window bago makita ang QR code at mga setting. Bawat bagong phone o browser ay hihingan nito, kaya hindi sapat ang QR lang. Isang beses lang ito sa bawat device (hanggang 90 araw na hindi nagamit, o hanggang mag-**Log out**).
   Nakalimutan? Sa window ng TanawPC sa PC: **I-reset ang login** (dalawang click), tapos gumawa ulit ng bago sa susunod na connect.

Mga limitasyon ngayon: tinitingnan lang (walang mouse/keyboard control pa), at gumagana pagkatapos mag-login sa Windows
(hindi sa lock/login screen). Hindi pa naka-code-sign ang `.exe`, kaya sa unang bukas baka lumabas ang SmartScreen:
"More info" → "Run anyway".

## Setup ng relay (isang beses lang)

1. Gumawa ng libreng account sa <https://dash.cloudflare.com/sign-up>.
2. My Profile → API Tokens → Create Token → template **Edit Cloudflare Workers** → Create. Kopyahin ang token.
3. Kopyahin din ang **Account ID** (nasa Workers & Pages overview, kanang bahagi).
4. Dito sa repo: Settings → Secrets and variables → Actions → New repository secret:
   `CLOUDFLARE_API_TOKEN` at `CLOUDFLARE_ACCOUNT_ID`.
5. Patakbuhin ang workflow **Relay deploy (Cloudflare)**. Nasa summary ang relay URL.
6. Settings → Secrets and variables → Actions → **Variables** → `RELAY_URL` = ang URL na iyon.

## Paglabas ng bagong bersyon

Palitan ang numero sa `host/VERSION` (hal. `0.1.0` → `0.1.1`) at i-push sa `main`. Gagawa ang CI ng GitHub Release na may EXE at APK, at
kusang mag-a-update ang mga PC (at phone) sa loob ng mga 6 na oras (o agad, gamit ang "Mag-check ng update" sa window ng TanawPC).

## Android app

**PC-to-PC:** sa PC na pang-kontrol, buksan ang **TanawPC Viewer** (shortcut sa Desktop/Start, o "Kontrolin ang ibang PC" sa window ng TanawPC) — sariling window ito, hindi browser. Kung pang-kontrol lang ang PC at ayaw mong maging host ito, i-download ang `TanawViewer.exe` at i-double-click lang (walang install).

I-download ang `TanawPC.apk` sa [Releases](../../releases/latest) at i-install (kailangan payagan ang "Install unknown apps" para sa browser/files app). Sa app: i-scan ang QR ("Ipakita ang QR code" sa window ng TanawPC), o idagdag ang ID + password nang manu-mano. Auto-update ito gaya ng EXE.

Signing (para sa CI): idagdag sa repo secrets ang `SIGNING_KEYSTORE_B64` (base64 ng keystore) at `SIGNING_PASSWORD`. Kung wala, lalaktawan ang APK pero gagawin pa rin ang EXE release.

## Development

```sh
# relay + viewer, lokal
cd relay && npm ci && npx wrangler dev
# host sa Linux na may test pattern at test beep (walang tray)
cd host && TANAW_FAKE_SCREEN=1 go run . --headless --relay http://127.0.0.1:8787
# Windows build
cd host && GOOS=windows go build -ldflags "-H windowsgui" -o TanawPC.exe .
# Android (needs Android SDK + JDK 17+)
./gradlew :app:assembleDebug
```
