# Turbo Tails 2P — Android TV / Xgimi H3 Native Edition (`v2.0.0-native`)

Native Android **OpenGL ES 2.0** kart racing engine built for **Xgimi H3** (Android 8.0.0 / INUI, 3GB RAM) and Android TV projectors — **zero WebView, zero WebGL2**, with **2-Player Split-Screen** support.

## Download APK
- **[TurboTails-XgimiH3-v2.0.0-native.apk](./TurboTails-XgimiH3-v2.0.0-native.apk)** (`versionCode=200`, `versionName=2.0.0-native`, `minSdk=24`, `targetSdk=34`)

## Features (`v2.0.0-native`)
- **Pure OpenGL ES 2.0 Engine:** Runs natively on Android 8.0+ without relying on system WebView or WebGL2. Renders 3D at `1280x720` with a crisp `1080p` Canvas HUD overlay for smooth performance on 3GB RAM / Mali-G51.
- **2-Player Split-Screen + 1-Player + Grand Prix:** Switch between **Top / Bottom** and **Left / Right** split-screen layouts in the menu or Pause screen.
- **Original Assets:**
  - 6 animated kart+driver models (`Blaze`, `Bandit`, `Rusty`, `Pip`, `Mimi`, `Nibbles`) and 18 trackside/item `.ttmesh` models converted from `.glb`.
  - 4 tracks (`Coral Cove`, `Thunder Temple`, `Magma Peak`, `Sky Castle`) in `.tttrack` format.
  - 5 offline `.mp3` music tracks + synthesized `SoundPool` SFX.
- **Gameplay:** Drift & Hop mini-turbo, 3-bar Turbo meter, Ramps & Air Tricks, Coins, Item Boxes (`CHILI`, `ROCKET`, `SHIELD`, `STAR`, `BOLT`), AI racers, and 4-race Grand Prix scoring.

## Controls (Xgimi H3)
- **Xgimi Remote (1P or P1 in 1-Gamepad+Remote 2P):**
  - `◀ / ▶`: Steer (Auto-Gas enabled by default when no gamepad is attached to P1)
  - `OK`: Hop / Drift / Air Trick (and confirm in menus)
  - `▲`: Turbo Boost
  - `▼`: Use Item (or Brake)
  - `Back` / `Menu`: Pause / Back
- **Bluetooth / USB Gamepads:**
  - 2 Gamepads connected: Pad 1 → P1, Pad 2 → P2.
  - 1 Gamepad + Remote/Keyboard: Remote/Keyboard → P1, Gamepad → P2 (can swap in Pause menu).
  - `Stick / D-Pad`: Steer · `A / R2`: Gas · `B / L2`: Brake · `RB / X`: Drift · `Y`: Turbo · `LB`: Item · `Start`: Pause.
  - Generic USB pads ("Twin USB Joystick" / DragonRise, sending `BUTTON_1..12`) work out of the box:
    `✕(3) / R2(8)`: Gas · `○(2) / L2(7)`: Brake · `□(4) / R1(6)`: Drift · `△(1)`: Turbo · `L1(5)`: Item · `Start(10)`: Pause.
    With a twin USB adapter in 1-Player mode, both halves drive P1.
- **Controller setup (v2.1):** main-menu row **TAY CẦM** (or Pause → **CÀI NÚT TAY CẦM**) records one button
  (or trigger) per action — Gas, Brake, Drift, Turbo, Item, Pause — saved per controller model.
  On the TV remote: OK skips a step, BACK cancels; ◀ on the TAY CẦM row restores the defaults.
- **Racer preview (v2.1):** the title screen shows the selected racer's kart + driver on a 3D turntable and the
  demo camera follows that racer; moving to the P2 RACER row shows P2's pick.
- **Shared USB Keyboard (2P):**
  - **P1:** `W A S D` + `Space` (Drift) + `Left Shift` (Turbo) + `E` (Item)
  - **P2:** `Arrows` + `Enter` (Drift) + `Right Shift` (Turbo) + `Right Ctrl` (Item)

## Build from Source
Requires JDK 17 and Android SDK 34 (`compileSdk 34`, `minSdk 24`):
```bash
./gradlew assembleDebug
# or with local gradle:
gradle assembleDebug
```
