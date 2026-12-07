{
  lib,
  stdenv,
  src,
  jdk21,
  gradle_8,
  cmake,
  pkg-config,
  alsa-lib,
  autoPatchelfHook,
  makeWrapper,
  runtimeLibraries,
}:
let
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
  inherit src version;

  nativeBuildInputs = [
    gradle
    cmake
    pkg-config
    autoPatchelfHook
    makeWrapper
  ];
  buildInputs = [
    alsa-lib
    stdenv.cc.cc.lib
  ]
  ++ runtimeLibraries;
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
    useBwrap = false;
  };

  installPhase = ''
    runHook preInstall
    mkdir -p "$out/lib" "$out/bin"
    cp -R desktop/build/compose/binaries/main/app/Aurora "$out/lib/aurora"
    install -Dm644 desktop/packaging/linux/aurora-Aurora.desktop "$out/share/applications/aurora.desktop"
    install -Dm644 desktop/packaging/aurora.png "$out/share/icons/hicolor/512x512/apps/aurora-Aurora.png"
    makeWrapper "$out/lib/aurora/bin/Aurora" "$out/bin/aurora" \
      --prefix LD_LIBRARY_PATH : ${
        lib.makeLibraryPath (
          [
            alsa-lib
            stdenv.cc.cc.lib
          ]
          ++ runtimeLibraries
        )
      }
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
