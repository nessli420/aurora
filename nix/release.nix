{
  lib,
  fetchurl,
  runCommand,
  unzip,
  appimageTools,
}:
let
  pname = "aurora-music";
  version = "4.1.0";
  archive = fetchurl {
    url = "https://github.com/nessli420/aurora/releases/download/V${version}/aurora-appimage.zip";
    hash = "sha256-g1l4pacCIKUrfjmNbN4t5OXoH5JGKaJfjEmk6k6BWxE=";
  };
  src = runCommand "${pname}-${version}.AppImage" { nativeBuildInputs = [ unzip ]; } ''
    unzip -p ${archive} Aurora-${version}-x86_64.AppImage > "$out"
    chmod +x "$out"
  '';
  extracted = appimageTools.extractType2 { inherit pname version src; };
in
appimageTools.wrapType2 {
  inherit pname version src;
  multiArch = false;

  extraInstallCommands = ''
    install -Dm644 ${extracted}/aurora-Aurora.desktop $out/share/applications/aurora-music.desktop
    substituteInPlace $out/share/applications/aurora-music.desktop \
      --replace-fail 'Exec=aurora' "Exec=$out/bin/aurora-music"
    install -Dm644 ${extracted}/aurora-Aurora.png $out/share/icons/hicolor/256x256/apps/aurora-Aurora.png
  '';

  meta = {
    description = "Music player for local files and music services";
    homepage = "https://github.com/nessli420/aurora";
    license = lib.licenses.asl20;
    platforms = [ "x86_64-linux" ];
    mainProgram = "aurora-music";
  };
}
