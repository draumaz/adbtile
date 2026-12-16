---
name: adbtile-release
description: Build the signed R8 release APK for ADB Tile, publish a GitHub Release with notes comparing changes since the previous version, and install and verify the release on the developer's Pixel Watch. Use when cutting/publishing a new version, building release APKs, or installing R8 builds on the Pixel Watch.
---

# ADB Tile Release

Build the R8-minified Wear OS release, publish a GitHub Release with notes comparing changes since the previous release, and install the release on the developer's Pixel Watch.

### Preconditions

- Clean default branch synced with `origin` (`git status --short --branch`, normally `main`), on JDK 17. ADB Tile is a Wear OS tile app (with a small launcher activity) and a single `:app` module — there is no phone app or companion to build.
- `app/build.gradle.kts` has the next `versionCode` (+1) and matching `versionName`.
- Release signing: `app/build.gradle.kts` reads the gitignored `keystore.properties` at the repo root and signs the release with it; without that file the release is left unsigned. Ensure `keystore.properties` exists before publishing and never commit it or its passwords.
- `gh` is authenticated for the repo (`gh auth status`) and `adb` sees the watch (`adb devices -l`).

### 1. Build the release APK

```bash
./gradlew :app:assembleRelease
```

This runs `minifyReleaseWithR8`, resource shrinking and `lintVitalRelease`.

Output: `app/build/outputs/apk/release/app-release.apk`

### 2. Verify the APK signature

```bash
APKSIGNER=$(ls -d ~/Android/Sdk/build-tools/*/apksigner | sort -V | tail -1)
"$APKSIGNER" verify --print-certs app/build/outputs/apk/release/app-release.apk | grep -E "certificate SHA-256|DN"
```

### 3. Stage the release asset

Match the existing naming (`adbtile-<version>-release.apk`):

```bash
VERSION=1.0.0    # versionName from app/build.gradle.kts
mkdir -p dist
cp app/build/outputs/apk/release/app-release.apk "dist/adbtile-${VERSION}-release.apk"
```

### 4. Tag and publish the GitHub Release

Inspect what changed since the previous release tag so the notes summarise the delta honestly:

```bash
PREV=1.0.0      # previous release tag (`git tag --sort=-creatordate | head -1` or `gh release list -L 3`)
git log --oneline "${PREV}..HEAD"
```

Write the release notes to a temp file (e.g. `/tmp/opencode/release-notes-${VERSION}.md`). ADB Tile notes start with `# ADB Tile <version>` and a short summary of what the tile does, followed by sections for new features and fixes, plus a `### Downloads` section listing `adbtile-${VERSION}-release.apk`. For the first release describe the initial feature set.

Releases use bare tags (`1.0.0`) and the version as title:

```bash
git tag "$VERSION"
git push origin "$VERSION"
gh release create "$VERSION" \
  "dist/adbtile-${VERSION}-release.apk" \
  --title "$VERSION" \
  --notes-file "/tmp/opencode/release-notes-${VERSION}.md" \
  --latest
```

Verify the release and its asset (`isLatest` is not a valid `--json` field):

```bash
gh release view "$VERSION" --json tagName,name,isPrerelease,isDraft,publishedAt,url,assets
gh release list -L 3
```

### 5. Install the R8 release on the Pixel Watch

Discover the serial from `adb devices -l` by model (`Google_Pixel_Watch_2`) — serials change between sessions. The release package id is `xyz.draumaz.adbtile` and the launcher activity is `xyz.draumaz.adbtile/.MainActivity`:

```bash
WATCH=adb-39301RTJWNDEE7-kxlpmB._adb-tls-connect._tcp

adb -s "$WATCH" install -r "dist/adbtile-${VERSION}-release.apk"
adb -s "$WATCH" shell am start -n xyz.draumaz.adbtile/.MainActivity
adb -s "$WATCH" shell dumpsys package xyz.draumaz.adbtile | grep -m2 -E "versionCode|versionName"
```

Confirm on the device:

- Install prints `Success`.
- `dumpsys package` shows the new `versionCode` and `versionName` (no `-debug` suffix).
- The app launches (`pidof xyz.draumaz.adbtile` non-empty) and R8 output renders correctly; verify the tile service and `DebugSessionService` are still present before announcing success.

### 6. Commit follow-up docs

If this skill or other docs were edited after tagging, commit and push them on `main` without moving the release tag. Keep `dist/` and the local `release/` folder untracked/uncommitted (build artifacts).

### Gotchas

- Release builds are minified + shrunk; verify R8 output on device (launch and check logcat) before announcing success — the tile service, receiver and foreground service are the kind of code R8 can strip.
- Debug builds use package id `xyz.draumaz.adbtile.debug`; release uses `xyz.draumaz.adbtile`.
- Never commit `keystore.properties` or any signing keystore/passwords.
