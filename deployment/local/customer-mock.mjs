import { createPublicKey, timingSafeEqual, verify } from 'node:crypto';
import { createServer } from 'node:http';

const issuer = 'http://localhost:8082/realms/commerce';
const jwksUrl = 'http://keycloak:8080/realms/commerce/protocol/openid-connect/certs';
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
const route = /^\/api\/v1\/local\/customer-resources\/([^/]+)$/;
const ingressKey = Buffer.from(process.env.MOCK_INGRESS_KEY ?? '');
const customerClients = new Set(['identity-access-bff', 'identity-access-local-customer']);
const values = new Map();
let keySet;
let keysExpireAt = 0;

if (ingressKey.length === 0) {
  throw new Error('Local mock ingress key is required');
}

function trustedIngress(request) {
  const presented = Buffer.from(request.headers['x-commerce-local-ingress'] ?? '');
  return presented.length === ingressKey.length && timingSafeEqual(presented, ingressKey);
}

async function signingKeys() {
  if (Date.now() >= keysExpireAt) {
    const response = await fetch(jwksUrl, { signal: AbortSignal.timeout(500), redirect: 'error' });
    if (!response.ok) throw new Error('Signing keys are unavailable');
    const { keys } = await response.json();
    if (!Array.isArray(keys) || keys.some((key) => key === null || typeof key !== 'object')) {
      throw new Error('Signing keys are unavailable');
    }
    keySet = keys;
    keysExpireAt = Date.now() + 30_000;
  }
  return keySet;
}

async function accountFromToken(authorization) {
  const parts = /^Bearer ([\w-]+)\.([\w-]+)\.([\w-]+)$/.exec(authorization ?? '');
  if (!parts) return null;

  const [, header, payload, signature] = parts;
  const decode = (encoded) => JSON.parse(Buffer.from(encoded, 'base64url'));
  let kid;
  try {
    const metadata = decode(header);
    if (metadata.alg !== 'RS256' || typeof metadata.kid !== 'string') return null;
    kid = metadata.kid;
  } catch {
    return null;
  }

  const keys = await signingKeys();
  try {
    const jwk = keys.find((key) => key.kid === kid && key.kty === 'RSA' && key.use === 'sig');
    if (!jwk || !verify('RSA-SHA256', Buffer.from(header + '.' + payload),
        createPublicKey({ key: jwk, format: 'jwk' }), Buffer.from(signature, 'base64url'))) {
      return null;
    }

    const claims = decode(payload);
    const now = Date.now() / 1000;
    const roles = claims.realm_access?.roles;
    if (claims.iss !== issuer || !customerClients.has(claims.azp) || claims.typ !== 'Bearer'
        || typeof claims.sub !== 'string' || !claims.sub || typeof claims.sid !== 'string' || !claims.sid
        || !Number.isFinite(claims.exp) || claims.exp <= now
        || (claims.nbf !== undefined && (!Number.isFinite(claims.nbf) || claims.nbf > now))
        || !(claims.aud === 'local-customer-mock'
          || (Array.isArray(claims.aud) && claims.aud.includes('local-customer-mock')))
        || !Array.isArray(roles) || !roles.includes('CUSTOMER') || roles.includes('CATALOG_MAINTAINER')
        || typeof claims.customer_account_id !== 'string' || !uuid.test(claims.customer_account_id)) {
      return null;
    }
    return claims.customer_account_id;
  } catch {
    return null;
  }
}

function write(response, status, body) {
  response.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
  response.end(JSON.stringify(body));
}

function problem(response, status, code, title) {
  const type = 'urn:commerce:problem:' + code.toLowerCase().replaceAll('_', '-');
  response.writeHead(status, { 'Content-Type': 'application/problem+json', 'Cache-Control': 'no-store' });
  response.end(JSON.stringify({ type, title, status, code }));
}

async function replacement(request) {
  try {
    const chunks = [];
    let length = 0;
    for await (const chunk of request) {
      length += chunk.length;
      if (length > 1024) return null;
      chunks.push(chunk);
    }
    const body = JSON.parse(Buffer.concat(chunks));
    if (body === null || Object.keys(body).length !== 1 || typeof body.value !== 'string'
        || !/^[a-zA-Z0-9_-]{1,64}$/.test(body.value)) {
      return null;
    }
    return body.value;
  } catch {
    return null;
  }
}

createServer({ requestTimeout: 3000, headersTimeout: 2000 }, async (request, response) => {
  const target = route.exec(request.url.split("?", 1)[0])?.[1];
  if (!trustedIngress(request)) return problem(response, 403, "FORBIDDEN", "Ingress denied");
  let accountId;
  try {
    accountId = await accountFromToken(request.headers.authorization);
  } catch {
    return problem(response, 503, "DEPENDENCY_UNAVAILABLE", "Signing keys are unavailable");
  }
  if (!accountId) return problem(response, 401, "AUTHENTICATION_REQUIRED", "Authentication required");
  if (target !== accountId) return problem(response, 404, "RESOURCE_NOT_FOUND", "Resource unavailable");

  if (request.method === 'PUT') {
    const value = await replacement(request);
    if (value === null) return problem(response, 400, "INVALID_REQUEST", "Invalid request");
    values.set(accountId, value);
  } else if (request.method !== 'GET') {
    return problem(response, 405, "METHOD_NOT_ALLOWED", "Method not allowed");
  }
  return write(response, 200, { accountId, value: values.get(accountId) ?? 'initial' });
}).listen(8080, '0.0.0.0');
