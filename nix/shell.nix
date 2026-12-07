{
  pkgs,
  android ? false,
}:
let
  sdk =
    (pkgs.androidenv.composeAndroidPackages {
      platformVersions = [
        "35"
        "36"
      ];
      buildToolsVersions = [
        "35.0.0"
        "36.0.0"
      ];
      includeNDK = true;
      ndkVersions = [ "27.0.12077973" ];
      includeCmake = true;
      cmakeVersions = [ "3.22.1" ];
    }).androidsdk;
  builder =
    name: flags:
    pkgs.writeShellApplication {
      inherit name;
      text = ''
        if [[ ! -f gradlew || ! -f version.properties ]]; then
          echo "Run ${name} from the Aurora checkout root." >&2
          exit 1
        fi
        exec bash ./gradlew ${flags} "$@"
      '';
    };
in
pkgs.mkShell (
  {
    packages =
      with pkgs;
      [
        jdk21
        cmake
        pkg-config
        alsa-lib
        nixfmt
        (builder "aurora-build-linux" "-Paurora.desktopOnly=true :desktop:createDistributable")
      ]
      ++ lib.optionals android [
        sdk
        (builder "aurora-build-android" ":app:assembleDebug")
      ];
    JAVA_HOME = "${pkgs.jdk21}/lib/openjdk";
  }
  // pkgs.lib.optionalAttrs android {
    ANDROID_HOME = "${sdk}/libexec/android-sdk";
  }
)
