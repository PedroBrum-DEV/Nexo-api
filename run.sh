#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
rm -rf out && mkdir out
javac -d out $(find src/main -name '*.java')
cp -r src/main/resources/* out/
exec java -cp out br.com.nexo.App
