# Identity Access Service

This service owns customer accounts, login through Keycloak, and browser sessions. It also runs the gateway to Catalog. The root `AGENTS.md` also applies.

The product owner plans to replace this service. Keep changes small. When the gateway moves, move "Add a Catalog route" with it.

Design documents: `docs/architecture/customer-identity-access/`.

## Add a Catalog route

The gateway is the `edgegateway` package. A new route changes all of these places:

1. `application.yml`: add the route under `commerce.gateway.routes`.
2. `config/SecurityConfiguration.java`: add the same method and path to the maintainer rules. `MaintainerRouteSecurityTest` checks this.
3. For a route that changes data, also add it to the CSRF rule for local bearer access. `MaintainerWriteCsrfTest` checks this.
4. `./dev`: update the route list and both route counts in `verify`.
5. `contracts/openapi/`: update `catalog-v1.yaml` and `identity-access-v1.yaml`.
6. The Postman collection: follow "Gateway and Postman" in `services/catalog-service/AGENTS.md`.
