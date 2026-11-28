#!/usr/bin/env python3
"""Verify customer fixture identity and logout across restarts in the local Compose stack."""

import base64
import json
from pathlib import Path
import subprocess
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener


KEYCLOAK = "http://localhost:8082"
ISSUER = f"{KEYCLOAK}/realms/commerce"
OIDC = f"{ISSUER}/protocol/openid-connect"
GATEWAY = "http://localhost:8080"
RESOURCE_PATH = "/api/v1/local/customer-resources"
CLIENT = "identity-access-local-customer"
ROOT = Path(__file__).resolve().parent.parent
COMPOSE = ("docker", "compose", "--env-file", ".env", "-f", "deployment/local/compose.yaml",
           "-f", "deployment/local/compose.customer.yaml")


class NoRedirects(HTTPRedirectHandler):
    def redirect_request(self, request, file, code, message, headers, new_url):
        return None


http = build_opener(ProxyHandler({}), NoRedirects())


def exchange(url, method="GET", headers=None, data=None):
    try:
        response = http.open(Request(url, data=data, headers=headers or {}, method=method), timeout=5)
    except HTTPError as error:
        response = error
    with response:
        raw = response.read()
        return response.status, json.loads(raw) if raw else None


def expect(url, expected, **options):
    status, result = exchange(url, **options)
    if status != expected:
        raise RuntimeError(f"Expected HTTP {expected} at {url}, received {status}")
    return result


def bearer(token):
    return {"Authorization": f"Bearer {token}"}


def oidc(path, expected, **form):
    return expect(f"{OIDC}/{path}", expected, method="POST", data=urlencode(form).encode(),
                  headers={"Authorization": f"Basic {client_auth}",
                           "Content-Type": "application/x-www-form-urlencoded"})


def login(username, password):
    return oidc("token", 200, grant_type="password", username=username, password=password)


def claims(token):
    payload = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))


def logout(session):
    oidc("logout", 204, refresh_token=session["refresh_token"])


def await_ready(url):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        try:
            expect(url, 200)
            return
        except (RuntimeError, URLError, ConnectionError, TimeoutError, ValueError):
            time.sleep(1)
    raise RuntimeError(f"Service did not become ready at {url}")


def verify_private_ingress(token, path):
    response = subprocess.check_output((*COMPOSE, "exec", "-T", "identity-access-service", "curl",
                                        "--silent", "--max-time", "5", "--output", "/dev/null",
                                        "--write-out", "%{http_code}", "--config", "-"),
                                       input=f'url = "http://local-customer-mock:8080{path}"\n'
                                             f'header = "Authorization: Bearer {token}"\n',
                                       cwd=ROOT, text=True)
    if response != "403":
        raise RuntimeError("The mock accepted a direct request without the ingress credential")
    mock = subprocess.check_output((*COMPOSE, "ps", "-q", "local-customer-mock"), cwd=ROOT, text=True).strip()
    published = subprocess.check_output(("docker", "port", mock), cwd=ROOT, text=True)
    if published:
        raise RuntimeError("The mock has a published port")
    print("Mock denies a valid customer token on direct ingress: PASS", flush=True)


def verify_profile(session, username, password):
    token = session["access_token"]
    before = claims(token)["customer_account_id"]
    profile_url = f"{ISSUER}/account/"
    headers = {**bearer(token), "Content-Type": "application/json", "Accept": "application/json"}
    profile = expect(profile_url, 200, headers=headers)
    if "customer_account_id" in profile.get("attributes", {}):
        raise RuntimeError("The managed account attribute is visible in the customer profile API")
    update = {key: profile[key] for key in ("username", "firstName", "lastName", "email")}
    update["attributes"] = {"customer_account_id": ["6837be6a-d85a-4beb-a6d8-95c41f35d36c"]}
    status, _ = exchange(profile_url, method="POST", headers=headers, data=json.dumps(update).encode())
    if status not in (200, 204, 400, 403):
        raise RuntimeError(f"The customer profile update returned HTTP {status}")
    fresh = login(username, password)
    try:
        if claims(fresh["access_token"])["customer_account_id"] != before:
            raise RuntimeError("The profile API changed the signed account attribute")
    finally:
        logout(fresh)
    print("Keycloak profile update cannot change the account claim: PASS", flush=True)


