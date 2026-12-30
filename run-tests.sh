#!/usr/bin/env bash
# Compila e roda os testes ponta a ponta (precisa de JDK 21+; nenhuma biblioteca externa).
set -euo pipefail
cd "$(dirname "$0")"
rm -rf out out-test && mkdir out out-test
javac -d out $(find src/main -name '*.java')
cp -r src/main/resources/* out/
javac -d out-test -cp out $(find src/test -name '*.java')
java -cp out:out-test br.com.nexo.TestMain
java -cp out:out-test br.com.nexo.MeetTest
java -cp out:out-test br.com.nexo.SupabaseTest
java -cp out:out-test br.com.nexo.RadarTest
java -cp out:out-test br.com.nexo.PedidoTest
java -cp out:out-test br.com.nexo.IrisTest
java -cp out:out-test br.com.nexo.LoadTest
java -cp out:out-test br.com.nexo.GroqTest
java -cp out:out-test br.com.nexo.GoogleTest
java -cp out:out-test br.com.nexo.PlanTest
