#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/env.sh
exec ./gradlew --no-daemon --max-workers=1 --no-parallel \
    '-Dorg.gradle.jvmargs=-Xmx1536m -XX:MaxMetaspaceSize=512m -Dfile.encoding=UTF-8' \
    -Pkotlin.compiler.execution.strategy=in-process "$@"
