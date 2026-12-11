# Ksra Launcher

A small, fast Android home screen in the spirit of Niagara: one vertical alphabetical
list of your apps, instant search, favorites pinned on top, light and dark themes.

Built with framework APIs only (no AndroidX, no third-party libraries), so the APK is
tiny and there is very little that can go wrong at runtime.

## What v1 does

- Home screen replacement (`HOME` intent), never sets itself as default on its own
- All launchable apps in one vertical list with letter headers
- Instant search that filters as you type (Arabic letter variants folded, so "اس" finds "أس")
- Favorites pinned at the top; long-press any app to add or remove one
- Long-press menu: open, favorite, app info, uninstall
- Clock and date header, hides itself while you search
- Light / dark / follow-system theme
- Package install, removal and update are picked up live, no restart needed

## What it does not do yet

Embedded notifications in the list, music widget, gestures, icon packs, folders,
per-app renaming, dock.

## Build

The APK is built by GitHub Actions on every push to `main` and attached to the
`v1.0` release. Nothing needs to be installed locally.

## Install

1. Download `ksra-launcher-v1.0.apk` from the release page.
2. Open it; allow installs from the browser if Android asks.
3. Press Home and pick **Ksra Launcher**, then **Always**.
4. To go back: Settings → Apps → Default apps → Home app → pick the old launcher.
