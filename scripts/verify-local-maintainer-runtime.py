#!/usr/bin/env python3
"""Verify COM-85 against the enabled local Compose stack and its synthetic fixture."""
import base64
import json
import os
from pathlib import Path
import subprocess
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener
from uuid import UUID, uuid4


ISSUER = "http://localhost:8082/realms/commerce"
OIDC = f"{ISSUER}/protocol/openid-connect"
GATEWAY = "http://localhost:8080"
CATALOG = "http://localhost:8081"
COMPOSE = ("docker", "compose", "--env-file", ".env", "-f", "deployment/local/compose.yaml")


class NoRedirects(HTTPRedirectHandler):
    def redirect_request(self, request, file, code, message, headers, new_url):
        return None


local_http = build_opener(ProxyHandler({}), NoRedirects())


def request(url, expected, *, data=None, headers=None):
    try:
        with local_http.open(Request(url, data=data, headers=headers or {}), timeout=5) as response:
            status, raw = response.status, response.read()
    except HTTPError as failure:
        with failure:
            status, raw = failure.code, failure.read()
    if status != expected:
        raise RuntimeError(f"{url}: expected HTTP {expected}, received {status}")
    return json.loads(raw) if raw else None


def oidc(path, expected, **form):
    return request(f"{OIDC}/{path}", expected, data=urlencode(form).encode(), headers={
        "Authorization": f"Basic {client_auth}",
        "Content-Type": "application/x-www-form-urlencoded",
    })


def login():
    return oidc("token", 200, grant_type="password", username="synthetic-maintainer",
                password=fixture_password)


def claims(token):
    payload = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))


def probe(token, expected, problem=None, *, base=GATEWAY):
    result = request(f"{base}/api/v1/catalog/authorization-probes", expected,
                     data=b'{"purpose":"COM_46_AUTHORIZATION_GATE"}', headers={
                         "Authorization": f"Bearer {token}",
                         "Content-Type": "application/json",
                         "Idempotency-Key": str(uuid4()),
                         "X-Authenticated-Subject": str(uuid4()),
                     })
    if problem and result.get("code") != problem:
        raise RuntimeError("The probe returned an unexpected Problem code")
    return result


def sql(database, statement, **parameters):
    variables = [part for name, value in parameters.items() for part in ("-v", f"{name}={value}")]
    result = subprocess.run((*COMPOSE, "exec", "-T", "postgres", "psql", "-U", "postgres",
                             "-d", database, "-Atq", "-v", "ON_ERROR_STOP=1", *variables),
                            input=statement, text=True, capture_output=True, check=True)
    return result.stdout.strip()


def catalog_state():
    return sql("catalog", """
        SELECT (SELECT count(*) FROM catalog_authorization_probe),
               (SELECT count(*) FROM catalog_command_idempotency);
    """)


def verify_forwarded_identity(session, subject):
    token = session["access_token"]
    probe_id = UUID(probe(token, 201)["probeId"])
    matches = sql("catalog", """
        SELECT count(*) FROM catalog_command_idempotency
        WHERE result_probe_id = :'probe_id' AND issuer = :'issuer' AND subject = :'subject';
    """, probe_id=probe_id, issuer=ISSUER, subject=subject)
    if matches != "1":
        raise RuntimeError("Catalog did not persist the verified issuer and subject")

    before = catalog_state()
    header, payload, signature = token.split(".")
    replacement = "B" if signature[0] == "A" else "A"
    probe(f"{header}.{payload}.{replacement}{signature[1:]}", 401, "AUTHENTICATION_REQUIRED")
    if catalog_state() != before:
        raise RuntimeError("An invalid token changed Catalog probe or idempotency state")
    print("Verified principal was forwarded and invalid credentials caused no mutation: PASS", flush=True)


