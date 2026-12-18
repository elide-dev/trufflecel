#!/usr/bin/env bash
# Copyright (c) 2026 Elide Technologies, Inc. and TruffleCEL contributors
# SPDX-License-Identifier: Apache-2.0 OR MIT
set -euo pipefail
file="$TEST_TMPDIR/cel.snapshot"
"$1" "$file"
"$1" "$file" 25
"$1" "$file" -8
