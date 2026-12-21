#!/usr/bin/env bash
# Put Bazelisk first on PATH so both command names honor .bazelversion and .bazeliskrc.
set -euo pipefail
directory="$RUNNER_TEMP/bazelisk"
mkdir -p "$directory"
version=1.31.0
case "$(uname -s)/$(uname -m)" in
  Linux/x86_64)
    platform=linux-amd64
    sha=37c6c243a5a0d2cb6a16a74012c108c47ae9eb5c0455251881e66e7f393a4ce1
    banda_sha=e20db4c387f647b6e90b9c2ca334cf6b3b3a45743309e253a846699e0d595017
    ;;
  Linux/aarch64|Linux/arm64)
    platform=linux-arm64
    sha=202bd85dfd6b427187ffa0cf4892dbae7796ddd37a66f69c75519260492c4aaf
    banda_sha=46410fdefb56cb2c82c8d7a9aa906265d8fff61d57cafe38957d28b73cecb36b
    ;;
  *) echo "Unsupported platform: $(uname -s)/$(uname -m)" >&2; exit 1 ;;
esac
curl --fail --location --retry 3 --output "$directory/bazelisk" \
  "https://github.com/bazelbuild/bazelisk/releases/download/v${version}/bazelisk-${platform}"
echo "$sha  $directory/bazelisk" | sha256sum --check
chmod +x "$directory/bazelisk"
ln -sf bazelisk "$directory/bazel"
# Pin the Banda download as well as Bazelisk. Carry the verified digest to subsequent steps.
export BAZELISK_VERIFY_SHA256="$banda_sha"
bazel_version=$("$directory/bazel" --version)
case "$bazel_version" in
  "bazel $(cat .bazelversion)-trufflestar."*) echo "$bazel_version" ;;
  *) echo "Expected Banda from .bazeliskrc, got $bazel_version" >&2; exit 1 ;;
esac
echo "BAZELISK_VERIFY_SHA256=$banda_sha" >> "$GITHUB_ENV"
echo "$directory" >> "$GITHUB_PATH"
