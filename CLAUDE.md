# CLAUDE.md

## Reading the TFT board from the phone

The Android app (this repo) recognises the player's own **board (4 rows × 7 hexes)** and **bench (9 slots)**
with a small on-device classifier and serves it to Claude Code through the same "locked link" as
Claude-Code-Bridge-ADB: 127.0.0.1-only server → localhost.run tunnel → current URL published (HMAC-signed)
under a secret ntfy.sh topic → every request HMAC-SHA256 signed with a password that is never sent.

Env vars come from *Cài đặt → Cầu nối Claude Code → Sao chép cho Claude Code*:
`TFT_BRIDGE_ID`, `TFT_BRIDGE_PASSWORD`, optional `TFT_BRIDGE_URL`.

```bash
python3 tools/tft_bridge.py ping            # always first: capture on? model? calibrated?
python3 tools/tft_bridge.py state           # last board JSON (auto-scan every 3 s while the overlay is on)
python3 tools/tft_bridge.py scan            # recognise now
python3 tools/tft_bridge.py watch 5         # stream changes
python3 tools/tft_bridge.py screenshot s.jpg
```

- Exit 1 with `-7`: overlay is off (it owns the screen capture). `-8`: no model / not calibrated / no scan yet.
- Board JSON: `board[]` `{slot, row 1..4 (1 = nearest the opponent), col 1..7 (1 = left), unit, stars?, conf}`,
  `bench[]` `{slot, col 1..9, unit, stars?, conf}`. Empty slots are omitted; `unit: "unknown"` + `guess` below 0.55.
- Network for Claude Code on the web: allow `ntfy.sh`, `*.lhr.life`, `raw.githubusercontent.com`.

## Calibration

Normally done on the phone (overlay → *Hiệu chỉnh*, 10 taps). Claude Code can also do it: take a
`screenshot`, find the centres of the leftmost/rightmost hex of each own board row (row 1 = the row
nearest the opponent) and of bench slots 1 and 9, normalise to 0..1 of the screenshot, then
`calibrate layout.json` with `{"rows": [[[x,y],[x,y]], ×4], "bench": [[x,y],[x,y]]}`.

## Training the model (no dataset ships with the app)

1. During games: `tft_bridge.py crops data/raw/<n>` (37 crops per call; vary stages, units, star levels,
   items, augments, boards/arenas).
2. Label: `tools/dataset.py sheet data/raw/<n> sheet.png` and look at the sheet, then write the CSV
   (`dataset.py template` → fill `label`): `empty`, the unit name, or `Name_2` for a 2-star unit.
   Keep spelling consistent. Use `skip` for crops you cannot tell (units half hidden, drag in progress).
3. `dataset.py apply labels.csv data/dataset` → `dataset.py stats data/dataset` (aim ≥ 30 crops per label,
   many more `empty`).
4. `pip install tensorflow pillow && python3 tools/train_classifier.py data/dataset models/` →
   `models/unit.tflite` (~1 MB) + `labels.txt`, prints both SHA-256.
5. Commit `models/` and push, then `tft_bridge.py install-model <raw URL unit.tflite> <sha> <raw URL labels.txt> <sha> <version>`.
   The phone downloads over HTTPS and refuses a file whose SHA-256 differs from the signed command.

Model contract (`UnitClassifier.kt`): input float32 `[1,S,S,3]` RGB raw 0..255, output softmax `[1,N]` in
`labels.txt` order; label `empty` is required.

## Development

- Kotlin + Compose app in `app/`. UI strings are Vietnamese; code, comments, logs and anything Claude Code
  reads are English.
- Bridge code in `app/.../bridge/` is ported from Claude-Code-Bridge-ADB (`Crypto`, `LocalServer`, `Net`,
  `Pointer`, `Tunnel`). If the protocol changes, update `BridgeApi.kt` and `tools/tft_bridge.py` together.
- Tests: `./gradlew testDebugUnitTest` (`BridgeEndToEndTest` runs the real `tools/tft_bridge.py`, needs python3).
