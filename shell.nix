{ pkgs ? import (builtins.getFlake "nixpkgs") {
    config.allowUnfree = true;
    config.android_sdk.accept_license = true;
  }
}:
let
  androidComposition = pkgs.androidenv.composeAndroidPackages {
    platformVersions = [ "36" ];
    buildToolsVersions = [ "35.0.0" "36.0.0" ];
    includeEmulator = false;
    includeNDK = false;
    includeSources = false;
    includeSystemImages = false;
  };
  androidSdk = androidComposition.androidsdk;
  sdkRoot = "${androidSdk}/libexec/android-sdk";
  aapt2Bin = "${sdkRoot}/build-tools/36.0.0/aapt2";
in
pkgs.mkShell {
  packages = [
    pkgs.jdk17
    androidSdk
  ];

  JAVA_HOME = "${pkgs.jdk17}";
  ANDROID_HOME = sdkRoot;
  ANDROID_SDK_ROOT = sdkRoot;
  ANDROID_USER_HOME = toString ../.android;
  AAPT2_OVERRIDE = aapt2Bin;

  shellHook = ''
    mkdir -p "$ANDROID_USER_HOME"
    export GRADLE_OPTS="-Dorg.gradle.project.android.aapt2FromMavenOverride=${aapt2Bin} ''${GRADLE_OPTS:-}"
  '';
}
