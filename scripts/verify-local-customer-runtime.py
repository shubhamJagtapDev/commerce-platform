#!/usr/bin/env python3
"""Verify customer fixture identity and logout across restarts in the local Compose stack."""

import base64
import hashlib
from http.cookiejar import CookieJar, DefaultCookiePolicy, MozillaCookieJar
import json
from pathlib import Path
import secrets
import subprocess
import sys
import time
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qs, urlencode, urlparse
from urllib.request import HTTPCookieProcessor, HTTPRedirectHandler, ProxyHandler, Request, build_opener


KEYCLOAK = "http://localhost:8082"
ISSUER = f"{KEYCLOAK}/realms/commerce"
OIDC = f"{ISSUER}/protocol/openid-connect"
GATEWAY = "http://localhost:8080"
SESSION_LOGOUT = f"{GATEWAY}/api/v1/session/logout"
RESOURCE_PATH = "/api/v1/local/customer-resources"
CLIENT = "identity-access-local-customer"
BFF_CLIENT = "identity-access-bff"
ROOT = Path(__file__).resolve().parent.parent
COMPOSE = ("docker", "compose", "--env-file", ".env", "-f", "deployment/local/compose.yaml",
           "-f", "deployment/local/compose.customer.yaml")


class NoRedirects(HTTPRedirectHandler):
    def redirect_request(self, request, file, code, message, headers, new_url):
        return None


http = build_opener(ProxyHandler({}), NoRedirects())


def request(url, method="GET", headers=None, data=None, opener=http):
    try:
        return opener.open(Request(url, data=data, headers=headers or {}, method=method), timeout=5)
    except HTTPError as error:
        return error


def exchange(url, **options):
    with request(url, **options) as response:
        raw = response.read()
        return response.status, json.loads(raw) if raw else None


def expect(url, expected, **options):
    status, result = exchange(url, **options)
    if status != expected:
        raise RuntimeError(f"Expected HTTP {expected} at {url}, received {status}")
    return result


def bearer(token):
    return {"Authorization": f"Bearer {token}"}


def oidc(path, expected, *, authorization=None, **form):
    return expect(f"{OIDC}/{path}", expected, method="POST", data=urlencode(form).encode(),
                  headers={"Authorization": f"Basic {authorization or client_auth}",
                           "Content-Type": "application/x-www-form-urlencoded"})


def login(username, password):
    return oidc("token", 200, grant_type="password", username=username, password=password)


def claims(token):
    payload = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))


def logout(session):
    oidc("logout", 204, refresh_token=session["refresh_token"])


def expect_refresh_denied(session, authorization=None):
    denied = oidc("token", 400, grant_type="refresh_token", refresh_token=session["refresh_token"],
                  authorization=authorization)
    if denied.get("error") != "invalid_grant":
        raise RuntimeError("Keycloak returned an unexpected refresh denial")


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
    expect_refresh_denied(first)
    expect(f"{GATEWAY}{RESOURCE_PATH}/{second_claims['customer_account_id']}", 200,
           headers=bearer(second["access_token"]))
    print("Restart preserves customer logout and the independent login: PASS", flush=True)
    return first_claims["customer_account_id"], second_claims["customer_account_id"]


def verify_log_redaction(config, *sessions, extra_canaries=()):
    services = ("keycloak", "identity-access-service", "local-customer-mock")
    logs = subprocess.check_output((*COMPOSE, "logs", *services), cwd=ROOT, text=True)
    sensitive = {config[key] for key in ("KEYCLOAK_ADMIN_PASSWORD", "IDENTITY_LOCAL_CUSTOMER_CLIENT_SECRET",
                                        "IDENTITY_LOCAL_CUSTOMER_MOCK_INGRESS_KEY", "IDENTITY_FIXTURE_CUSTOMER_PASSWORD",
                                        "IDENTITY_FIXTURE_CUSTOMER_B_PASSWORD")}
    sensitive.add(client_auth)
    sensitive.update(extra_canaries)
    sensitive.update(session[name] for session in sessions for name in ("access_token", "refresh_token"))
    if any(value in logs for value in sensitive):
        raise RuntimeError("A local customer credential or token was present in a service log")
    print("Local customer credentials and token canary: PASS", flush=True)


