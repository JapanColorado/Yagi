#!/bin/bash
# Runs the Java bench: ./pixi-java.sh <extract|run> [ids] (JVM options via JOPTS)
here=$(cd "$(dirname "$0")" && pwd)
exec pixi run --manifest-path "$here/pixi.toml" java $JOPTS -cp "$(cat "$here/java/build/classpath")" dev.russell.yagi.core.adskip.Bench "$@"
