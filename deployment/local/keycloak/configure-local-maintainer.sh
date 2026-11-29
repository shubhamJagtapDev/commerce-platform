#!/bin/sh
set -eu

KCADM=/opt/keycloak/bin/kcadm.sh
CLIENT_ID=identity-access-local-maintainer
FLOW=commerce-local-maintainer-grant
PROVIDER=commerce-local-maintainer
CLIENT_CONFIG=/opt/keycloak/provision/local-maintainer-client.json

customer_client=identity-access-local-customer
customer_uuid="$("$KCADM" get clients -r commerce -q "clientId=$customer_client" --fields id --format csv --noquotes)"
if [ -n "$customer_uuid" ]; then
    "$KCADM" update "clients/$customer_uuid" -r commerce -s enabled=false
fi

bff_uuid="$("$KCADM" get clients -r commerce -q clientId=identity-access-bff --fields id --format csv --noquotes)"
: "${bff_uuid:?BFF client is missing}"
bff_mappers="clients/$bff_uuid/protocol-mappers/models"
bff_mapper_rows="$("$KCADM" get "$bff_mappers" -r commerce --fields id,name --format csv --noquotes)"

reconcile_bff_customer_mapper() {
    mapper_name="$1"
    mapper_id="$(printf '%s\n' "$bff_mapper_rows" | sed -n "s/^\([^,]*\),$mapper_name$/\1/p")"
    if [ "${COMMERCE_LOCAL_CUSTOMER_ENABLED:-false}" != true ] \
        || [ "${COMMERCE_LOCAL_BEARER_ENABLED:-false}" != true ]; then
        if [ -n "$mapper_id" ]; then
            "$KCADM" delete "$bff_mappers/$mapper_id" -r commerce
        fi
        return
    fi

    mapper_type="$2"
    mapper_config="$3"
    set -- -r commerce -s "name=$mapper_name" -s protocol=openid-connect \
        -s "protocolMapper=$mapper_type" -s "config=$mapper_config"
    if [ -z "$mapper_id" ]; then
        "$KCADM" create "$bff_mappers" "$@" >/dev/null
    else
        "$KCADM" update "$bff_mappers/$mapper_id" "$@" -s "id=$mapper_id"
    fi
}

reconcile_bff_customer_mapper local-customer-account-id oidc-usermodel-attribute-mapper \
    '{"user.attribute":"customer_account_id","claim.name":"customer_account_id","jsonType.label":"String","access.token.claim":"true","id.token.claim":"false","userinfo.token.claim":"false","multivalued":"false"}'
reconcile_bff_customer_mapper local-customer-mock-audience oidc-audience-mapper \
    '{"included.client.audience":"local-customer-mock","access.token.claim":"true","introspection.token.claim":"true"}'
reconcile_bff_customer_mapper local-bff-introspection-audience oidc-audience-mapper \
    '{"included.client.audience":"identity-access-bff","access.token.claim":"true","introspection.token.claim":"true"}'

client_uuid="$("$KCADM" get clients -r commerce -q "clientId=$CLIENT_ID" --fields id --format csv --noquotes)"
case "${COMMERCE_LOCAL_BEARER_ENABLED:-false}" in
    false)
        if [ -n "$client_uuid" ]; then
            "$KCADM" update "clients/$client_uuid" -r commerce -s enabled=false
        fi
        exit 0
        ;;
    true) ;;
    *)
        echo "COMMERCE_LOCAL_BEARER_ENABLED must be true or false." >&2
        exit 1
        ;;
esac
: "${IDENTITY_LOCAL_BEARER_CLIENT_SECRET:?Local maintainer client secret is required}"

# Disable any previous client until its grant flow and credentials are reconciled.
if [ -n "$client_uuid" ]; then
    "$KCADM" update "clients/$client_uuid" -r commerce -s enabled=false
fi

find_flow() {
    flow_rows="$("$KCADM" get authentication/flows -r commerce --fields id,alias --format csv --noquotes)" || return
    printf '%s\n' "$flow_rows" | sed -n "s/^\([^,]*\),$FLOW$/\1/p"
}
flow_id="$(find_flow)"
if [ -z "$flow_id" ]; then
    "$KCADM" create 'authentication/flows/direct%20grant/copy' -r commerce -s "newName=$FLOW" >/dev/null
    flow_id="$(find_flow)"
fi
: "${flow_id:?Local maintainer grant flow is missing}"

find_execution() {
    execution_rows="$("$KCADM" get "authentication/flows/$FLOW/executions" \
        -r commerce --fields id,providerId --format csv --noquotes)" || return
    printf '%s\n' "$execution_rows" | sed -n "s/^\([^,]*\),$PROVIDER$/\1/p"
}
execution_id="$(find_execution)"
if [ -z "$execution_id" ]; then
    "$KCADM" create "authentication/flows/$FLOW/executions/execution" -r commerce -s "provider=$PROVIDER" >/dev/null
    execution_id="$(find_execution)"
fi
: "${execution_id:?Local maintainer grant check is missing}"
"$KCADM" update "authentication/flows/$FLOW/executions" -r commerce -n \
    -s "id=$execution_id" -s requirement=REQUIRED -s priority=40

if [ -z "$client_uuid" ]; then
    client_uuid="$("$KCADM" create clients -r commerce -f "$CLIENT_CONFIG" -i -s enabled=false)"
fi
: "${client_uuid:?Local maintainer client is missing}"
"$KCADM" update "clients/$client_uuid" -r commerce -f "$CLIENT_CONFIG" \
    -s "authenticationFlowBindingOverrides.direct_grant=$flow_id" \
    -s "secret=$IDENTITY_LOCAL_BEARER_CLIENT_SECRET" -s enabled=true

echo "Local synthetic maintainer client configured."

if [ "${COMMERCE_LOCAL_CUSTOMER_ENABLED:-false}" = true ]; then
    : "${IDENTITY_LOCAL_CUSTOMER_CLIENT_SECRET:?Local customer client secret is required}"
    customer_config=/opt/keycloak/provision/local-customer-client.json
    if [ -z "$customer_uuid" ]; then
        customer_uuid="$("$KCADM" create clients -r commerce -f "$customer_config" -i)"
    fi
    : "${customer_uuid:?Local customer client is missing}"
    "$KCADM" update "clients/$customer_uuid" -r commerce -f "$customer_config" \
        -s "authenticationFlowBindingOverrides.direct_grant=$flow_id" \
        -s "secret=$IDENTITY_LOCAL_CUSTOMER_CLIENT_SECRET"
fi