def set_fixture_status(account_id, previous, next_status):
    result = subprocess.run((*COMPOSE, "exec", "-T", "postgres", "psql", "-U", "postgres",
                             "-d", "identity_access", "-Atq", "-v", "ON_ERROR_STOP=1",
                             "-v", f"account_id={account_id}", "-v", f"previous={previous}",
                             "-v", f"next_status={next_status}"),
                            input="""UPDATE customer_account SET status = :'next_status'
                                     WHERE account_id = :'account_id' AND status = :'previous'
                                     RETURNING account_id;""",
                            cwd=ROOT, text=True, capture_output=True, check=True)
    if result.stdout.strip() != account_id:
        raise RuntimeError("Could not change the synthetic customer account status")


def token_for_existing_keycloak_login(jar, authorization):
    # A second code exchange on the same Keycloak SSO login provides a refresh
    # token for the runtime check without reading any token from the BFF.
    # Match curl's secure-cookie exception for the loopback Keycloak origin.
    provider_cookies = CookieJar(policy=DefaultCookiePolicy(secure_protocols=("http", "https")))
    for cookie in jar:
        if cookie.name != "commerce-session":
            provider_cookies.set_cookie(cookie)
    provider_browser = build_opener(ProxyHandler({}), NoRedirects(), HTTPCookieProcessor(provider_cookies))
    verifier = secrets.token_urlsafe(48)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
    redirect = f"{GATEWAY}/login/oauth2/code/keycloak"
    state = secrets.token_urlsafe(24)
    authorize = urlencode({"client_id": BFF_CLIENT, "redirect_uri": redirect, "response_type": "code",
                           "code_challenge": challenge, "code_challenge_method": "S256", "scope": "openid",
                           "prompt": "none", "state": state})
    with request(f"{OIDC}/auth?{authorize}", opener=provider_browser) as response:
        location = urlparse(response.headers.get("Location", ""))
        query = parse_qs(location.query)
        if (response.status != 302 or location._replace(query="").geturl() != redirect
                or query.get("state") != [state] or "code" not in query):
            reason = "login required" if query.get("error") == ["login_required"] else f"HTTP {response.status}"
            raise RuntimeError(f"Could not verify the current Keycloak browser login ({reason})")
    return oidc("token", 200, authorization=authorization, grant_type="authorization_code",
                code=query["code"][0], redirect_uri=redirect, code_verifier=verifier)


def load_browser_cookies(cookie_jar):
    jar = MozillaCookieJar(cookie_jar)
    jar.load(ignore_discard=True)
    # curl stores host-only cookies as localhost. urllib uses localhost.local.
    for stored in list(jar):
        if stored.domain == "localhost" and not stored.domain_specified:
            jar.clear(stored.domain, stored.path, stored.name)
            stored.domain = "localhost.local"
            jar.set_cookie(stored)
    return jar


