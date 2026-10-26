#!/usr/bin/env sh
set -eu
JAVA="${JAVA:-java}"
JAVA_OPTS="${JAVA_OPTS:--Xms4m -Xmx32m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=16m -Xss256k}"
count="${COUNT:-100000}"
runs="${RUNS:-3}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT HUP INT TERM
sh scripts/generate-test-logs.sh "$count" > "$work/generated.log"
"$JAVA" -version 2>&1
uname -sm
echo "JVM options: $JAVA_OPTS"
for dataset in samples/large_test_logs.txt "$work/generated.log"; do
    echo "Dataset: $dataset ($(wc -l < "$dataset") lines)"
    run=1
    while [ "$run" -le "$runs" ]; do
        echo "Cold JVM run $run (process RSS from OS time; report metrics measure analyzer only)"
        if [ "$(uname -s)" = Darwin ]; then
            /usr/bin/time -l "$JAVA" $JAVA_OPTS -jar target/faultsignal.jar \
                analyze --file "$dataset" --format json --output "$work/report.json"
        else
            /usr/bin/time -v "$JAVA" $JAVA_OPTS -jar target/faultsignal.jar \
                analyze --file "$dataset" --format json --output "$work/report.json"
        fi
        # Print only the report header, excluding the potentially large alerts array.
        sed 's/,"alerts":\[.*/}/' "$work/report.json"
        printf '\n'
        run=$((run + 1))
    done
done
