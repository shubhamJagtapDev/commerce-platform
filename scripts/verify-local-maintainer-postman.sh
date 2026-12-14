#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
umask 077
runtime_environment="$(mktemp -t commerce-postman)"
trap 'rm -f "$runtime_environment"' EXIT

python3 - "$runtime_environment" <<'PY'
import json
from pathlib import Path
import sys

config = dict(line.split("=", 1) for line in Path(".env").read_text().splitlines()
              if line and not line.startswith("#") and "=" in line)
mapping = {
    "localMaintainerClientSecret": "IDENTITY_LOCAL_BEARER_CLIENT_SECRET",
    "fixtureMaintainerPassword": "IDENTITY_FIXTURE_MAINTAINER_PASSWORD",
    "fixtureCustomerPassword": "IDENTITY_FIXTURE_CUSTOMER_PASSWORD",
}
values = {
    "identityBaseUrl": "http://localhost:8080",
    "catalogBaseUrl": "http://localhost:8081",
    "keycloakBaseUrl": "http://localhost:8082",
    "realm": "commerce",
}
for variable, key in mapping.items():
    if not config.get(key):
        sys.exit(f"Missing local environment setting: {key}")
    values[variable] = config[key]
Path(sys.argv[1]).write_text(json.dumps({
    "name": "Commerce Platform CLI runtime",
    "values": [{"key": key, "value": value, "enabled": True, "type": "secret" if key in mapping else "default"}
               for key, value in values.items()],
}))
PY

postman collection run 'postman/collections/Commerce Platform API' \
  -i '05 - Local maintainer bearer access' \
  -i '07 - Catalog maintenance' \
  -e "$runtime_environment" --no-report-events --timeout-request 5000 --bail
