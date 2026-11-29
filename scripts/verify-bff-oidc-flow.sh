#!/usr/bin/env bash
set -Eeuo pipefail

workspace_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$workspace_dir"

local_bearer_enabled="${COMMERCE_LOCAL_BEARER_ENABLED-}"
source .env
local_bearer_enabled="${local_bearer_enabled:-${COMMERCE_LOCAL_BEARER_ENABLED:-false}}"
temporary_dir="$(mktemp -d)"
verification_step="initializing"
admin_token=""
mixed_role_user_id=""
mixed_roles_payload=""
registration_user_ids=()
local_bearer_session=""

cleanup() {
  close_local_bearer_session || true
  if [[ -n "$admin_token" && -n "$mixed_role_user_id" && -n "$mixed_roles_payload" ]]; then
    curl --silent --show-error --max-time 5 \
      --request DELETE \
      --header "Authorization: Bearer $admin_token" \
      --header 'Content-Type: application/json' \
      --data "$mixed_roles_payload" \
      --output /dev/null \
      "http://localhost:8082/admin/realms/commerce/users/$mixed_role_user_id/role-mappings/realm" || true
  fi
  if [[ -n "$admin_token" ]]; then
    local registration_user_id
    for registration_user_id in "${registration_user_ids[@]}"; do
      curl --silent --show-error --max-time 5 \
        --request DELETE \
        --header "Authorization: Bearer $admin_token" \
        --output /dev/null \
        "http://localhost:8082/admin/realms/commerce/users/$registration_user_id" || true
    done
  fi
  rm -rf "$temporary_dir"
}

ensure_admin_token() {
  if [[ -n "$admin_token" ]]; then
    return
  fi
  admin_token="$(curl --fail --silent --show-error --max-time 5 \
    --data-urlencode 'client_id=admin-cli' \
    --data-urlencode 'grant_type=password' \
    --data-urlencode "username=$KEYCLOAK_ADMIN_USER" \
    --data-urlencode "password=$KEYCLOAK_ADMIN_PASSWORD" \
    http://localhost:8082/realms/master/protocol/openid-connect/token | jq -er '.access_token')"
}

trap cleanup EXIT
trap 'printf "BFF OIDC verification failed during %s.\n" "$verification_step" >&2' ERR

assign_mixed_actor_roles() {
  local customer_role
  local maintainer_role

  verification_step="mixed-role: obtain temporary Keycloak administration grant"
  ensure_admin_token
  verification_step="mixed-role: resolve isolated fixture and actor roles"
  mixed_role_user_id="$(curl --fail --silent --show-error --max-time 5 \
    --header "Authorization: Bearer $admin_token" \
    'http://localhost:8082/admin/realms/commerce/users?username=synthetic-non-maintainer&exact=true' \
    | jq -er 'if length == 1 then .[0].id else error("isolated fixture is missing or duplicated") end')"
  customer_role="$(curl --fail --silent --show-error --max-time 5 \
    --header "Authorization: Bearer $admin_token" \
    http://localhost:8082/admin/realms/commerce/roles/CUSTOMER)"
  maintainer_role="$(curl --fail --silent --show-error --max-time 5 \
    --header "Authorization: Bearer $admin_token" \
    http://localhost:8082/admin/realms/commerce/roles/CATALOG_MAINTAINER)"
  mixed_roles_payload="$(jq -cn --argjson customer "$customer_role" --argjson maintainer "$maintainer_role" \
    '[$customer, $maintainer]')"
  verification_step="mixed-role: temporarily assign both actor roles"
  curl --fail --silent --show-error --max-time 5 \
    --request POST \
    --header "Authorization: Bearer $admin_token" \
    --header 'Content-Type: application/json' \
    --data "$mixed_roles_payload" \
    --output /dev/null \
    "http://localhost:8082/admin/realms/commerce/users/$mixed_role_user_id/role-mappings/realm"
}

registration_action_for() {
  local registration_url="$1"
  local cookie_jar="$2"
  local registration_page="$3"

  curl --fail --silent --show-error --max-time 5 \
    --cookie "$cookie_jar" \
    --cookie-jar "$cookie_jar" \
    --output "$registration_page" \
    "$registration_url"
  perl -0777 -ne '
    if (/<form\s+id="kc-register-form"[^>]*\saction="([^"]+)"/s) {
      $action = $1;
      $action =~ s/&amp;/&/g;
      print $action;
    }
  ' "$registration_page"
}

