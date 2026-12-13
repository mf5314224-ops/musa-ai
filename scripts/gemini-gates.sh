#!/usr/bin/env bash
set -euo pipefail
# Gemini F006/F025 gates, additive — does not replace existing CI jobs.
if grep -rnE 'onClick[[:space:]]*:[[:space:]]*\(\)[[:space:]]*->[[:space:]]*Unit[[:space:]]*=[[:space:]]*\{[[:space:]]*\}' app/src/main/java/; then
  echo "ERROR: default empty onClick in production code"; exit 1; fi
if grep -rnE 'com\.google\.dagger:hilt|com\.squareup\.retrofit2|androidx\.datastore' app/build.gradle.kts; then
  echo "ERROR: forbidden dependency"; exit 1; fi
echo "gemini gates OK"
