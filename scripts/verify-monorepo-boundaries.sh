#!/usr/bin/env bash
set -euo pipefail

workspace_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$workspace_dir"

if grep -R -n -F 'project(":services:' services --include='build.gradle.kts' \
    || grep -R -n -F "project(':services:" services --include='build.gradle.kts'; then
  echo "A service build depends on another service project; cross-service source dependencies are forbidden." >&2
  exit 1
fi

# stripe-mock is test infrastructure (DEC-007 decision 1). Only the root build may name it.
if grep -R -n -F ':tools:stripe-mock' services --include='build.gradle.kts'; then
  echo "A service build refers to stripe-mock; services must not depend on a test tool." >&2
  exit 1
fi

if grep -R -n 'com\.commerce\.catalog' services/identity-access-service/src --include='*.java'; then
  echo "Identity Access imports Catalog implementation code." >&2
  exit 1
fi

if grep -R -n 'com\.commerce\.identityaccess' services/catalog-service/src --include='*.java'; then
  echo "Catalog imports Identity Access implementation code." >&2
  exit 1
fi

if grep -R -n -E 'com\.commerce\.(catalog|identityaccess)' services/order-processing-service/src --include='*.java'; then
  echo "Order Processing imports another service's implementation code." >&2
  exit 1
fi

if grep -R -n 'com\.commerce\.orderprocessing' services/catalog-service/src services/identity-access-service/src --include='*.java'; then
  echo "Another service imports Order Processing implementation code." >&2
  exit 1
fi

test -d services/order-processing-service/src/main/resources/db/migration
test -d services/identity-access-service/src/main/resources/db/migration
test -d services/catalog-service/src/main/resources/db/migration

if grep -E '(spring-cloud-starter-loadbalancer|spring-cloud-starter-circuitbreaker|spring-data-redis|spring-session-(jdbc|data-redis))' \
    services/identity-access-service/gradle.lockfile; then
  echo "A forbidden discovery, circuit-breaker, Redis, or Spring Session implementation is locked." >&2
  exit 1
fi

if grep -R -n -E '(gateway_route|spring_session|oauth2_authorized_client)' \
    services/identity-access-service/src/main/resources/db/migration \
    services/catalog-service/src/main/resources/db/migration; then
  echo "A forbidden gateway route, Spring Session, or OAuth authorized-client table appears in service migrations." >&2
  exit 1
fi

echo "Monorepo service boundaries: PASS"
