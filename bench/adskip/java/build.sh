#!/bin/bash
# Compiles the bench against the app's own detection sources (no Gradle, no Android).
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../../.." && pwd)
G=~/.gradle/caches/modules-2/files-2.1
jar() { ls $G/$1/*/*/*.jar | grep -v sources | sort -V | tail -1; }
CP=$(jar com.google.code.gson/gson):$(jar com.squareup.okhttp3/okhttp):$(jar com.squareup.okio/okio-jvm):$(jar org.jetbrains.kotlin/kotlin-stdlib):$(jar org.jsoup/jsoup):$(jar androidx.annotation/annotation-jvm):$(jar org.json/json)
out="$here/build"
rm -rf "$out" && mkdir -p "$out"
srcs=$(ls "$repo"/core/src/main/java/dev/russell/yagi/core/adskip/*.java | grep -v -E 'AdAnalysisWorker|PcmDecoder|TranscriptAdAnalysis|PcmResampler|AdAnalyzer|SpeechModel|OnDeviceTranscriber|GeneratedTranscripts')
srcs="$srcs $(ls "$repo"/core/src/main/java/dev/russell/yagi/core/adskip/Vosk*.java 2>/dev/null || true)"
srcs="$srcs $repo/core/src/main/java/dev/russell/yagi/core/dsp/Fft.java"
srcs="$srcs $repo/model/src/main/java/dev/russell/yagi/model/feed/AdSegment.java $repo/model/src/main/java/dev/russell/yagi/model/feed/Chapter.java $repo/model/src/main/java/dev/russell/yagi/model/feed/FeedComponent.java"
srcs="$srcs $(ls "$repo"/model/src/main/java/dev/russell/yagi/model/transcript/*.java) $(ls "$repo"/parser/feed/src/main/java/dev/russell/yagi/parser/feed/transcript/*.java)"
srcs="$srcs $(find "$here/stubs" "$here/src" -name '*.java')"
javac -nowarn -encoding UTF-8 -d "$out" -cp "$CP" $srcs 2>&1 | grep -v -E '^Note:' || true
echo "$CP:$out" > "$here/build/classpath"
