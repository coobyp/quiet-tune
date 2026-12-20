# Quiet Tune

Android app for tinnitus "notched music" listening.

1. **Find it:** tuning knob to match the tinnitus sound (static band or tone, per ear).
2. **Fine-tune:** blind A/B/C staircase (octave check, then 1/6 to 1/48 octave, then static width). Keeps the median of the last 5 matches.
3. **My music:** cuts a band around the matched frequency out of picked songs (12 cascaded notches, about -30 dB across the band) and saves AAC copies to Music/Quiet Tune. Built-in shuffle player with a 2 h/day counter.

## Auto-update
Every push to `main` is built and signed on 9101 (`~/quiet-tune-builder/build.sh`, user timer `quiet-tune-build`)
and published to https://coobyp.com/quiet-tune/ (`QuietTune.apk` + `update.json`).
The app checks on open and every 6 hours and installs newer versions itself.
Version = 1.(commit count), so just commit and push.

The signing key is on 9101 in `~/.keys` and is never committed. Lose it and installed copies can't be updated.
