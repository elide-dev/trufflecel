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
    banda_sha=2aba38ee496d34dad45756cec7527a1f0931e707a8c17607a2f3f52668466443
    ;;
  Linux/aarch64|Linux/arm64)
    platform=linux-arm64
    sha=202bd85dfd6b427187ffa0cf4892dbae7796ddd37a66f69c75519260492c4aaf
    banda_sha=a59cc8703502e59bfa6439b2b02c6b69c1953c5d349fa0f2e62e5c735074ddf3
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