def verify_bff(cookie_jar, csrf_file, second_cookie_jar, fixtures, config):
    jar = load_browser_cookies(cookie_jar)
    browser = build_opener(ProxyHandler({}), NoRedirects(), HTTPCookieProcessor(jar))
    second_browser = build_opener(ProxyHandler({}), NoRedirects(),
                                  HTTPCookieProcessor(load_browser_cookies(second_cookie_jar)))
    cookie = next(cookie for cookie in jar if cookie.name == "commerce-session")
    if "." in cookie.value:
        raise RuntimeError("The browser received a non-opaque session cookie")
    bff_auth = base64.b64encode(f"{BFF_CLIENT}:{config['IDENTITY_OIDC_CLIENT_SECRET']}".encode()).decode()
    copied_bff_login = token_for_existing_keycloak_login(jar, bff_auth)
    csrf = json.loads(Path(csrf_file).read_text())["token"]
    first = login(*fixtures[0])
    second = login(*fixtures[1])
    try:
        account_id = claims(first["access_token"])["customer_account_id"]
        other_id = claims(second["access_token"])["customer_account_id"]
        own = f"{GATEWAY}{RESOURCE_PATH}/{account_id}"
        other = f"{GATEWAY}{RESOURCE_PATH}/{other_id}"
        headers = {"Origin": GATEWAY, "X-CSRF-Token": csrf, "Content-Type": "application/json"}
        body = json.dumps({"value": "bff-owned"}).encode()
        if expect(own, 200, opener=browser)["accountId"] != account_id:
            raise RuntimeError("The BFF and bearer logins have different customer account IDs")
        if account_id == other_id or expect(other, 200, opener=second_browser)["accountId"] != other_id:
            raise RuntimeError("The second customer does not have a distinct account through both login modes")
        expect(own, 404, opener=second_browser)
        expect(own, 403, method="PUT", opener=browser, headers={**headers, "X-CSRF-Token": "invalid"}, data=body)
        expect(own, 403, method="PUT", opener=browser,
               headers={**headers, **bearer(first["access_token"]), "X-CSRF-Token": "invalid"}, data=body)
        expect(own, 403, method="PUT", opener=browser, headers={**headers, "Origin": "https://different.example"},
               data=body)
        expect(other, 404, opener=browser, headers={"X-Customer-Account-Id": other_id})
        expect(other, 404, method="PUT", opener=browser, headers=headers, data=body)
        expect(other, 404, headers={**bearer(first["access_token"]), "X-Customer-Account-Id": other_id})
        expect(other, 404, method="PUT",
               headers={**bearer(first["access_token"]), "Content-Type": "application/json"}, data=body)
        expect(own, 200, method="PUT", opener=browser, headers=headers, data=body)
        if expect(own, 200, headers=bearer(first["access_token"]))["value"] != "bff-owned":
            raise RuntimeError("The two login modes did not use the same resource")
        copied_cookie = {"Cookie": f"{cookie.name}={cookie.value}"}
        set_fixture_status(account_id, "ACTIVE", "DISABLED")
        try:
            expect(own, 401, headers=copied_cookie)
            expect(own, 401, headers=bearer(first["access_token"]))
            expect(other, 200, opener=second_browser)
        finally:
            set_fixture_status(account_id, "DISABLED", "ACTIVE")
        expect(SESSION_LOGOUT, 403, method="POST", opener=browser,
               headers={**headers, "X-CSRF-Token": "invalid"})
        expect(SESSION_LOGOUT, 403, method="POST", opener=browser,
               headers={**headers, "Origin": "https://different.example"})
        independent = login(*fixtures[0])
        try:
            expect(own, 200, headers=bearer(independent["access_token"]))
        finally:
            logout(independent)
        expect(own, 401, headers=bearer(independent["access_token"]))
        expect_refresh_denied(independent)
        expect(own, 200, opener=browser)
        bff_token = copied_bff_login["access_token"]
        bff_claims = claims(bff_token)
        if bff_claims["customer_account_id"] != account_id or bff_claims["sid"] == claims(first["access_token"])["sid"]:
            raise RuntimeError("The two login modes did not establish independent sessions for the same account")
        if oidc("token/introspect", 200, authorization=bff_auth, token=bff_token).get("active") is not True:
            raise RuntimeError("The BFF login was not active before logout")
        subprocess.run((*COMPOSE, "pause", "keycloak"), cwd=ROOT, check=True)
        try:
            expect(SESSION_LOGOUT, 503, method="POST", opener=browser, headers=headers)
            expect(own, 401, opener=browser)
        finally:
            subprocess.run((*COMPOSE, "unpause", "keycloak"), cwd=ROOT, check=True)
        expect(SESSION_LOGOUT, 204, method="POST", opener=browser, headers=headers)
        expect(own, 401, headers=copied_cookie)
        expect(own, 401, headers={**bearer(first["access_token"]), **copied_cookie})
        expect(SESSION_LOGOUT, 204, method="POST", headers={**headers, **copied_cookie})
        with request(SESSION_LOGOUT, method="POST", headers={"Origin": "https://different.example"}) as response:
            if response.status != 204 or response.headers.get("Set-Cookie") is not None:
                raise RuntimeError("A logout without a session changed the browser cookie")
        if any(cookie.name == "commerce-session" for cookie in jar):
            raise RuntimeError("BFF logout did not clear the session cookie")
        if oidc("token/introspect", 200, authorization=bff_auth, token=bff_token).get("active") is not False:
            raise RuntimeError("Keycloak still considers the BFF login active after logout")
        expect_refresh_denied(copied_bff_login, bff_auth)
        expect(own, 200, headers=bearer(first["access_token"]))
    finally:
        logout(second)
        logout(first)
    print("BFF and local bearer customer ownership, browser write controls, and isolated BFF logout: PASS", flush=True)
    verify_log_redaction(config, first, second, copied_bff_login,
                         extra_canaries=(cookie.value, bff_auth, config["IDENTITY_OIDC_CLIENT_SECRET"]))


