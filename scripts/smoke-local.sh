#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
services=(gateway product-service cart-service inventory-service order-service)
ports=(4000 4001 4002 4003 4004)

for port in "${ports[@]}"; do
    if curl --silent --max-time 1 --output /dev/null "http://127.0.0.1:$port/actuator/health"; then
        echo "Port $port already serves HTTP. Stop the existing app before running the smoke test." >&2
        exit 1
    fi
done

mkdir -p target
log_dir=$(mktemp -d target/phase0-smoke.XXXXXX)
pids=()
cleanup() {
    for pid in "${pids[@]}"; do
        kill "$pid" 2>/dev/null || true
    done
    for pid in "${pids[@]}"; do
        wait "$pid" 2>/dev/null || true
    done
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
echo "Application logs are in $log_dir."

for service in "${services[@]}"; do
    scripts/run-local.sh "$service" >"$log_dir/$service.log" 2>&1 &
    pids+=("$!")
done

deadline=$((SECONDS + 90))
for index in "${!services[@]}"; do
    service="${services[$index]}"
    url="http://127.0.0.1:${ports[$index]}/actuator/health"
    until curl --fail --silent --max-time 2 --output /dev/null "$url"; do
        if ! kill -0 "${pids[$index]}" 2>/dev/null || (( SECONDS >= deadline )); then
            echo "$service did not become healthy. See $log_dir/$service.log." >&2
            exit 1
        fi
        sleep 1
    done
    echo "$service is healthy."
done

# Use the jars already running while Maven executes checks against them.
./mvnw -pl tests/e2e -am -Pe2e -Dspring-boot.repackage.skip=true verify
