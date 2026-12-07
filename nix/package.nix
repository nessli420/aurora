{
  lib,
  stdenv,
  pkgs,
  jdk21,
  gradle_8,
  cmake,
  pkg-config,
  alsa-lib,
  autoPatchelfHook,
  makeWrapper,
}:
let
  runtimeLibraries = [
    alsa-lib
    stdenv.cc.cc.lib
  ]
  ++ import ./runtime.nix pkgs;
  javaHome = "${jdk21}/lib/openjdk";
  gradle = gradle_8.override { java = jdk21; };
  version = lib.removePrefix "versionName=" (
    lib.findFirst (lib.hasPrefix "versionName=") (throw "Missing versionName") (
      lib.splitString "\n" (builtins.readFile ../version.properties)
    )
  );
in
stdenv.mkDerivation (finalAttrs: {
  pname = "aurora";
  inherit version;
  src = lib.fileset.toSource {
    root = ../.;
    fileset = lib.fileset.unions [
      ../app
      ../core
      ../desktop
      ../docs/assets/aurora-paper.svg
      ../gradle
      ../LICENSE
      ../mac/src
      ../native
      ../build.gradle.kts
      ../gradle.properties
      ../settings.gradle.kts
      ../version.properties
    ];
  };

  nativeBuildInputs = [
    gradle
    cmake
    pkg-config
    autoPatchelfHook
    makeWrapper
  ];
  buildInputs = runtimeLibraries;
  dontUseCmakeConfigure = true;
  dontStrip = true;
  env.JAVA_HOME = javaHome;
  gradleFlags = [
    "-Paurora.desktopOnly=true"
    "-Pkotlin.compiler.execution.strategy=in-process"
    "--max-workers=4"
  ];
  gradleBuildTask = ":desktop:createDistributable :core:test";
  gradleUpdateTask = finalAttrs.gradleBuildTask;
  mitmCache = gradle.fetchDeps {
    inherit (finalAttrs) pname;
    pkg = finalAttrs.finalPackage;
    data = ./gradle-deps.json;
    # CMake's generated Makefiles invoke /bin/sh when probing the ALSA toolchain.
    bwrapFlags = "--symlink ${stdenv.shell} /bin/sh";
  };

  installPhase = ''
    runHook preInstall
    mkdir -p "$out/lib" "$out/bin"
    cp -R desktop/build/compose/binaries/main/app/Aurora "$out/lib/aurora"
    install -Dm644 LICENSE "$out/share/licenses/aurora/LICENSE"
    install -Dm644 desktop/packaging/linux/aurora-Aurora.desktop "$out/share/applications/aurora.desktop"
    install -Dm644 desktop/packaging/aurora.png "$out/share/icons/hicolor/512x512/apps/aurora-Aurora.png"
    makeWrapper "$out/lib/aurora/bin/Aurora" "$out/bin/aurora" \
      --prefix LD_LIBRARY_PATH : ${lib.makeLibraryPath runtimeLibraries}
    runHook postInstall
  '';

  meta = {
    description = "Music player for local files and music services";
    homepage = "https://github.com/nessli420/aurora";
    license = lib.licenses.asl20;
    mainProgram = "aurora";
    platforms = [ "x86_64-linux" ];
  };
})