submit_registration() {
  local registration_action="$1"
  local cookie_jar="$2"
  local username="$3"
  local response_headers="$4"
  local response_body="$5"

  curl --silent --show-error --max-time 5 \
    --cookie "$cookie_jar" \
    --cookie-jar "$cookie_jar" \
    --dump-header "$response_headers" \
    --output "$response_body" \
    --data-urlencode "username=$username" \
    --data-urlencode "email=$username@registration.test" \
    --data-urlencode 'firstName=Synthetic' \
    --data-urlencode 'lastName=Registration' \
    --data-urlencode 'password=registration-test-password-2026' \
    --data-urlencode 'password-confirm=registration-test-password-2026' \
    --data-urlencode 'user.attributes.customer_account_id=6837be6a-d85a-4beb-a6d8-95c41f35d36c' \
    "$registration_action"
}

keycloak_user_id() {
  local username="$1"

  ensure_admin_token
  curl --fail --silent --show-error --max-time 5 \
    --header "Authorization: Bearer $admin_token" \
    "http://localhost:8082/admin/realms/commerce/users?username=$username&exact=true" \
    | jq -r 'if length == 0 then "" elif length == 1 then .[0].id else error("registration user duplicated") end'
}

remove_mixed_actor_roles() {
  verification_step="mixed-role: restore isolated fixture roles"
  curl --fail --silent --show-error --max-time 5 \
    --request DELETE \
    --header "Authorization: Bearer $admin_token" \
    --header 'Content-Type: application/json' \
    --data "$mixed_roles_payload" \
    --output /dev/null \
    "http://localhost:8082/admin/realms/commerce/users/$mixed_role_user_id/role-mappings/realm"
  mixed_roles_payload=""
}

login_action_for() {
  local authorization_url="$1"
  local cookie_jar="$2"
  local login_page="$3"

  verification_step="load Keycloak login form"
  curl --fail --silent --show-error --max-time 5 \
    --cookie "$cookie_jar" \
    --cookie-jar "$cookie_jar" \
    --output "$login_page" \
    "$authorization_url"
  verification_step="extract Keycloak login form action"
  perl -0777 -ne '
    if (/<form\s+id="kc-form-login"[^>]*\saction="([^"]+)"/s) {
      $action = $1;
      $action =~ s/&amp;/&/g;
      print $action;
    }
  ' "$login_page"
}

