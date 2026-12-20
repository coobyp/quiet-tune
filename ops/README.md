# Builder (runs on 9101)

- Script: `~/quiet-tune-builder/build.sh`
- Timer: `systemctl --user status quiet-tune-build.timer` (every 2 min)
- Log: `~/.local/state/quiet-tune-build.log`
- Signing key: `~/.keys/quiettune.jks` + `~/.keys/quiettune.pass` (never commit these)
- Publishes to the coobyp.com repo (GitHub Pages): `quiet-tune/QuietTune.apk` and `quiet-tune/update.json`

A failed build is logged and skipped; the next push tries again. The phone keeps the last good version.
