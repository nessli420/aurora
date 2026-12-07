# Build Aurora with Nix

Run these commands from the Aurora checkout root on x86-64 Linux:

```sh
nix build
nix run
nix flake check
```

The package compiles the desktop app and native audio libraries, then installs
the Compose distribution, desktop entry, and icon. The package build runs the
shared core unit tests. Nix pins downloads by hash, and Gradle cannot fetch
unknown dependencies during the build.

## Develop on Linux

```sh
nix develop

aurora-build-linux
```

The builder uses this checkout's Gradle wrapper and writes the desktop
distribution to `desktop/build/compose/binaries/main/app/Aurora`. The shell
builds can use the network. On NixOS, use `nix run` rather than launching the
unpatched distribution.

## Build an Android debug APK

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

Run `nix run .#update-gradle-deps` after changing Gradle dependencies. The
Nixpkgs Gradle hook records the artifacts needed for the desktop package and
core tests in `nix/gradle-deps.json`. Run `nix flake check` before committing
the updated lockfile.