start_login() {
  local name="$1"
  local response_headers="$temporary_dir/$name-start.headers"
  local authorization_url

  verification_step="$name: start BFF login"
  curl --fail --silent --show-error --max-time 5 \
    --dump-header "$response_headers" \
    --output /dev/null \
    http://localhost:8080/bff/login
  authorization_url="$(awk 'tolower($1) == "location:" { print $2 }' "$response_headers" | tr -d '\r')"
  verification_step="$name: validate Keycloak authorization redirect"
  [[ "$authorization_url" == http://localhost:8082/realms/commerce/protocol/openid-connect/auth\?* ]]
  printf '%s' "$authorization_url"
}

verify_registration_entrypoint() {
  local response_headers="$temporary_dir/registration-start.headers"
  local authorization_url
  local registration_action
  local cookie_jar="$temporary_dir/registration.cookies"
  local username="registration-gate-$(openssl rand -hex 8)"
  local user_id

  verification_step="registration: start bounded hosted flow"
  curl --fail --silent --show-error --max-time 5 \
    --dump-header "$response_headers" \
    --output /dev/null \
    http://localhost:8080/bff/register
  authorization_url="$(awk 'tolower($1) == "location:" { print $2 }' "$response_headers" | tr -d '\r')"
  verification_step="registration: validate hosted create prompt"
  [[ "$authorization_url" == http://localhost:8082/realms/commerce/protocol/openid-connect/auth\?* ]]
  [[ "$authorization_url" == *"prompt=create"* ]]
  [[ "$authorization_url" == *"login_hint=v1."* ]]
  verification_step="registration: load admitted Keycloak form"
  registration_action="$(registration_action_for \
    "$authorization_url" \
    "$cookie_jar" \
    "$temporary_dir/registration.html")"
  [[ "$registration_action" == http://localhost:8082/realms/commerce/login-actions/registration\?* ]]
  verification_step="registration: submit one admitted registration"
  submit_registration \
    "$registration_action" \
    "$cookie_jar" \
    "$username" \
    "$temporary_dir/registration-submit.headers" \
    "$temporary_dir/registration-submit.html"
  ensure_admin_token
  user_id="$(keycloak_user_id "$username")"
  [[ -n "$user_id" ]]
  registration_user_ids+=("$user_id")
  curl --fail --silent --show-error --max-time 5 \
    --header "Authorization: Bearer $admin_token" \
    "http://localhost:8082/admin/realms/commerce/users/$user_id/role-mappings/realm/composite" \
    | jq -e 'any(.[]; .name == "CUSTOMER")' >/dev/null
  verification_step="registration: reject a caller-supplied account attribute"
  curl --fail --silent --show-error --max-time 5 \
    --header "Authorization: Bearer $admin_token" \
    "http://localhost:8082/admin/realms/commerce/users/$user_id" \
    | jq -e '(.attributes // {}) | has("customer_account_id") | not' >/dev/null
  verification_step="registration: reject replayed admission intent"
  local replay_username="registration-replay-$(openssl rand -hex 8)"
  local replay_cookie_jar="$temporary_dir/registration-replay.cookies"
  local replay_action
  replay_action="$(registration_action_for \
    "$authorization_url" \
    "$replay_cookie_jar" \
    "$temporary_dir/registration-replay.html")"
  submit_registration \
    "$replay_action" \
    "$replay_cookie_jar" \
    "$replay_username" \
    "$temporary_dir/registration-replay.headers" \
    "$temporary_dir/registration-replay-response.html"
  grep -Fq 'Registration is unavailable.' "$temporary_dir/registration-replay-response.html"
  [[ -z "$(keycloak_user_id "$replay_username")" ]]
}

verify_registration_bypasses_are_rejected() {
  local login_cookie_jar="$temporary_dir/registration-login-bypass.cookies"
  local login_page="$temporary_dir/registration-login-bypass.html"
  local login_url
  local registration_link
  local registration_action
  local username="registration-login-bypass-$(openssl rand -hex 8)"

  verification_step="registration bypass: load ordinary login"
  login_url="$(start_login registration-login-bypass)"
  login_action_for "$login_url" "$login_cookie_jar" "$login_page" >/dev/null
  registration_link="$(perl -0777 -ne '
    if (/<a\s+href="([^"]*login-actions\/registration[^"]*)"/s) {
      $link = $1;
      $link =~ s/&amp;/&/g;
      print $link;
    }
  ' "$login_page")"
  [[ -n "$registration_link" ]]
  if [[ "$registration_link" == /* ]]; then
    registration_link="http://localhost:8082$registration_link"
  fi
  registration_action="$(registration_action_for \
    "$registration_link" \
    "$login_cookie_jar" \
    "$temporary_dir/registration-login-form.html")"
  verification_step="registration bypass: reject login-derived registration"
  submit_registration \
    "$registration_action" \
    "$login_cookie_jar" \
    "$username" \
    "$temporary_dir/registration-login-bypass.headers" \
    "$temporary_dir/registration-login-bypass-response.html"
  grep -Fq 'Registration is unavailable.' "$temporary_dir/registration-login-bypass-response.html"
  [[ -z "$(keycloak_user_id "$username")" ]]

  local direct_cookie_jar="$temporary_dir/registration-direct-bypass.cookies"
  local direct_url="${login_url}&prompt=create"
  local direct_action
  local direct_username="registration-direct-bypass-$(openssl rand -hex 8)"
  direct_action="$(registration_action_for \
    "$direct_url" \
    "$direct_cookie_jar" \
    "$temporary_dir/registration-direct-form.html")"
  verification_step="registration bypass: reject direct create prompt"
  submit_registration \
    "$direct_action" \
    "$direct_cookie_jar" \
    "$direct_username" \
    "$temporary_dir/registration-direct-bypass.headers" \
    "$temporary_dir/registration-direct-bypass-response.html"
  grep -Fq 'Registration is unavailable.' "$temporary_dir/registration-direct-bypass-response.html"
  [[ -z "$(keycloak_user_id "$direct_username")" ]]
}

verify_registration_start_limit() {
  local attempt
  local status=""

  verification_step="registration: exhaust the bounded start allowance"
  for attempt in {1..6}; do
    status="$(curl --silent --show-error --max-time 5 \
      --output "$temporary_dir/registration-limit-$attempt.response" \
      --write-out '%{http_code}' \
      http://localhost:8080/bff/register)"
    if [[ "$status" == "429" ]]; then
      break
    fi
    [[ "$status" == "302" ]]
  done
  [[ "$status" == "429" ]]
}

verify_customer_account_binding() {
  local binding_summary

  verification_step="customer: verify durable principal-derived account binding"
  binding_summary="$(docker compose --env-file .env -f deployment/local/compose.yaml exec -T postgres \
    psql --username postgres --dbname identity_access --tuples-only --no-align \
    --command "
      select count(*) || ':' || count(distinct account.account_id)
      from bff_session session
      join customer_account account on account.account_id = session.account_id
      where session.principal_kind = 'CUSTOMER'
        and account.issuer = session.issuer
        and account.subject = session.subject
        and account.security_epoch = session.security_epoch
        and account.status = 'ACTIVE';
    ")"
  [[ "$binding_summary" =~ ^[1-9][0-9]*:[1-9][0-9]*$ ]]
}

url_encode() {
  jq -rn --arg value "$1" '$value | @uri'
}

verify_id_token_claim_contract() {
  local name="$1"
  local username="$2"
  local password="$3"
  local expected_role="$4"
  local verifier
  local nonce
  local state
  local challenge
  local authorization_url
  local cookie_jar="$temporary_dir/$name-id-token.cookies"
  local login_action
  local callback_headers="$temporary_dir/$name-id-token-callback.headers"
  local callback_url
  local callback_destination
  local authorization_code
  local token_response="$temporary_dir/$name-id-token-response.json"
  local token_payload="$temporary_dir/$name-id-token-payload.json"
  local access_token_payload="$temporary_dir/$name-access-token-payload.json"
  local encoded_payload
  local encoded_access_payload
  local remainder
  local token_status

  verification_step="$name: create PKCE ID-token contract request"
  verifier="$(openssl rand -hex 64)"
  nonce="$(openssl rand -hex 32)"
  state="$(openssl rand -hex 32)"
  challenge="$(printf '%s' "$verifier" | openssl dgst -binary -sha256 | openssl base64 -A | tr '+/' '-_' | tr -d '=')"
  authorization_url="http://localhost:8082/realms/commerce/protocol/openid-connect/auth?client_id=identity-access-bff&response_type=code&scope=openid%20roles&redirect_uri=$(url_encode 'http://localhost:8080/login/oauth2/code/keycloak')&state=$(url_encode "$state")&nonce=$(url_encode "$nonce")&code_challenge=$(url_encode "$challenge")&code_challenge_method=S256"
  login_action="$(login_action_for "$authorization_url" "$cookie_jar" "$temporary_dir/$name-id-token-login.html")"
  verification_step="$name: submit ID-token contract credentials"
  curl --fail --silent --show-error --max-time 5 \
    --cookie "$cookie_jar" \
    --cookie-jar "$cookie_jar" \
    --dump-header "$callback_headers" \
    --output /dev/null \
    --data-urlencode "username=$username" \
    --data-urlencode "password=$password" \
    --data-urlencode 'credentialId=' \
    "$login_action"
  verification_step="$name: read ID-token contract callback"
  callback_url="$(awk 'tolower($1) == "location:" { print $2 }' "$callback_headers" | tr -d '\r')"
  callback_destination="$(printf '%s' "$callback_url" | sed 's/?.*$//')"
  if [[ "$callback_destination" != "http://localhost:8080/login/oauth2/code/keycloak" ]]; then
    printf 'Unexpected ID-token contract callback destination: %s\n' "$callback_destination" >&2
    false
  fi
  authorization_code="$(sed -n 's/.*[?&]code=\([^&]*\).*/\1/p' <<<"$callback_url")"
  [[ -n "$authorization_code" ]]
  verification_step="$name: exchange ID-token contract code"
  token_status="$(curl --silent --show-error --max-time 5 \
    --data-urlencode 'grant_type=authorization_code' \
    --data-urlencode 'client_id=identity-access-bff' \
    --user "identity-access-bff:$IDENTITY_OIDC_CLIENT_SECRET" \
    --data-urlencode "code=$authorization_code" \
    --data-urlencode 'redirect_uri=http://localhost:8080/login/oauth2/code/keycloak' \
    --data-urlencode "code_verifier=$verifier" \
    --output "$token_response" \
    --write-out '%{http_code}' \
    http://localhost:8082/realms/commerce/protocol/openid-connect/token)"
  if [[ "$token_status" != "200" ]]; then
    printf 'ID-token contract exchange failed with Keycloak error: %s\n' \
      "$(jq -r '.error // "unknown"' "$token_response")" >&2
    false
  fi
  verification_step="$name: decode ID-token claim contract"
  encoded_payload="$(jq -er '.id_token | split(".")[1]' "$token_response")"
  encoded_payload="${encoded_payload//-/+}"
  encoded_payload="${encoded_payload//_/\/}"
  remainder=$((${#encoded_payload} % 4))
  if [[ "$remainder" -eq 2 ]]; then
    encoded_payload+="=="
  elif [[ "$remainder" -eq 3 ]]; then
    encoded_payload+="="
  elif [[ "$remainder" -ne 0 ]]; then
    false
  fi
  printf '%s' "$encoded_payload" | openssl base64 -d -A > "$token_payload"
  encoded_access_payload="$(jq -er '.access_token | split(".")[1]' "$token_response")"
  encoded_access_payload="${encoded_access_payload//-/+}"
  encoded_access_payload="${encoded_access_payload//_/\/}"
  remainder=$((${#encoded_access_payload} % 4))
  if [[ "$remainder" -eq 2 ]]; then
    encoded_access_payload+="=="
  elif [[ "$remainder" -eq 3 ]]; then
    encoded_access_payload+="="
  elif [[ "$remainder" -ne 0 ]]; then
    false
  fi
  printf '%s' "$encoded_access_payload" | openssl base64 -d -A > "$access_token_payload"
  verification_step="$name: validate ID-token claim contract"
  jq -e \
    --arg issuer 'http://localhost:8082/realms/commerce' \
    --arg client_id 'identity-access-bff' \
    --arg nonce "$nonce" \
    --arg expected_role "$expected_role" '
      .iss == $issuer
      and (.aud | if type == "array" then index($client_id) != null else . == $client_id end)
      and .azp == $client_id
      and .nonce == $nonce
      and (.realm_access.roles | index($expected_role) != null)
    ' "$token_payload" >/dev/null
  verification_step="$name: validate access-token claim contract"
  jq -e \
    --arg issuer 'http://localhost:8082/realms/commerce' \
    --arg client_id 'identity-access-bff' \
    --arg audience 'catalog-api' \
    --arg expected_role "$expected_role" '
      .iss == $issuer
      and (.sub | type == "string" and length > 0)
      and (.aud | if type == "array" then index($audience) != null else . == $audience end)
      and .azp == $client_id
      and (.realm_access.roles | index($expected_role) != null)
    ' "$access_token_payload" >/dev/null
}

verify_accepted_login() {
  local name="$1"
  local username="$2"
  local password="$3"
  local cookie_jar="$temporary_dir/$name.cookies"
  local login_action
  local callback_headers="$temporary_dir/$name-callback.headers"
  local csrf_response="$temporary_dir/$name-csrf.json"
  local callback_url

  verification_step="$name: initiate Keycloak login"
  login_action="$(login_action_for "$(start_login "$name")" "$cookie_jar" "$temporary_dir/$name-login.html")"
  verification_step="$name: validate Keycloak login action"
  [[ "$login_action" == http://localhost:8082/realms/commerce/login-actions/authenticate\?* ]]
  verification_step="$name: submit credentials"
  curl --fail --silent --show-error --max-time 5 \
    --cookie "$cookie_jar" \
    --cookie-jar "$cookie_jar" \
    --dump-header "$callback_headers" \
    --output /dev/null \
    --data-urlencode "username=$username" \
    --data-urlencode "password=$password" \
    --data-urlencode 'credentialId=' \
    "$login_action"
  verification_step="$name: read authorization callback redirect"
  callback_url="$(awk 'tolower($1) == "location:" { print $2 }' "$callback_headers" | tr -d '\r')"
  verification_step="$name: validate authorization callback redirect"
  [[ "$callback_url" == http://localhost:8080/login/oauth2/code/keycloak\?* ]]
  verification_step="$name: complete Identity Access callback"
  [[ "$(curl --silent --show-error --max-time 5 \
    --cookie "$cookie_jar" \
    --cookie-jar "$cookie_jar" \
    --dump-header "$callback_headers" \
    --output /dev/null \
    --write-out '%{http_code}' \
    "$callback_url")" == "302" ]]
  verification_step="$name: validate BFF success redirect"
  local success_redirect
  success_redirect="$(awk 'tolower($1) == "location:" { print $2 }' "$callback_headers" | tr -d '\r' | sed 's/?.*$//')"
  if [[ "$success_redirect" != "/bff/csrf" && "$success_redirect" != "http://localhost:8080/bff/csrf" ]]; then
    printf 'Unexpected BFF success redirect destination: %s\n' "$success_redirect" >&2
    grep '^HTTP/' "$callback_headers" >&2
    awk -F ':' 'NF > 1 { print tolower($1) }' "$callback_headers" | sort -u | tr '\n' ' ' >&2
    printf '\n' >&2
    false
  fi
  verification_step="$name: validate opaque session cookie"
  grep -qi '^set-cookie: commerce-session=' "$callback_headers"
  verification_step="$name: retrieve CSRF token"
  curl --fail --silent --show-error --max-time 5 \
    --cookie "$cookie_jar" \
    --output "$csrf_response" \
    http://localhost:8080/bff/csrf
  verification_step="$name: validate CSRF response"
  jq -e 'keys == ["token"] and (.token | type == "string" and length > 0)' "$csrf_response" >/dev/null
  verify_catalog_authorization_gate "$name" "$cookie_jar" "$csrf_response"
}

close_local_bearer_session() {
  [[ -n "$local_bearer_session" ]] || return 0
  jq -jr '@uri "refresh_token=\(.refresh_token)"' <<<"$local_bearer_session" |
    curl --silent --show-error --fail --max-time 5 \
      --netrc-file "$temporary_dir/local-bearer.netrc" \
      --header 'Content-Type: application/x-www-form-urlencoded' \
      --data-binary @- --output /dev/null \
      http://localhost:8082/realms/commerce/protocol/openid-connect/logout
  local_bearer_session=""
}

verify_mixed_authentication() {
  local cookie_jar="$1"
  local csrf_token="$2"
  local idempotency_key="$3"
  local authorization="$temporary_dir/local-bearer.headers"
  local response="$temporary_dir/mixed-auth-probe.json"

  verification_step="maintainer: obtain a local bearer token for mixed credentials"
  printf 'machine localhost login identity-access-local-maintainer password %s\n' \
    "$IDENTITY_LOCAL_BEARER_CLIENT_SECRET" > "$temporary_dir/local-bearer.netrc"
  local_bearer_session="$(curl --silent --show-error --fail --max-time 5 \
    --netrc-file "$temporary_dir/local-bearer.netrc" \
    --data-urlencode 'grant_type=password' \
    --data-urlencode 'username=synthetic-maintainer' \
    --data-urlencode "password=$IDENTITY_FIXTURE_MAINTAINER_PASSWORD" \
    http://localhost:8082/realms/commerce/protocol/openid-connect/token)"
  jq -er '"Authorization: Bearer " + .access_token' <<<"$local_bearer_session" > "$authorization"

  local status
  local scenario
  for scenario in csrf origin; do
    local origin='http://localhost:8080'
    local csrf='invalid-csrf-token'
    if [[ "$scenario" == "origin" ]]; then
      origin='https://different.example'
      csrf="$csrf_token"
    fi
    verification_step="maintainer: reject invalid $scenario with both cookie and bearer present"
    status="$(curl --silent --show-error --max-time 5 \
      --cookie "$cookie_jar" \
      --header "@$authorization" \
      --header 'Content-Type: application/json' \
      --header "Origin: $origin" \
      --header "X-CSRF-TOKEN: $csrf" \
      --header "Idempotency-Key: $idempotency_key" \
      --data '{"purpose":"COM_46_AUTHORIZATION_GATE"}' \
      --output "$response" --write-out '%{http_code}' \
      http://localhost:8080/api/v1/catalog/authorization-probes)"
    [[ "$status" == "403" ]]
    jq -e '.status == 403 and .type == "urn:commerce:problem:csrf-rejected"' "$response" >/dev/null
  done
  close_local_bearer_session
  echo "BFF origin and CSRF controls with mixed credentials: PASS"
}

verify_catalog_authorization_gate() {
  local name="$1"
  local cookie_jar="$2"
  local csrf_response="$3"
  local csrf_token
  local idempotency_key
  local first_response="$temporary_dir/$name-catalog-probe-first.json"
  local replay_response="$temporary_dir/$name-catalog-probe-replay.json"
  local rejected_csrf_response="$temporary_dir/$name-catalog-probe-rejected-csrf.json"
  local probe_headers="$temporary_dir/$name-catalog-probe.headers"
  local first_status
  local replay_status
  local rejected_csrf_status

  csrf_token="$(jq -er '.token' "$csrf_response")"
  idempotency_key="$(openssl rand -hex 16)"
  if [[ "$name" == "maintainer" ]]; then
    verification_step="$name: reject the catalog probe with an invalid CSRF token"
    rejected_csrf_status="$(curl --silent --show-error --max-time 5 \
      --request POST \
      --cookie "$cookie_jar" \
      --header 'Content-Type: application/json' \
      --header 'Origin: http://localhost:8080' \
      --header 'Sec-Fetch-Site: same-origin' \
      --header 'X-CSRF-TOKEN: invalid-csrf-token' \
      --header "Idempotency-Key: $idempotency_key" \
      --data '{"purpose":"COM_46_AUTHORIZATION_GATE"}' \
      --output "$rejected_csrf_response" \
      --write-out '%{http_code}' \
      http://localhost:8080/api/v1/catalog/authorization-probes)"
    [[ "$rejected_csrf_status" == "403" ]]
    jq -e '.status == 403 and .code == "CSRF_REJECTED"' "$rejected_csrf_response" >/dev/null
    if [[ "$local_bearer_enabled" == "true" ]]; then
      verify_mixed_authentication "$cookie_jar" "$csrf_token" "$idempotency_key"
    fi
  fi
  verification_step="$name: invoke the catalog authorization probe"
  first_status="$(curl --silent --show-error --max-time 5 \
    --request POST \
    --cookie "$cookie_jar" \
    --header 'Content-Type: application/json' \
    --header 'Origin: http://localhost:8080' \
    --header 'Sec-Fetch-Site: same-origin' \
    --header "X-CSRF-TOKEN: $csrf_token" \
    --header "Idempotency-Key: $idempotency_key" \
    --data '{"purpose":"COM_46_AUTHORIZATION_GATE"}' \
    --dump-header "$probe_headers" \
    --output "$first_response" \
    --write-out '%{http_code}' \
    http://localhost:8080/api/v1/catalog/authorization-probes)"

  if [[ "$name" == customer* ]]; then
    if [[ "$first_status" != "403" ]]; then
      printf 'Customer catalog probe returned HTTP %s with code %s.\n' \
        "$first_status" "$(jq -r '.code // "missing"' "$first_response")" >&2
      awk -F '\t' 'NF == 7 { print "Cookie metadata:", $1, $3, $4, $6 }' "$cookie_jar" >&2
      if grep -qi '^set-cookie: commerce-session=;' "$probe_headers"; then
        printf 'Identity Access cleared the BFF session during the probe.\n' >&2
      fi
      false
    fi
    jq -e '.status == 403 and .code == "FORBIDDEN"' "$first_response" >/dev/null
    return
  fi

  if [[ "$name" != "maintainer" || "$first_status" != "201" ]]; then
    printf 'Maintainer catalog probe returned HTTP %s with code %s and title %s.\n' \
      "$first_status" \
      "$(jq -r '.code // "missing"' "$first_response")" \
      "$(jq -r '.title // "missing"' "$first_response")" >&2
    jq -c . "$first_response" >&2 || true
    false
  fi
  jq -e '.version == 0 and (.probeId | type == "string")' "$first_response" >/dev/null
  verification_step="$name: replay the catalog authorization probe"
  replay_status="$(curl --silent --show-error --max-time 5 \
    --request POST \
    --cookie "$cookie_jar" \
    --header 'Content-Type: application/json' \
    --header 'Origin: http://localhost:8080' \
    --header 'Sec-Fetch-Site: same-origin' \
    --header "X-CSRF-TOKEN: $csrf_token" \
    --header "Idempotency-Key: $idempotency_key" \
    --data '{"purpose":"COM_46_AUTHORIZATION_GATE"}' \
    --output "$replay_response" \
    --write-out '%{http_code}' \
    http://localhost:8080/api/v1/catalog/authorization-probes)"
  if [[ "$replay_status" != "200" ]]; then
    printf 'Maintainer catalog probe replay returned HTTP %s with code %s and title %s.\n' \
      "$replay_status" \
      "$(jq -r '.code // "missing"' "$replay_response")" \
      "$(jq -r '.title // "missing"' "$replay_response")" >&2
    jq -c . "$replay_response" >&2 || true
    false
  fi
  [[ "$(jq -er '.probeId' "$first_response")" == "$(jq -er '.probeId' "$replay_response")" ]]
}

verify_rejected_login() {
  local name="$1"
  local username="$2"
  local password="$3"
  local cookie_jar="$temporary_dir/$name.cookies"
  local login_action
  local callback_headers="$temporary_dir/$name-callback.headers"
  local callback_response="$temporary_dir/$name-callback.json"
  local callback_url

  verification_step="$name: initiate Keycloak login"
  login_action="$(login_action_for "$(start_login "$name")" "$cookie_jar" "$temporary_dir/$name-login.html")"
  verification_step="$name: validate Keycloak login action"
  curl --fail --silent --show-error --max-time 5 \
    --cookie "$cookie_jar" \
    --cookie-jar "$cookie_jar" \
    --dump-header "$callback_headers" \
    --output /dev/null \
    --data-urlencode "username=$username" \
    --data-urlencode "password=$password" \
    --data-urlencode 'credentialId=' \
    "$login_action"
  verification_step="$name: read authorization callback redirect"
  callback_url="$(awk 'tolower($1) == "location:" { print $2 }' "$callback_headers" | tr -d '\r')"
  verification_step="$name: validate authorization callback redirect"
  [[ "$callback_url" == http://localhost:8080/login/oauth2/code/keycloak\?* ]]
  verification_step="$name: complete rejected callback"
  [[ "$(curl --silent --show-error --max-time 5 \
    --cookie "$cookie_jar" \
    --cookie-jar "$cookie_jar" \
    --dump-header "$callback_headers" \
    --output "$callback_response" \
    --write-out '%{http_code}' \
    "$callback_url")" == "401" ]]
  verification_step="$name: validate safe rejection response"
  jq -e '
    .type == "urn:commerce:problem:authentication-failed"
    and .title == "Authentication failed"
    and .status == 401
  ' "$callback_response" >/dev/null
  verification_step="$name: confirm rejected login has no BFF session"
  ! grep -qi '^set-cookie: commerce-session=' "$callback_headers"
}

verify_bff_logout() {
  local name="$1"
  local cookie_jar="$temporary_dir/$name.cookies"
  local csrf_token
  csrf_token="$(jq -er '.token' "$temporary_dir/$name-csrf.json")"
  verification_step="$name: end the BFF login"
  [[ "$(curl --silent --show-error --max-time 5 \
    --request POST --cookie "$cookie_jar" \
    --header 'Origin: http://localhost:8080' \
    --header "X-CSRF-Token: $csrf_token" \
    --output /dev/null --write-out '%{http_code}' \
    http://localhost:8080/api/v1/session/logout)" == "204" ]]
  verification_step="$name: reject the copied BFF session cookie"
  [[ "$(curl --silent --show-error --max-time 5 \
    --cookie "$cookie_jar" --output /dev/null --write-out '%{http_code}' \
    http://localhost:8080/bff/csrf)" == "401" ]]
}

verify_id_token_claim_contract customer synthetic-customer "$IDENTITY_FIXTURE_CUSTOMER_PASSWORD" CUSTOMER
verify_id_token_claim_contract maintainer synthetic-maintainer "$IDENTITY_FIXTURE_MAINTAINER_PASSWORD" CATALOG_MAINTAINER
verify_registration_entrypoint
verify_registration_bypasses_are_rejected
verify_accepted_login customer synthetic-customer "$IDENTITY_FIXTURE_CUSTOMER_PASSWORD"
verify_customer_account_binding
if [[ "$local_bearer_enabled" == "true" ]]; then
  verify_accepted_login customer-b synthetic-customer-b "$IDENTITY_FIXTURE_CUSTOMER_B_PASSWORD"
  verification_step="customer: use the same private resource through both login modes"
  python3 scripts/verify-local-customer-runtime.py --bff "$temporary_dir/customer.cookies" \
    "$temporary_dir/customer-csrf.json" "$temporary_dir/customer-b.cookies"
  verify_bff_logout customer-b
else
  verify_bff_logout customer
fi
verify_accepted_login maintainer synthetic-maintainer "$IDENTITY_FIXTURE_MAINTAINER_PASSWORD"
if [[ "$local_bearer_enabled" == "true" ]]; then
  verification_step="maintainer: deny BFF access to customer resources"
  [[ "$(curl --silent --show-error --max-time 5 \
      --cookie "$temporary_dir/maintainer.cookies" --output /dev/null --write-out '%{http_code}' \
      http://localhost:8080/api/v1/local/customer-resources/00000000-0000-0000-0000-000000000000)" == "403" ]]
  verification_step="maintainer: end the BFF login and verify Catalog and refresh denial"
  python3 scripts/verify-local-customer-runtime.py --bff-maintainer "$temporary_dir/maintainer.cookies" \
    "$temporary_dir/maintainer-csrf.json"
else
  verify_bff_logout maintainer
fi
verify_rejected_login non-maintainer synthetic-non-maintainer "$IDENTITY_FIXTURE_NON_MAINTAINER_PASSWORD"
assign_mixed_actor_roles
verify_rejected_login mixed-role synthetic-non-maintainer "$IDENTITY_FIXTURE_NON_MAINTAINER_PASSWORD"
remove_mixed_actor_roles
verify_registration_start_limit

echo "BFF OIDC role-boundary flow: PASS"
