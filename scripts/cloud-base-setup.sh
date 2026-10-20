#!/bin/bash
# Paste this complete script into Claude's environment Setup script field.
# No repository, token or signing-key contents are required here.
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y --no-install-recommends \
    ca-certificates git curl unzip zip xz-utils python3 python3-venv \
    build-essential openjdk-21-jdk-headless
# Project-specific SDK/NDK/Go preparation is handled by the repository SessionStart hook.
