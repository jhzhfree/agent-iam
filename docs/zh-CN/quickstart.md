# V0.1.0-alpha.1 安装与联调手册

## 1. 适用范围

使用真实 Keycloak 原生 OAuth 2.0 发行版作为身份引擎。Agent IAM 维护全局 Agent 与各应用本地用户映射，不替代应用业务授权。本实验仅查询虚拟资产，禁止接入生产服务器。首版按单企业、每注册实例每应用专用 OAuth Client、集中验证接口实现。注册记录即本阶段实例认证载体。没有独立实例管理表或管理 SPI 插件；没有修改 Keycloak 核心代码。

## 2. 安装

Linux/macOS 或 Windows WSL2。Docker Compose v2、Python 3、Node >=22.13，建议 JDK 21。首次安装需要联网拉取镜像和依赖。解压进入 `agent-iam`：

```bash
python3 deploy/init.py
docker compose up -d --build
docker compose ps
docker compose logs --tail=100 keycloak control-plane
curl -f http://localhost:8081/health
curl -f http://localhost:8080/realms/agents/.well-known/openid-configuration
```

生成 `.env` 与 `deploy/generated` 包含本地秘密：目录 0700，.env 0600；Realm 导入文件由 Docker 直接只读挂载，文件权限为容器可读，禁止共享该目录。首次 `python3 deploy/init.py` 不会覆盖已有秘密。Keycloak 采用 26.8.2 tag，尚未锁 digest。PostgreSQL 自动初始化 `keycloak` 与 `agentiam` 两个库及独立账号。控制面 Flyway 管理产品库；Keycloak 原生管理自己的库。若初始化后重新生成环境或删除数据卷，会丢失全部实验身份，禁止对真实部署执行。

管理台：`http://localhost:5173`。登录 `operator`，初始密码从本机 `.env` 的 `CONSOLE_PASSWORD` 读取，首次登录请绑定 TOTP 认证器并修改密码。Keycloak 管理台：`http://localhost:8080/admin`，账号为 `.env` 的 `KC_BOOTSTRAP_ADMIN_USERNAME`，只用于初始化与修复。管理员 Realm 为 `management`，Agent Realm 为 `agents`；管理 API 要求管理 Realm JWT、目标 audience `agentiam-control`、azp `agentiam-console` 及 `platform-admin` 角色。Agent token 不得访问管理 API。

## 3. 在管理台创建应用和 Agent

1. 进入应用管理，名称 `Bastion Demo`，资源 URI **`http://localhost:8090/mcp`**，认证策略 `Both`。创建后记录应用 ID，安全保存一次性显示的 `verifier_secret`。
2. 创建 Agent `agent-ops`，认证策略 `Both`。记录 Agent ID。
3. 在身份绑定选择该 Agent 和应用，本地用户 ID 填 `ops`，权限 `bastion:asset:read`。实际产品中管理员必须先在堡垒机确认本地用户及资产授权。演示中 `ops` 只允许访问 `server-001`，`audit` 只允许 `server-002`。
4. API Key 页签签发 `bastion:asset:read` 凭证。API Key 默认 30 天，只显示一次，不是 Keycloak Client Secret。

应用地址必须是精确的规范 URI（无 query/fragment，无默认端口显式写法）。启用 DPoP 的资源应严格匹配 HTTP 请求目标 URI。

## 4. 启动模拟 MCP 资源服务

在一个新终端中输入应用凭证，不要把秘密写入仓库：

```bash
export APP_ID='<应用ID>'
read -rs -p 'App verifier secret: ' APP_SECRET; echo
export APP_SECRET
export CONTROL_BASE=http://localhost:8081
export RESOURCE_URL=http://localhost:8090/mcp
export AGENT_ISSUER=http://localhost:8080/realms/agents
node examples/demo-mcp/server.mjs
```

服务仅监听 `127.0.0.1:8090`。它实现无状态 JSON-only MCP 示例（initialize、notifications/initialized、tools/list、tools/call），不执行实际服务器命令。不支持 SSE、会话续接、远程采样等完整 MCP 功能。

## 5. API Key 调用

在 Agent 终端：

```bash
export DEV_HTTP=true
export RESOURCE_URL=http://localhost:8090/mcp
read -rs -p 'Agent API key: ' AGENT_API_KEY; echo
export AGENT_API_KEY
node --experimental-strip-types sdk/typescript/src/cli.ts list
node --experimental-strip-types sdk/typescript/src/cli.ts call query_asset '{"asset_id":"server-001"}'
node --experimental-strip-types sdk/typescript/src/cli.ts call query_asset '{"asset_id":"server-002"}'
```

