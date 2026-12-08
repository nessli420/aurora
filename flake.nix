{
  description = "Aurora Music player";
  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs =
    { nixpkgs, ... }:
    let
      system = "x86_64-linux";
      pkgs = nixpkgs.legacyPackages.${system};
      aurora = pkgs.callPackage ./nix/package.nix { };
      aurora-release = pkgs.callPackage ./nix/release.nix { };
    in
    {
      packages.${system} = {
        default = aurora;
        inherit aurora aurora-release;
      };
      apps.${system} = {
        default = {
          type = "app";
          program = pkgs.lib.getExe aurora;
        };
        update-gradle-deps = {
          type = "app";
          program = "${aurora.mitmCache.updateScript}";
        };
      };
      checks.${system} = {
        package = aurora;
        release = aurora-release;
        desktop = pkgs.callPackage ./nix/desktop-check.nix { inherit aurora; };
      };
      devShells.${system} = {
        default = import ./nix/shell.nix { inherit pkgs; };
      }
      # Keep pure Linux builds and flake checks independent of the licensed SDK.
      // pkgs.lib.optionalAttrs (builtins.getEnv "NIXPKGS_ACCEPT_ANDROID_SDK_LICENSE" == "1") {
        android = import ./nix/shell.nix {
          inherit pkgs;
          android = true;
        };
      };
      formatter.${system} = pkgs.nixfmt-tree;
    };
}
