{ pkgs ? import <nixpkgs> { config = { allowUnfree = true; android_sdk.accept_license = true; }; } }:
let
  android = pkgs.androidenv.composeAndroidPackages {
    platformVersions = [ "36" ];
    buildToolsVersions = [ "36.0.0" ];
    includeNDK = true;
    ndkVersions = [ "27.2.12479018" ];
    includeEmulator = true;
    includeSystemImages = true;
    systemImageTypes = [ "google_apis" ];
    abiVersions = [ "x86_64" ];
  };
  sdk = "${android.androidsdk}/libexec/android-sdk";
in
pkgs.mkShell {
  packages = with pkgs; [ rustup cargo-ndk ffmpeg pkg-config openssl jdk17 gradle android.androidsdk python3 gitleaks ];
  ANDROID_HOME = sdk;
  ANDROID_SDK_ROOT = sdk;
  ANDROID_NDK_HOME = "${sdk}/ndk/27.2.12479018";
  GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${sdk}/build-tools/36.0.0/aapt2";
  RUSTUP_TOOLCHAIN = "stable";
  shellHook = ''
    export CARGO_HOME="$HOME/.cargo"; export PATH="$CARGO_HOME/bin:$PATH"
    rustup toolchain list 2>/dev/null | grep -q stable || rustup toolchain install stable --profile minimal -q
    rustup target list --installed 2>/dev/null | grep -q aarch64-linux-android || rustup target add aarch64-linux-android x86_64-linux-android
  '';
}