def verify_grants(session, subject):
    grant_id = UUID(sql("catalog", """
        SELECT id FROM catalog_maintainer_grant
        WHERE issuer = :'issuer' AND subject = :'subject' AND status = 'ACTIVE';
    """, issuer=ISSUER, subject=subject))
    before = catalog_state()
    try:
        sql("catalog", """
            UPDATE catalog_maintainer_grant SET subject = :'unused_subject' WHERE id = :'grant_id';
        """, unused_subject=uuid4(), grant_id=grant_id)
        fresh_session = login()
        try:
            probe(fresh_session["access_token"], 403, "FORBIDDEN")
            count = sql("catalog", """
                SELECT count(*) FROM catalog_maintainer_grant WHERE issuer = :'issuer' AND subject = :'subject';
            """, issuer=ISSUER, subject=subject)
            if count != "0":
                raise RuntimeError("Login restored the missing Catalog grant")
        finally:
            oidc("logout", 204, refresh_token=fresh_session["refresh_token"])
        sql("catalog", """
            UPDATE catalog_maintainer_grant
            SET subject = :'subject', status = 'REVOKED', revoked_at = now()
            WHERE id = :'grant_id';
        """, subject=subject, grant_id=grant_id)
        probe(session["access_token"], 403, "FORBIDDEN")
        if catalog_state() != before:
            raise RuntimeError("A denied command changed Catalog probe or idempotency state")
    finally:
        sql("catalog", """
            UPDATE catalog_maintainer_grant
            SET subject = :'subject', status = 'ACTIVE', revoked_at = NULL
            WHERE id = :'grant_id';
        """, subject=subject, grant_id=grant_id)
    count = sql("identity_access", """
        SELECT count(*) FROM customer_account WHERE issuer = :'issuer' AND subject = :'subject';
    """, issuer=ISSUER, subject=subject)
    if count != "0":
        raise RuntimeError("Maintainer login created a customer account")
    print("Missing grant, revoked grant, no mutation, and no customer account: PASS", flush=True)


def wait_until_ready(url):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        try:
            request(url, 200)
            return
        except (RuntimeError, URLError, ConnectionError, TimeoutError):
            time.sleep(1)
    raise RuntimeError(f"Service did not become ready at {url}")


def verify_restart(session, independent):
    oidc("logout", 204, refresh_token=session["refresh_token"])
    subprocess.run((*COMPOSE, "restart", "keycloak"), check=True)
    wait_until_ready(f"{ISSUER}/.well-known/openid-configuration")
    subprocess.run((*COMPOSE, "restart", "identity-access-service", "catalog-service"), check=True)
    wait_until_ready(f"{GATEWAY}/actuator/health/readiness")
    wait_until_ready(f"{CATALOG}/actuator/health/readiness")

    token = session["access_token"]
    if claims(token)["exp"] <= time.time():
        raise RuntimeError("The copied access token expired before the restart check")
    probe(token, 401, "AUTHENTICATION_REQUIRED")
    probe(token, 401, "AUTHENTICATION_REQUIRED", base=CATALOG)
    if oidc("token", 400, grant_type="refresh_token", refresh_token=session["refresh_token"])["error"] != "invalid_grant":
        raise RuntimeError("Keycloak returned an unexpected refresh denial")
    probe(independent["access_token"], 201)
    print("Restart preserved logout and the independent login: PASS", flush=True)


if __name__ == "__main__":
    os.chdir(Path(__file__).resolve().parent.parent)
    config = dict(line.split("=", 1) for line in Path(".env").read_text().splitlines()
                  if line and not line.startswith("#") and "=" in line)
    client_secret = config["IDENTITY_LOCAL_BEARER_CLIENT_SECRET"]
    fixture_password = config["IDENTITY_FIXTURE_MAINTAINER_PASSWORD"]
    client_auth = base64.b64encode(f"identity-access-local-maintainer:{client_secret}".encode()).decode()
    first = login()
    try:
        second = login()
        try:
            subject = UUID(claims(first["access_token"])["sub"])
            verify_forwarded_identity(first, subject)
            verify_grants(first, subject)
            verify_restart(first, second)
        finally:
            oidc("logout", 204, refresh_token=second["refresh_token"])
    finally:
        oidc("logout", 204, refresh_token=first["refresh_token"])
    logs = subprocess.check_output((*COMPOSE, "logs", "keycloak", "identity-access-service", "catalog-service"),
                                   text=True)
    sensitive = (client_secret, fixture_password, client_auth, first["access_token"], first["refresh_token"],
                 second["access_token"], second["refresh_token"])
    if any(value in logs for value in sensitive):
        raise RuntimeError("A credential or token was present in the service logs")
    print("Local credentials and token canary: PASS")