预期第一个资产查询成功，第二个返回业务拒绝（`isError:true`）。在管理台撤销 Key，再执行查询应失败。清理：`unset AGENT_API_KEY`。不同应用有独立 verifier secret，不可跨应用验证。注册另一个资源（例如端口 8091）后，使用该应用 verifier secret 验证第一个应用的 Key，应收到 401；这是待真实环境验收项。

## 6. 公私钥注册和 DPoP

在注册绑定页选择 Agent 与应用，生成一次性注册码（10 分钟有效）。在 Agent 端配置私有文件：

```bash
unset AGENT_API_KEY
export DEV_HTTP=true
export CONTROL_BASE=http://localhost:8081
export AGENT_ISSUER=http://localhost:8080/realms/agents
mkdir -p "$HOME/.agentiam/ops"; chmod 700 "$HOME/.agentiam/ops"
export IDENTITY_FILE="$HOME/.agentiam/ops/identity.json"
export ENROLLMENT_CODE_FILE="$HOME/.agentiam/ops/enrollment.code"
(umask 077; read -rs -p 'Enrollment code: ' C; echo; printf '%s' "$C" > "$ENROLLMENT_CODE_FILE")
read -rs -p 'Keystore passphrase (>=12 chars): ' KEYSTORE_PASSWORD; echo
export KEYSTORE_PASSWORD
node --experimental-strip-types sdk/typescript/src/cli.ts enroll
rm -f "$ENROLLMENT_CODE_FILE"
node --experimental-strip-types sdk/typescript/src/cli.ts list
node --experimental-strip-types sdk/typescript/src/cli.ts call query_asset '{"asset_id":"server-001"}'
node --experimental-strip-types sdk/typescript/src/cli.ts call query_asset '{"asset_id":"server-002"}'
```

SDK 本地生成 RSA 2048 认证密钥与 P-256 DPoP 密钥；提交公钥，签名服务端 challenge（绑定两公钥指纹、nonce、aud、iat/exp/jti）。控制面原子消费挑战，调用 Keycloak Admin REST API 创建 `ai-<enrollment UUID>` 客户端，配置 `client-jwt`、inline JWKS、专用 audience mapper、DPoP required、Client Credentials。Keycloak Service Account 主体 ID 保存在注册记录。Keycloak Token 签发不要求已注册 DPoP key，资源验证阶段强制 `cnf.jkt` 等于注册指纹。

SDK 将私钥保存为加密 PKCS#8，文件 0600，目录 0700。生产环境需使用系统密钥库或 HSM；环境变量可被同身份进程读取，仅供实验。CLI 不输出完整 Access Token；业务请求不盲目重试。Token Endpoint nonce 挑战最多重试一次，资源端 nonce 挑战和 SSE 后续完善。

禁用 Agent 或应用、撤销注册后，同一个旧 Token 的访问应立即被统一验证接口拒绝。Keycloak 同步失败仍会阻止资源访问；管理界面返回同步失败提示，需管理员修复残留 Client。重新启用 Agent 是显式恢复，旧凭证仍可能使用；永久撤销应使用撤销注册、API Key 或身份绑定。

**绑定变更**：禁止直接覆盖已启用的本地用户 ID。先撤销绑定（同时撤销凭证），再创建新的绑定，重新签发凭证。`binding_epoch` 防止竞争条件下旧凭证映射到新用户；授权范围为签发/注册时快照与当前授权交集，扩权时需新签发或重新注册。

## 7. Java 8 堡垒机接入

已编译 JAR：`resource-security/resource-security-java8-0.1.0-alpha.1.jar`。它不依赖 Keycloak 服务端类，不要求升级旧堡垒机的 Java 版本；使用 HTTP 调用集中验证接口。可用现有 Jackson 完成 `JsonCodec`：

```java
ObjectMapper mapper = new ObjectMapper();
VerifierClient verifier = new VerifierClient(
    controlBase, appId, verifierSecret, resourceUri,
    new VerifierClient.JsonCodec() {
        public String encode(Map<String, Object> value) throws IOException {
            return mapper.writeValueAsString(value);
        }
        public Map<String, Object> decode(String value) throws IOException {
            return mapper.readValue(value,
                new TypeReference<Map<String,Object>>() {});
        }
    }, false); // production: HTTPS only
```

在独立 MCP HTTP Filter 中，对已匹配的精确端点验证（拒绝重复 Authorization/DPoP 请求头，真实 URI 从可信配置或受信代理获得）：

