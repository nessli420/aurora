# Build Aurora with Nix

Use Nix with `nix-command` and `flakes` enabled. Run these commands from the Aurora checkout root on x86-64 Linux:

```sh
nix build
nix run
nix flake check
```

The package compiles the desktop app and native audio libraries, then installs
the Compose distribution, desktop entry, and icon. The package build uses the
locked Nixpkgs Gradle and runs the shared core unit tests. Gradle dependencies
come from the hashes in `nix/gradle-deps.json`.

`nix flake check` also validates the installed desktop entry and starts the
packaged app on a virtual X display. It checks that the Aurora window opens.
It does not test playback or require audio hardware. The Nix desktop workflow
runs this check on pull requests without installing the Android SDK.

## Run the published Linux release

Run `nix run .#aurora-release` to launch the upstream AppImage without
compiling Aurora. This package pins [V4.1.0](https://github.com/nessli420/aurora/releases/tag/V4.1.0)
and its archive hash in `nix/release.nix`. It does not include checkout edits.
Use bare `nix run` to test those edits.

## Develop on Linux

```sh
nix develop
aurora-build-linux
```

The builder uses this checkout's Gradle wrapper and writes the desktop
distribution to `desktop/build/compose/binaries/main/app/Aurora`. The shell
builds can use the network. On NixOS, use `nix run` rather than launching the
unpatched distribution.

Run `nix fmt` from the checkout root to format the Nix files. CI runs
`nix fmt -- --ci` and fails if formatting changes a file.

## Build an Android debug APK (experimental)

After reviewing the [Android SDK license](https://developer.android.com/studio/terms),
opt in for this shell invocation:

```sh
env NIXPKGS_ALLOW_UNFREE=1 NIXPKGS_ACCEPT_ANDROID_SDK_LICENSE=1 nix develop --impure .#android

aurora-build-android
```

The builder writes the locally signed debug APK to `app/build/outputs/apk/debug/`.
A debug APK cannot replace a release signed with a different key. The Android
build was not tested with the licensed SDK. Use a native Windows or Mac host
for upstream installers on those platforms.

## Refresh Gradle dependencies

From the checkout root, run `nix run .#update-gradle-deps` after changing
Gradle dependencies. This step requires network access and Bubblewrap. The
Nixpkgs Gradle hook records the artifacts needed for the desktop package and
core tests in `nix/gradle-deps.json`. Run `nix flake check` before committing
the updated lockfile.
