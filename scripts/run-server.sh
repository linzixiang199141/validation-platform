#!/usr/bin/env bash
set -euo pipefail
module_root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$module_root"
java_bin="${JAVA_HOME:+$JAVA_HOME/bin/}java"
exec "$java_bin" -cp "validation-server/target/validation-server-1.0.0-SNAPSHOT.jar:validation-server/target/dependency/*" io.reconcile.server.ServerApplication "$@"
