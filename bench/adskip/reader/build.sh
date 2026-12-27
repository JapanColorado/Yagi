#!/bin/bash
# Compiles the app's seam detector for harvest.py (needs a Gradle build before, for one jar).
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../../.." && pwd)
adskip=$root/core/src/main/java/dev/russell/yagi/core/adskip
annotations=$(ls ~/.gradle/caches/modules-2/files-2.1/androidx.annotation/annotation-jvm/*/*/*.jar | grep -v sources | sort -V | tail -1)
mkdir -p "$here/build"
javac -nowarn -encoding UTF-8 -d "$here/build" -cp "$annotations" "$here/Seams.java" \
    "$adskip"/{SpliceAdDetector,Mp3FrameIndex,Mp3Pieces,Cancellation}.java \
    "$root"/model/src/main/java/dev/russell/yagi/model/feed/AdSegment.java
