#!/usr/bin/env bash
set -euo pipefail
version=1.76.1
sha=76e009a1d5d9325eeec3f9e0f6140c48f7b06a8cc66cec4d8ce8f1024ffa6c31
root=$(mktemp -d "${RUNNER_TEMP:-/tmp}/trufflecel-rclone.XXXXXX")
curl --fail --silent --show-error --location "https://downloads.rclone.org/v$version/rclone-v$version-linux-amd64.zip" -o "$root/rclone.zip"
printf '%s  %s\n' "$sha" "$root/rclone.zip" | sha256sum --check --status
unzip -q "$root/rclone.zip" -d "$root"
printf '%s\n' "$root/rclone-v$version-linux-amd64" >> "${GITHUB_PATH:?}"
