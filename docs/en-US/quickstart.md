# Agent IAM 0.1.0-alpha.1 — local development

This is an engineering alpha, not a production release. Native Keycloak handles OAuth token issuance and client authentication. The control plane maintains agent/application bindings, opaque API keys, registration challenges and centralized credential verification. Resources must enforce their own local user, asset and tool authorization.

## Run locally

Requirements: Docker Engine with Compose v2, Python 3, Node.js >=22.13; JDK 21 for local tests. Image and dependency downloads require network access. Use only loopback, never expose this development deployment to the internet.

```sh
python3 deploy/init.py
docker compose up -d --build
docker compose ps
curl -f http://localhost:8081/health
```

Open `http://localhost:5173`, sign in as `operator` using the generated `CONSOLE_PASSWORD` in `.env`, then enroll a TOTP authenticator and change the initial password. Select English or Chinese. Register an application with resource URI `http://localhost:8090/mcp` and authentication mode Both. Save the one-time application verifier secret. Create an agent, bind it to local demo user `ops` and grant `bastion:asset:read`.

Start the demo resource in a separate terminal using `APP_ID`, `APP_SECRET`, `CONTROL_BASE=http://localhost:8081`, `RESOURCE_URL=http://localhost:8090/mcp`, `AGENT_ISSUER=http://localhost:8080/realms/agents`, then `node examples/demo-mcp/server.mjs`. Obtain credentials from the admin console and set them using a safe local secret mechanism, not command-line arguments or source code.

## API key mode

Issue an application-bound API key from the console. Set `AGENT_API_KEY`, `RESOURCE_URL` and `DEV_HTTP=true` in the client environment, then:

```sh
node --experimental-strip-types sdk/typescript/src/cli.ts list
node --experimental-strip-types sdk/typescript/src/cli.ts call query_asset '{"asset_id":"server-001"}'
```

The `ops` user may read only `server-001`; `server-002` must be denied. Revoke the key and verify subsequent calls are denied.

## DPoP mode

Create an enrollment invitation from the console. Put its secret in a private file. Set `ENROLLMENT_CODE_FILE`, `IDENTITY_FILE`, `KEYSTORE_PASSWORD` (>=12 characters), `CONTROL_BASE`, `AGENT_ISSUER`, and `DEV_HTTP=true`. Unset `AGENT_API_KEY`. Run `node --experimental-strip-types sdk/typescript/src/cli.ts enroll`, delete the invitation file, then use the same `list` and `call` commands. The TypeScript client stores encrypted PKCS#8 keys in a restricted file. Native Keycloak DPoP token issuance is required; the resource verifier also checks the registered DPoP thumbprint and live grant. A copied token alone must not be sufficient. For production, replace local file/environment secrets with an appropriate key store.

## SDKs

Java 21 agent SDK: `sdk/java/agent-sdk-java-0.1.0-alpha.1.jar`; caller-provided JSON codec and secure key persistence. Java 8 resource adapter: `resource-security/resource-security-java8-0.1.0-alpha.1.jar`; accepts the actual configured resource URL, Authorization/DPoP headers and request method, returns a verified local user and scope set. Call `requireDpop()` for operations requiring stronger authentication. Neither adapter replaces local application authorization. A stateless JSON-only CLI proxy is included; SSE, session continuation and third-party client integration remain unverified.

## Tests and known limitations

`./tests/run-local.sh` runs offline tests without downloading Maven dependencies. Java SDK and adapter compile locally, and TypeScript signatures, mocked enrollment/token HTTP interactions and demo authorization tests pass. Spring Boot build, Vue build, actual Keycloak token issuance, Docker Compose, Redis/PostgreSQL integration and real application integration have not yet been executed in the authoring environment. Do not use this version for production. See `docs/IMPLEMENTATION_STATUS.md` and `tests/acceptance-checklist.md` for release gates. No upstream Keycloak source has been modified. No repositories have been pushed.