def verify_restart(first, second):
    token = first["access_token"]
    first_claims = claims(token)
    second_claims = claims(second["access_token"])
    path = f"{RESOURCE_PATH}/{first_claims['customer_account_id']}"
    expect(f"{GATEWAY}{path}?view=fixture", 200, headers=bearer(token))
    logout(first)
    subprocess.run((*COMPOSE, "restart", "keycloak", "local-customer-mock"), cwd=ROOT, check=True)
    await_ready(f"{ISSUER}/.well-known/openid-configuration")
    subprocess.run((*COMPOSE, "restart", "identity-access-service"), cwd=ROOT, check=True)
    await_ready(f"{GATEWAY}/actuator/health/readiness")
    if first_claims["exp"] <= time.time():
        raise RuntimeError("The copied token expired before the restart check")
    expect(f"{GATEWAY}{path}", 401, headers=bearer(token))
    denied = oidc("token", 400, grant_type="refresh_token", refresh_token=first["refresh_token"])
    if denied.get("error") != "invalid_grant":
        raise RuntimeError("Keycloak returned an unexpected refresh denial")
    expect(f"{GATEWAY}{RESOURCE_PATH}/{second_claims['customer_account_id']}", 200,
           headers=bearer(second["access_token"]))
    print("Restart preserves customer logout and the independent login: PASS", flush=True)
    return first_claims["customer_account_id"], second_claims["customer_account_id"]


def verify_log_redaction(config, *sessions):
    services = ("keycloak", "identity-access-service", "local-customer-mock")
    logs = subprocess.check_output((*COMPOSE, "logs", *services), cwd=ROOT, text=True)
    sensitive = {config[key] for key in ("KEYCLOAK_ADMIN_PASSWORD", "IDENTITY_LOCAL_CUSTOMER_CLIENT_SECRET",
                                        "IDENTITY_LOCAL_CUSTOMER_MOCK_INGRESS_KEY", "IDENTITY_FIXTURE_CUSTOMER_PASSWORD",
                                        "IDENTITY_FIXTURE_CUSTOMER_B_PASSWORD")}
    sensitive.add(client_auth)
    sensitive.update(session[name] for session in sessions for name in ("access_token", "refresh_token"))
    if any(value in logs for value in sensitive):
        raise RuntimeError("A local customer credential or token was present in a service log")
    print("Local customer credentials and token canary: PASS", flush=True)


if __name__ == "__main__":
    config = dict(line.split("=", 1) for line in (ROOT / ".env").read_text().splitlines()
                  if line and not line.startswith("#") and "=" in line)
    client_auth = base64.b64encode(f"{CLIENT}:{config['IDENTITY_LOCAL_CUSTOMER_CLIENT_SECRET']}".encode()).decode()
    fixtures = (("synthetic-customer", config["IDENTITY_FIXTURE_CUSTOMER_PASSWORD"]),
                ("synthetic-customer-b", config["IDENTITY_FIXTURE_CUSTOMER_B_PASSWORD"]))
    first = login(*fixtures[0])
    try:
        second = login(*fixtures[1])
        try:
            first_token = first["access_token"]
            verify_private_ingress(first_token, f"{RESOURCE_PATH}/{claims(first_token)['customer_account_id']}")
            verify_profile(first, *fixtures[0])
            expected = verify_restart(first, second)
        finally:
            logout(second)
    finally:
        logout(first)

    for fixture, account_id in zip(fixtures, expected, strict=True):
        fresh = login(*fixture)
        try:
            if claims(fresh["access_token"])["customer_account_id"] != account_id:
                raise RuntimeError("Repeat initialization changed the customer account ID")
        finally:
            logout(fresh)
    print("Repeat initialization preserves both account IDs: PASS", flush=True)
    verify_log_redaction(config, first, second)
