#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")/.."
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
if command -v javac >/dev/null 2>&1; then
    javac -encoding UTF-8 -d "$out" app/src/main/java/com/example/relaynet/data/AuthenticatedPayload.java tools/CryptoSmokeTest.java
else
    java -m jdk.compiler/com.sun.tools.javac.Main -encoding UTF-8 -d "$out" app/src/main/java/com/example/relaynet/data/AuthenticatedPayload.java tools/CryptoSmokeTest.java
fi
java -cp "$out" CryptoSmokeTest
