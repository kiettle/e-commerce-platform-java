#!/bin/sh
set -eu

if [ "$#" -ne 1 ]; then
    echo "Usage: $0 <gateway|product-service|inventory-service|cart-service|order-service>" >&2
    exit 2
fi

service="$1"
case "$service" in
    gateway|product-service|inventory-service|cart-service|order-service) ;;
    *)
        echo "Unknown service: $service" >&2
        exit 2
        ;;
esac

root_dir=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
set -- "$root_dir/services/$service/target/$service"-*-exec.jar
if [ "$#" -ne 1 ] || [ ! -f "$1" ]; then
    echo "Expected one executable jar for $service. Run ./mvnw clean verify first." >&2
    exit 1
fi
exec java -jar "$1"
