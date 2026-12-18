#!/usr/bin/env bash
set -euo pipefail
module_root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$module_root"
python3 scripts/build-docs.py
mvn -s config/maven-settings.xml "$@" verify
