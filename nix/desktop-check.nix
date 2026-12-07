{
  aurora,
  desktop-file-utils,
  runCommand,
  xdotool,
  xvfb-run,
}:
runCommand "aurora-desktop-check"
  {
    nativeBuildInputs = [
      aurora
      desktop-file-utils
      xdotool
      xvfb-run
    ];
  }
  ''
    desktop-file-validate ${aurora}/share/applications/aurora.desktop
    export HOME="$TMPDIR/home"
    mkdir -p "$HOME"
    xvfb-run -a bash -eu -c '
      aurora &
      pid=$!
      trap "kill $pid 2>/dev/null || true" EXIT
      timeout 60 xdotool search --sync --onlyvisible --name "^Aurora$"
    '
    touch "$out"
  ''
