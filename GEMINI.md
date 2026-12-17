# BigInk Workspace Rules

## Declarative Device Config
- Whenever a phone setting or BigInk preference is changed on the device (and is writable over adb), declare it in `device/hibreak.toml` (and wire support into `device/phone` if needed) automatically rather than leaving it as imperative device-only state.