def verify_bff_maintainer(cookie_jar, csrf_file, config):
    jar = load_browser_cookies(cookie_jar)
    browser = build_opener(ProxyHandler({}), NoRedirects(), HTTPCookieProcessor(jar))
    cookie = next(cookie for cookie in jar if cookie.name == "commerce-session")
    authorization = base64.b64encode(f"{BFF_CLIENT}:{config['IDENTITY_OIDC_CLIENT_SECRET']}".encode()).decode()
    copied_login = token_for_existing_keycloak_login(jar, authorization)
    csrf = json.loads(Path(csrf_file).read_text())["token"]
    headers = {"Origin": GATEWAY, "X-CSRF-Token": csrf}
    expect(SESSION_LOGOUT, 204, method="POST", opener=browser, headers=headers)
    expect(f"{GATEWAY}/api/v1/catalog/authorization-probes", 401, method="POST",
           headers={**headers, "Cookie": f"{cookie.name}={cookie.value}", "Content-Type": "application/json",
                    "Idempotency-Key": secrets.token_hex(16)}, data=b'{"purpose":"COM_46_AUTHORIZATION_GATE"}')
    if oidc("token/introspect", 200, authorization=authorization,
            token=copied_login["access_token"]).get("active") is not False:
        raise RuntimeError("Keycloak still considers the maintainer BFF login active after logout")
    expect_refresh_denied(copied_login, authorization)
    print("BFF maintainer logout denies the copied cookie at Catalog and denies refresh: PASS", flush=True)


if __name__ == "__main__":
    config = dict(line.split("=", 1) for line in (ROOT / ".env").read_text().splitlines()
                  if line and not line.startswith("#") and "=" in line)
    client_auth = base64.b64encode(f"{CLIENT}:{config['IDENTITY_LOCAL_CUSTOMER_CLIENT_SECRET']}".encode()).decode()
    fixtures = (("synthetic-customer", config["IDENTITY_FIXTURE_CUSTOMER_PASSWORD"]),
                ("synthetic-customer-b", config["IDENTITY_FIXTURE_CUSTOMER_B_PASSWORD"]))
    if len(sys.argv) == 5 and sys.argv[1] == "--bff":
        verify_bff(sys.argv[2], sys.argv[3], sys.argv[4], fixtures, config)
        sys.exit()
    if len(sys.argv) == 4 and sys.argv[1] == "--bff-maintainer":
        verify_bff_maintainer(sys.argv[2], sys.argv[3], config)
        sys.exit()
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
