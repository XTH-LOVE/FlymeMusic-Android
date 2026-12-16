#!/bin/bash
# Local build helper for this VM: egress proxy needs auth+MITM CA, Gradle must
# run in-process (daemon cannot reach the local proxy). Not needed elsewhere.
set -e
cd "$(dirname "$0")"
python3 ~/workspace/tools/authproxy.py > /tmp/authproxy.log 2>&1 &
PROXY_PID=$!
trap 'kill $PROXY_PID 2>/dev/null || true' EXIT
sleep 1
export JAVA_HOME=$HOME/workspace/tools/jdk17
export GRADLE_OPTS="-Xmx2048m -Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true -Djavax.net.ssl.trustStore=$HOME/workspace/tools/cacerts -Djavax.net.ssl.trustStorePassword=changeit"
if [ -x ./gradlew ]; then ./gradlew --no-daemon "$@"; else ~/workspace/tools/gradle-8.9/bin/gradle --no-daemon "$@"; fi