```java
VerifierClient.Principal principal = verifier.verify(
    authorizationHeader, dpopHeader, actualMethod, actualExternalUri);
if (!principal.allows("bastion:asset:read")) {
    throw new SecurityException("Scope denied");
}
// 高风险操作可先 principal.requireDpop();
// 使用 principal.localSubject 查询原有堡垒机用户，检查用户启用状态及资产授权。
```

此适配器不是完整 Spring Boot Starter；应用必须在 Dispatcher 和业务服务层分别执行工具权限与本地资产/账号/审批检查。验证服务故障不得回退为未认证访问；认证结果不可跨请求复用 DPoP proof。长连接会话绑定和撤销由应用侧实现。

## 8. Java 21 Agent SDK 接入

JAR：`sdk/java/agent-sdk-java-0.1.0-alpha.1.jar`。JSON codec 由应用提供（如 Jackson），`AgentCrypto.generate()` 返回双 KeyPair；该版本 Java SDK 只在内存管理密钥，持久化由调用方安全实现。Java SDK 已编译，密码学 helper 已本地验证，真实 OAuth/注册网络交互待联调。

```java
AgentCrypto.Keys keys = AgentCrypto.generate();
AgentClient.Identity identity = AgentClient.enroll(
    controlBase, issuer, enrollmentCode, keys, jsonCodec, false);
AgentClient client = new AgentClient(identity, keys, jsonCodec, false);
HttpResponse<String> result = client.send("POST", jsonRpcBody);
```

`AgentClient.apiKey(resource,apiKey,jsonBody,false)` 为 API Key 模式。调用方完成 MCP initialize、会话管理以及业务错误处理。禁止将私钥直接放入 Agent prompt 或普通日志。

## 9. TypeScript SDK / 第三方接入

`AgentClient`、`ApiKeyClient`、`generateKeys()`、`enroll()`、`saveIdentity()` 和 `loadIdentity()` 均在 `sdk/typescript/src/index.ts`。每个实例绑定独立资源；内存 token 缓存单飞刷新，业务请求不降级。

OpenCode/其他 STDIO MCP Client 可尝试使用独立进程：

```bash
node --experimental-strip-types /absolute/path/sdk/typescript/src/cli.ts mcp-proxy
```

通过进程安全环境配置 `IDENTITY_FILE` 等参数（或者 API Key 模式），不得共用多个 Agent 的私钥或 proxy。当前代理仅适配 JSON 响应、无状态服务，不支持 SSE/全双工、Session ID 管理；OpenCode 实际版本尚未联调。

## 10. 主要接口

管理路径 `/api/v1/admin/` 由 OIDC 管理 JWT 保护。

| Method | Path | 说明 |
|---|---|---|
| GET/POST | agents | 列表、创建 |
| PATCH | agents/{id} | 启用/禁用 |
| GET/POST | applications | 列表、创建（返回一次性应用验证凭证） |
| PATCH | applications/{id} | 启用/禁用 |
| GET | bindings | 列表 |
| PUT/DELETE | agents/{agent}/bindings/{app} | 绑定、撤销（撤销关联凭证） |
| GET/POST | api-keys | 列表、签发 |
| DELETE | api-keys/{id} | 撤销 |
| GET/POST | enrollments | 列表、创建邀请 |
| DELETE | enrollments/{id} | 撤销注册 |
| GET | audit | 最近 100 条审计 |

公共注册路径 `POST /api/v1/enrollment/challenges`、`POST /api/v1/enrollment/complete`；必须有合法邀请码/双签名挑战。`POST /api/v1/verify` 由 `X-App-Id` + `X-App-Secret` 认证应用。请求 body `{scheme,token,proof,method,uri}`，成功响应 `{active,agent_id,local_subject,scopes,auth_method,credential_id}`；拒绝 401。不要让 Agent 直接调用 verify（不应持有应用 verifier secret）。原生 Token 接口 `http://localhost:8080/realms/agents/protocol/openid-connect/token` 与 JWKS `/realms/agents/protocol/openid-connect/certs`。管理 API 不是完整 Keycloak Admin REST 替代品，Keycloak 原生 API 保持原样。

## 11. 停止和后续验收

```bash
docker compose down
# 离线回归
./tests/run-local.sh
```

`docker compose down` 保留卷。不要在已有数据环境使用 `down -v`。见 `tests/acceptance-checklist.md` 与 `docs/IMPLEMENTATION_STATUS.md`；真实 Keycloak 验证、完整 Maven/Vue 构建、安全加固均是下一阶段阻断条件。该包不应在真实生产环境运行。

员工登录入口为 http://localhost:5173/me，配置与升级请参考[员工身份与应用单点登录](workforce.md)。
