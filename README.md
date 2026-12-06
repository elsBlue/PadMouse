# PadMouse

Use a PS4 DualShock 4 (or any Android-compatible gamepad) as a mouse on a non-rooted Android phone.
The left stick moves an on-screen pointer and the buttons tap, go back, and scroll.

- Min Android 8.0 (API 26), target API 34
- No root, no ADB: works through an Accessibility Service
- Download the APK from [Releases](../../releases)

## Setup

1. **Pair the DS4 over Bluetooth**: hold **SHARE + PS** until the light bar flashes quickly,
   then on the phone open *Settings → Bluetooth → Pair new device* and pick **Wireless Controller**.
   (USB OTG also works.)
2. Install the APK (allow "install unknown apps" if asked) and open **PadMouse**.
3. Tap **Open Accessibility settings** → *Installed / Downloaded apps* → **PadMouse** → turn it on.
   On Android 13+, if the toggle is greyed out for a sideloaded app: *Settings → Apps → PadMouse →
   ⋮ → Allow restricted settings*, then try again.
4. A pointer appears in the middle of the screen. The app screen shows the last gamepad input it saw,
   which is handy for checking that the controller is detected.

## Controls

| DS4 button | Action |
|---|---|
| Left stick | Move pointer |
| L2 (hold) | Slow / precise pointer |
| Cross ✕ / R2 | Tap at pointer (hold ✕ = long press) |
| Square □ | Long press |
| Circle ○ | Back |
| Triangle △ | Home |
| Right stick / D-pad | Scroll (swipe gestures at the pointer) |
| L1 / R1 | Swipe to previous / next page |
| OPTIONS | Recent apps |
| SHARE | Notifications |
| R3 | Center pointer |
| L3 | Pause / resume PadMouse (use the pad normally in games) |

Pointer speed and scroll distance are adjustable in the app; there is also an on/off switch.

## How it works

- Buttons are read with accessibility key-event filtering (`onKeyEvent`).
- Android delivers joystick (analog stick) motion only to the focused window, so PadMouse adds a
  1×1 px focusable, non-touchable accessibility overlay that receives the stick events while touches
  still go to the app underneath. On Android 14+ it also requests joystick events directly
  (`motionEventSources`) and drops that window once they arrive.
- Taps and swipes are injected with `dispatchGesture` at the pointer position.

## Known limitations

- While active, PadMouse holds input focus for the gamepad, so a hardware keyboard may not type into
  apps. Press L3 or use the switch to pause.
- The DS4 touchpad is handled by Android itself (on many phones it already acts as a touchpad);
  PadMouse does not remap it.
- Gestures are taps/swipes, not real mouse events: no hover, and drag-and-drop is not supported yet.
- Games that read the controller directly will not see it while PadMouse is active (use L3).

## Build

```bash
./gradlew assembleDebug   # JDK 17 + Android SDK (platform 35)
```

CI builds the debug APK on every push (see Actions artifacts).
