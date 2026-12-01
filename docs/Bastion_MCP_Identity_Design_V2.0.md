# 堡垒机 MCP 双模式身份认证模块详细设计 V2.0

**版本：** V2.0 · 开发设计基线  
**适用范围：** 堡垒机、MCP Server、Agent Runtime、Agent SDK  
**设计状态：** 待评审；未针对现有堡垒机源码进行适配、编译或联调。  
**核心决策：** Agent 等同堡垒机用户；API Key 与 OAuth 2.0 + private_key_jwt + DPoP 双模式；认证模块可替换、业务权限不重复建设。

## 1. 需求与边界

1. 管理员在原有用户管理中创建智能体用户，而非创建第二套身份主体。
2. Agent 默认禁止交互式网页登录；如产品允许自然人与 Agent 共用业务账号，应另行设计人机行为区分，不通过共享凭证实现。
3. API Key 是堡垒机签发的静态访问凭证（也可在 UI 称访问 Token），不是 OAuth Access Token，不需要访问 Token Endpoint。
4. 安全身份认证使用独立客户端密钥和 DPoP 密钥，通过注册绑定建立对现有用户的可信映射。
5. 同一用户可拥有多个认证凭证、多个运行实例；实例是技术凭证管理对象，不是独立业务用户。
6. 原有用户、组织、角色、资产、账号、审批、命令控制、会话审计均继续由堡垒机负责。
7. 支持内置授权服务器和外部 Keycloak；兼容的是明确列出的协议及接口子集，不宣称完整 Keycloak 兼容。

### 1.1 不属于本期范围

完整 OIDC SSO、Keycloak 管理后台替代、任意第三方 Agent 自动支持 DPoP、设备硬件证明、完整用户委托协议。后续可扩展，不影响本期接口。

## 2. 总体架构

```mermaid
flowchart TD
 U[堡垒机原有用户管理] --> H[HUMAN 用户]
 U --> A[AGENT 用户]
 A --> K[API Key 凭证]
 A --> E[客户端注册与密钥绑定]
 E --> L[内置 OAuth 服务]
 E --> C[外部 Keycloak]
 K --> G[统一认证入口]
 L --> G
 C --> G
 G --> I[统一 SecurityPrincipal: user_id]
 I --> P[原有角色及资产权限]
 P --> M[MCP Dispatcher 工具策略]
 M --> B[堡垒机业务服务及审计]
```

### 2.1 责任矩阵

| 组件 | 负责 | 不负责 |
|---|---|---|
| 原有用户服务 | 创建、禁用用户，组织、角色 | JWT 签发 |
| Credential Service | API Key 生命周期、客户端绑定、注册邀请 | 业务用户创建 |
| Authorization Server | OAuth 客户端认证、DPoP Token 签发 | 资产授权 |
| MCP Security | 认证、凭证类型识别、身份解析、工具权限门禁 | 建立另一套用户表 |
| Bastion Adapter | 映射用户、读取实时权限、审批、会话归属 | 密码学处理 |
| Agent SDK | 密钥、注册、Token、Proof、MCP transport | 自行决定用户身份或权限 |

### 2.2 部署

- LOCAL：内置授权服务可独立进程部署，也可在兼容 Java 版本的堡垒机进程嵌入。API Key 校验及 MCP 业务授权在堡垒机侧完成。
- KEYCLOAK：外置 Keycloak 签发 OAuth Token；堡垒机注册管理服务通过受限 Admin API 创建 Client、注册公钥，资源服务器直接信任配置的 Keycloak issuer。
- API_KEY_ONLY：无需启动 OAuth 服务，仅启用 API Key 认证；为旧客户端保留最小部署形态。
- 推荐独立授权服务采用受维护的 Java 21/Spring 版本；旧 Java 8/Spring Boot 2.7 堡垒机采用独立兼容 Starter，依赖版本和安全维护能力需实测。禁止将 Java 21 字节码嵌入 Java 8。

## 3. 用户模型与认证策略

### 3.1 用户字段

沿用原用户主键 user_id。新增 user_type=HUMAN/AGENT，默认已有用户为 HUMAN。新增 Agent 扩展属性可单独建表，避免修改现有用户表过多字段。owner_user_id 是负责人，不自动继承负责人权限。

认证策略：API_KEY_ONLY、OAUTH_DPOP_ONLY、BOTH；普通自然人沿用原登录策略。策略由管理员配置，客户端不能指定或变更。建议新 Agent 默认 OAUTH_DPOP_ONLY；兼容客户显式开启 API Key。BOTH 不等于相同安全等级。

| 认证方式 | 凭证 | 认证等级 | 默认用途 |
|---|---|---|---|
| PASSWORD_SESSION | 原有会话 | HUMAN_SESSION | 原有 UI |
| API_KEY | 随机不透明字符串 | API_KEY | 低风险 MCP |
| OAUTH_DPOP | JWT + 请求 Proof | DPOP | 可申请高风险操作，仍须审批 |

认证等级不是业务角色；DPOP 不能自动赋予管理员权限。

### 3.2 管理 UI

用户管理新增“智能体用户”类型，编辑页增加认证配置 Tab：认证策略、API Key 列表、已绑定客户端、注册邀请、公钥指纹、最后使用时间、有效期、禁用/轮换按钮。原有角色、资产、账号、审批配置保持不变。凭证明文仅首次创建时显示。管理员可选择凭证允许的工具范围，但不得突破该用户权限。

### 3.3 示例

user_id=10086，username=agent-ops，角色=运维，资产=server-001。API Key K1 与 Client C1 同属 user_id=10086；C1 可有独立实例标签 runtime-01。审计记录统一 user_id=10086，并额外记录 credential_id/auth_method/client_id/instance_id。

## 4. 松耦合模块及工程结构

```text
bastion-mcp-security/
  security-api                 # Principal、请求、决策、错误模型
  security-spi                 # 用户、绑定、授权、审计、密钥、存储 SPI
  security-core                # 认证路由与统一身份处理
  security-apikey              # API Key 生成、验证、撤销
  security-jose                # JOSE、JWK、签名验签
  security-dpop                # Proof、nonce、replay
  security-enrollment          # 注册邀请、挑战、密钥绑定
  oauth-server-local           # 标准协议端点，独立可部署
  provider-keycloak            # 管理 API、可信声明映射
  storage-jdbc / storage-redis # 持久化与分布式防重放
  resource-security-spring5    # 旧堡垒机接入
  resource-security-spring6    # 新平台接入
  mcp-security-core            # 工具策略、会话安全
  bastion-adapter              # 仅这里引用堡垒机原业务接口
  agent-sdk-java
  agent-sdk-typescript
  agent-sdk-python
  agent-auth-cli / mcp-proxy
  protocol-spec / conformance-tests / examples
```

依赖方向：api ← spi ← core；jose ← dpop；core ← transport starter；bastion-adapter 实现 SPI。OAuth 服务、SDK、MCP 核心均不得依赖堡垒机实体、Mapper 或 Controller。Keycloak Adapter 不引入 Keycloak server runtime；优先 HTTP Admin API。协议 DTO 不得泄露内部 ORM 对象。

### 4.1 核心 SPI（拟定 Java 接口）

```java
interface UserDirectory {
    UserSnapshot findById(String tenantId, String userId);
}
interface CredentialAuthenticator {
    AuthMethod method();
    VerifiedCredential authenticate(RequestEvidence request);
}
interface IdentityBindingResolver {
    UserBinding resolve(VerifiedCredential credential);
}
interface BusinessAuthorizationProvider {
    Decision authorize(SecurityPrincipal principal, ToolAccessRequest request);
}
interface ReplayGuard {
    boolean consume(String namespace, String id, long ttlSeconds);
}
interface CredentialStatusProvider {
    CredentialStatus get(String credentialId);
}
interface SecurityAuditSink {
    void publish(SecurityEvent event);
}
interface KeyHandleProvider {
    PublicJwk publicKey(String keyRef);
    byte[] sign(String keyRef, String algorithm, byte[] input);
}
```

UserDirectory 由堡垒机实现；独立部署通过受认证的内部 API 读取用户状态。不得让客户端提供任意 user_id 作为可信绑定。身份服务失联时对强制实时检查的操作 fail closed。

## 5. API Key 模式详细设计

### 5.1 创建与生命周期

```mermaid
sequenceDiagram
 participant M as 管理员
 participant B as 堡垒机
 participant K as Credential Service
 participant A as Agent
 M->>B: 创建Agent用户并授权
 M->>B: 创建API Key(名称、期限、范围)
 B->>K: 基于已认证管理员和user_id创建凭证
 K->>K: 生成随机秘密并保存校验摘要
 K-->>M: 仅一次返回完整访问Token
 M->>A: 可信渠道交付Token
 A->>B: Authorization Bearer bsk_v1_...
 B->>K: 校验凭证及状态
 K-->>B: 可信user_id及凭证范围
 B->>B: 原有用户和资产权限校验
 B-->>A: MCP结果
```

推荐格式 `bsk_v1_<keyId>.<secret>`。secret 由 CSPRNG 生成至少 256 bit 随机数，Base64URL 编码。keyId 是非秘密索引。服务端保存 HMAC-SHA256(pepper, 完整凭证) 与 pepper 版本，pepper 由密钥管理服务保管；常量时间比较。高熵随机凭证不需要采用用户密码的慢哈希。禁止明文持久化、URL 参数传递、日志打印。

管理员可创建多个 Key，分别设置名称、到期时间、资源、允许的 scope、可选来源网络限制。建议有效期 30 天，最大 90 天可配置；不推荐永久有效。轮换生成新 Key，短暂共存后撤销旧 Key。不能恢复旧明文，只能重新生成。

### 5.2 管理接口

| 方法 | 路径 | 功能 |
|---|---|---|
| POST | /api/security/users/{userId}/api-keys | 创建 |
| GET | /api/security/users/{userId}/api-keys | 脱敏列表 |
| POST | /api/security/api-keys/{id}/rotate | 创建替代凭证 |
| DELETE | /api/security/api-keys/{id} | 撤销 |

创建请求：
```json
{"name":"inspection-agent","expires_in":2592000,"resource":"https://bastion.example.com/mcp","scopes":["bastion:asset:read"]}
```
响应（仅创建时）：
```json
{"credential_id":"key-001","access_token":"bsk_v1_key001.REDACTED","token_type":"Bearer","expires_in":2592000}
```
管理接口要求现有管理员认证、对象级管理权限、必要的 MFA/审批及 CSRF 防护，不接受普通 MCP API Key 调用。

### 5.3 Agent 配置及调用

```yaml
mcp:
  url: https://bastion.example.com/mcp
  authentication:
    mode: api_key
    token_ref: env:BASTION_ACCESS_TOKEN
```
```http
POST /mcp
Authorization: Bearer bsk_v1_key001.REDACTED
Content-Type: application/json
Accept: application/json, text/event-stream
```
无需生成公私钥，也无需向 OAuth 服务申请 Token。API Key 只用于配置的目标资源，不能转发到下游服务器。SDK 禁止向非白名单地址或重定向目标自动附加凭证。

### 5.4 验证管线

解析 Key ID → 查凭证 → 校验 HMAC → 检查有效期/撤销/来源限制 → 查用户类型与启用状态 → 检查当前认证策略 → 检查资源与 scope → 建立 Principal → 执行工具与资产授权。错误凭证返回 401，认证有效但权限不足返回 403 或相应 MCP 错误。对随机 Key ID 及失败请求实施限流；避免暴露用户是否存在。

## 6. 安全身份模式：注册与绑定

### 6.1 身份关系

```mermaid
flowchart LR
 U[现有user_id=10086] --> C1[OAuth Client C1]
 U --> C2[OAuth Client C2]
 U --> K[API Key K1]
 C1 --> A[认证公钥]
 C1 --> D[DPoP公钥]
 C2 --> E[另一运行实例密钥]
```

每个 OAuth Client 默认绑定一个用户和一个运行实例；每个用户可有多个 Client。服务端不接受客户端自行选择 user_id。认证密钥用于 private_key_jwt；DPoP 密钥用于令牌绑定。建议独立密钥，RSA-2048+ 或 P-256 认证，ES256 DPoP；实际算法由允许列表和库支持确定。

### 6.2 注册流程

```mermaid
sequenceDiagram
 participant M as 堡垒机管理员
 participant B as 用户与注册管理
 participant A as Agent SDK
 participant P as OAuth Provider
 M->>B: 对现有user_id创建注册邀请
 B-->>M: 一次性随机注册码
 M->>A: 安全交付注册码
 A->>A: 本地生成认证及DPoP密钥
 A->>B: 提交注册码和两个公钥
 B-->>A: challenge_id和nonce
 A->>A: 两个私钥分别签名注册上下文
 A->>B: 提交两种持有证明
 B->>B: 校验邀请、签名、用户状态并原子消费邀请
 B->>P: 创建禁用Client并配置公钥及授权
 P-->>B: 返回可信Client及subject映射
 B->>B: 持久化user_id绑定并完成审批
 B->>P: 激活Client
 B-->>A: 返回issuer、client_id和状态
```

注册状态 PENDING → CHALLENGED → PROVISIONING → ACTIVE；审批可插入 PROVISIONING 前。失败进入 FAILED_RETRYABLE 或 REJECTED；过期进入 EXPIRED。外部 Provider 操作采用 outbox/幂等任务，先禁用 Client、完成映射后激活；失败不得提前放行。邀请和 challenge 原子消费，重复提交合法请求只能返回原注册结果，不创建第二个 Client。

### 6.3 API 合约

| 方法 | 路径 | 请求/响应要点 |
|---|---|---|
| POST | /api/security/users/{id}/enrollments | 管理员指定实例名、资源、期限、审批；返回一次性 code |
| POST | /enrollment/v1/challenges | code、auth_jwk、dpop_jwk；返回 challenge_id、nonce、两个 jkt |
| POST | /enrollment/v1/complete | challenge_id、auth_proof、dpop_proof；返回状态、受保护查询凭证 |
| GET | /enrollment/v1/status/{id} | 使用短期注册状态凭证查询，不公开状态 |
| POST | /api/security/clients/{id}/disable | 管理员禁用客户端 |
| POST | /api/security/clients/{id}/rotate | 发起轮换，需受信授权及新旧密钥证明 |

注册邀请默认 10 分钟；挑战默认 60 秒。数据库保存注册码及状态凭证摘要，禁止明文日志。注册证明 JWT 使用独立 typ，绑定 issuer/目标 endpoint、challenge_id、nonce、enrollment_id、两个公钥指纹、iat、exp、jti。两个 proof 分别使用对应私钥签名；服务端检查公钥格式、算法、用途、两种签名及完全一致的上下文。拒绝 JWK 私钥字段、远程任意 key URL。TLS 必须验证证书，管理员可信交付是身份信任根；仅持有公钥不等于可信身份。

成功响应：
```json
{"status":"ACTIVE","client_id":"bastion-c-001","instance_id":"runtime-01","issuer":"https://auth.example.com/realms/bastion","token_endpoint_auth_method":"private_key_jwt","dpop_required":true}
```
SDK 保存身份描述与本地密钥引用，不需要保存用户密码。

## 7. OAuth 2.0 Token 签发

```mermaid
sequenceDiagram
 participant A as Agent SDK
 participant S as OAuth Server
 participant B as 堡垒机MCP
 A->>A: 认证私钥签Client Assertion
 A->>A: DPoP私钥签Token Proof
 A->>S: client_credentials + assertion + DPoP
 S->>S: 验证客户端、绑定、用户状态及权限
 S->>S: 签发包含cnf.jkt的JWT
 S-->>A: token_type=DPoP
 A->>A: 为每个HTTP请求生成新的Proof
 A->>B: Authorization DPoP + Proof
 B->>B: 验签、绑定、用户及工具授权
 B-->>A: MCP结果
```

### 7.1 请求

```http
POST /realms/bastion/protocol/openid-connect/token
Content-Type: application/x-www-form-urlencoded
DPoP: SIGNED_TOKEN_ENDPOINT_PROOF
```
```text
grant_type=client_credentials
client_id=bastion-c-001
client_assertion_type=urn:ietf:params:oauth:client-assertion-type:jwt-bearer
client_assertion=SIGNED_ASSERTION
resource=https://bastion.example.com/mcp
scope=bastion:asset:read
```
以上为解码后的表单字段；真实发送 URL encode。Keycloak 模式的 resource 参数能力须按版本验证，必要时使用固定 Audience Mapper 和配置好的 client scope，不假装支持未实现的标准参数。

Assertion claims：iss=sub=client_id、aud=可信配置的 Token Endpoint（或该提供方明确支持的 audience）、iat、exp、jti；kid 查已绑定认证公钥；算法白名单；有效期 60 秒；原子防重放。

Token Proof：typ=dpop+jwt，alg=ES256，jwk=公开 EC JWK；claims=htm、htu、iat、jti，必要时 nonce。内置模式要求 jkt 属于该 Client 注册且 ACTIVE 的 DPoP 密钥。签发权限取客户端申请、注册上限、用户当前权限交集；未授权请求可按策略拒绝 invalid_scope，不静默提升权限。

### 7.2 Access Token 示例（LOCAL）

```json
{"iss":"https://auth.example.com/realms/bastion","sub":"opaque-subject-10086","client_id":"bastion-c-001","azp":"bastion-c-001","aud":["https://bastion.example.com/mcp"],"scope":"bastion:asset:read","iat":1795996800,"exp":1795997100,"jti":"token-001","cnf":{"jkt":"DPoP_KEY_THUMBPRINT"}}
```
JWT header typ=at+jwt，alg=RS256，kid=server-key-01。sub 不要求等于 user_id；通过可信绑定解析。Token 默认 300 秒，Client Credentials 不签发 Refresh Token。返回 token_type=DPoP、expires_in、scope；使用 Cache-Control: no-store。签名私钥由独立 KeyProvider 保管。

## 8. DPoP 验证与防重放

资源请求：`Authorization: DPoP ACCESS_TOKEN` + `DPoP: PROOF_JWT`。Proof header 必须含公开 JWK、非对称 alg、typ=dpop+jwt；payload 示例：
```json
{"jti":"unique-request-001","htm":"POST","htu":"https://bastion.example.com/mcp","iat":1795996820,"ath":"BASE64URL_SHA256_ASCII_ACCESS_TOKEN","nonce":"SERVER_NONCE"}
```

验证顺序：限制 Header 数量和大小；校验 JWT issuer、audience、签名、算法、Token 类型、必需时间声明；校验 Proof 结构及签名；校验 htm、htu（排除 query/fragment，按 RFC 规则比较 URI）；检查 iat、nonce、ath；按 RFC 7638 计算 JWK thumbprint 并比对 cnf.jkt；检查绑定公钥状态；共享防重放存储原子消费 jti；解析用户与当前权限。任何一步失败不得执行业务。反向代理只能信任配置的代理链和公开入口 URI，不能相信任意 forwarded header。

- DPoP proof 不签署 MCP JSON 请求体；TLS、参数验证、审批与业务幂等仍必须实现。
- DPoP 证明持有私钥，不证明物理机器或模型身份；若私钥可复制，设备绑定不成立。高安全部署使用 TPM/HSM、独立进程/容器或受控签名代理。
- 防重放：Redis `SET key 1 NX EX ttl`；key=hash(issuer|validation-domain|jkt|jti)，Assertion 独立 namespace；TTL 覆盖完整允许时间窗口。多实例共享 Redis，故障拒绝 DPoP 请求。
- 默认 Proof 最大年龄 60 秒，未来偏差 10 秒；Nonce 默认开启，AS 与 RS 的 nonce 分开缓存、按信任域和密钥隔离。AS 挑战 HTTP 400 + use_dpop_nonce；RS 挑战 HTTP 401 + WWW-Authenticate: DPoP error="use_dpop_nonce"；两者均返回 DPoP-Nonce。SDK 收到可信挑战后生成全新 Proof（Token 请求亦生成新 Assertion），最多重试一次。
- 已绑定 DPoP Token 永远不能按 Bearer 验证；不得在 DPoP 失败时回退 API Key。

## 9. 统一认证入口与业务授权

```mermaid
flowchart TD
 A[HTTP MCP请求] --> B{Authorization 类型}
 B -->|Bearer 且匹配API Key格式| K[ApiKeyAuthenticator]
 B -->|DPoP| D[JwtDpopAuthenticator]
 B -->|其他或凭证冲突| X[拒绝]
 K --> V{认证通过}
 D --> V
 V -->|否| X
 V -->|是| I[映射唯一user_id]
 I --> U[检查用户启用及认证策略]
 U --> S[检查资源/凭证范围/工具安全等级]
 S --> R[原有角色/资产/账号/审批权限]
 R --> M[会话归属与参数校验]
 M --> E[执行并审计]
```

禁止尝试所有 Authenticator 直到成功；按明确 scheme 与凭证格式分发，拒绝多个 Authorization Header、同时出现冲突凭证、API Key 附带 DPoP 等异常组合。原有网页登录/API 过滤链与 MCP 链隔离。

```java
class SecurityPrincipal {
    String userId, tenantId, userType;
    String authMethod, credentialId, issuer, subject;
    String clientId, instanceId, dpopJkt, tokenJti;
    Set<String> grantedScopes;
}
```

API Key 路径从凭证记录得到 userId；OAuth 路径从已验证 issuer+sub+client_id（Keycloak azp）查可信绑定。两者统一转换为现有用户上下文。tenant、角色及资产权限以堡垒机为准。禁止直接信任模型提交的 userId、agentId、角色参数。异步执行显式传递不可变 Principal，不能复用跨请求 ThreadLocal。

最终授权 = 用户原有权限 ∩ 凭证范围 ∩ 工具策略 ∩ 实时资产/账号权限 ∩ 审批及会话约束。默认拒绝未注册工具。

| 工具 | Scope | 最低认证策略（建议默认） | 业务校验 |
|---|---|---|---|
| query_asset | bastion:asset:read | API_KEY 或 DPOP | 资产可见性 |
| list_asset_accounts | bastion:account:read | API_KEY 或 DPOP | 账号可见性 |
| create_session | bastion:session:connect | DPOP | 资产、账号、审批 |
| execute_command | bastion:command:execute | DPOP | 会话归属、命令规则、审批 |
| close_session | bastion:session:close | DPOP | 会话归属 |
| upload_file / download_file | 独立 file scope | DPOP | 路径及文件策略 |
| query_audit | bastion:audit:read | DPOP | 审计数据范围 |

上表为建议默认，管理员可显式配置 API Key 访问必要工具，但高风险生产环境不得无审批降低强认证要求。tools/list 按权限过滤，tools/call 必须再次检查。MCP session ID 不是认证凭证；每次 HTTP 请求（含 GET/DELETE/SSE 重连）重新认证，session 绑定 user_id、credential/client、DPoP key；新 Token 可在同一合法绑定下续用会话。身份禁用后按策略关闭现有会话及流。

## 10. 数据库设计（逻辑模型）

原用户表名及字段待实际源码确认。以下表按真实主键类型调整；多租户环境所有查询及唯一约束均带 tenant_id/realm_id，凭证 ID 采用全局唯一随机标识。

| 表 | 核心字段与约束 |
|---|---|
| 原用户表 | user_id, user_type, status；原角色/资产关系不变 |
| sec_user_auth_policy | user_id PK/FK, auth_mode, policy_version, updated_at |
| sec_api_key | id PK, user_id FK, key_id unique, digest, pepper_version, resource, scopes, status, expires_at, last_used_at |
| sec_oauth_client | id PK, user_id FK, issuer, external_client_id, external_subject, instance_id, provider_type, status；unique(issuer,external_client_id) |
| sec_client_key | id PK, client_id FK, kid, purpose, alg, public_jwk, jkt, version, status, valid_until；unique(client_id,kid) |
| sec_enrollment | id PK, user_id FK, code_digest, requested_grants, status, expires_at, resulting_client_id |
| sec_enrollment_challenge | id PK, enrollment_id FK, nonce_digest, two_jkt, status, expires_at |
| sec_credential_grant | credential_type, credential_id, resource, scope；组合唯一 |
| sec_signing_key | kid, realm, alg, key_ref, status, validity |
| sec_token_revocation | issuer, jti, expires_at；组合唯一 |
| sec_security_outbox | event_id, event_type, aggregate_id, payload, attempts, status |
| 原审计表或扩展表 | user_id, auth_method, credential_id, client_id, instance_id, trace_id, decision, result |

所有凭证表记录创建人、创建时间、撤销人、撤销时间和版本。Key/Client/用户禁用操作事务内写 outbox；认证缓存主动失效。避免物理删除破坏历史审计；用户删除按照原产品规范执行软删或保留审计快照。

## 11. Keycloak 兼容与源码借鉴

### 11.1 兼容接口范围

| Endpoint | LOCAL | KEYCLOAK |
|---|---|---|
| /realms/{realm}/protocol/openid-connect/token | 实现 client_credentials | 直接使用真实地址 |
| /realms/{realm}/protocol/openid-connect/certs | JWKS | 直接使用 |
| /.well-known/oauth-authorization-server/realms/{realm} | RFC 8414 元数据 | 按提供方实际元数据发现 |
| /realms/{realm}/.well-known/openid-configuration | 仅完整支持 OIDC 后发布 | 使用真实 OIDC discovery |
| /realms/{realm}/protocol/openid-connect/token/introspect | 受认证的状态查询 | 适配 |
| /realms/{realm}/protocol/openid-connect/revoke | 受认证的撤销 | 适配并补足本地状态 |
| /admin/realms/{realm}/clients | 可选兼容子集，非本期必需 | Adapter 调用 |

优先标准发现，不硬编码地址；issuer 必须与配置匹配，发现地址及 jwks_uri 限制在受信任 HTTPS 地址，不允许根据未验证 JWT 任意访问 URL。API Key 不需要 Keycloak。

### 11.2 Keycloak 模式

管理员创建堡垒机用户 → Enrollment Service 验证双密钥证明 → Keycloak Admin API 创建专用 confidential Client、启用 Service Account、关闭不需要的 flow、配置 Signed JWT 公钥、开启 Require DPoP bound tokens、配置目标 Audience 及最小权限 → 保存 Client UUID、Service Account sub、issuer/azp 与 user_id 的绑定 → 激活。SDK 直接向 Keycloak 申请 Token。

Keycloak 的 sub 通常是服务账号 ID，azp 是客户端标识；不得假定 sub 等于堡垒机用户名。通过明确的 ClaimMapper 将 resource_access 中指定客户端角色映射到内部 scope（如启用此策略）；不信任不相关客户端角色，不自动授予原有资产权限。标准 DPoP 不要求预先注册 proof key，因此外部 Keycloak 模式在 MCP 侧强制检查已注册 jkt；如需签发阶段强制绑定，需独立 Keycloak 扩展验证。禁用本地用户即使 Keycloak 仍能签发 Token，MCP 也必须拒绝。

### 11.3 源码参考与许可

参考 Keycloak ClientAuthenticator/JWTClientAuthenticator、TokenEndpoint、TokenManager、TokenVerifier、DPoPUtil、KeyProvider、ProtocolMapper 等机制。采用成熟 JOSE 库实现密码学，不复制整个 Keycloak runtime。固定版本/commit 后审查实际包路径、依赖、测试向量和许可证；复制 Apache-2.0 源码时保留版权、LICENSE/NOTICE（如适用）和修改声明。现阶段未进行固定版本源码逐行审查，不能宣称兼容性已验证。

## 12. Agent SDK 详细接口

SDK 对外统一 `AgentSecurityClient`，提供 ApiKeyCredentialProvider 与 OAuthDpopCredentialProvider。调用工具的业务代码无需区分认证流程。身份必须由可信运行环境确定，不能由 LLM 任意选择其他 profile。

```java
// 方案接口示例，尚非已实现依赖
AgentSecurityClient api = AgentSecurityClient.builder()
    .mode(AuthMode.API_KEY)
    .secretRef("env:BASTION_ACCESS_TOKEN")
    .resource("https://bastion.example.com/mcp").build();

AgentSecurityClient secure = AgentSecurityClient.builder()
    .mode(AuthMode.OAUTH_DPOP)
    .issuer("https://auth.example.com/realms/bastion")
    .keyStore(keyStoreProvider)
    .identityStore(identityStore)
    .requireDpop(true).build();
secure.keys().generate("RS256", "ES256");
secure.enrollment().register(enrollmentCode);
AccessToken token = secure.tokens().get(resource, scopes);
McpClient mcp = secure.mcp().connect(resource, scopes);
mcp.listTools();
mcp.callTool("query_asset", arguments);
```

| SDK 子模块 | 方法/职责 |
|---|---|
| KeyStore | generate/publicKey/sign/destroy；不可导出私钥的实现优先 |
| EnrollmentClient | challenge/complete/status/register |
| IdentityStore | 保存 issuer/client_id/实例及密钥引用 |
| DiscoveryClient | resource metadata、OAuth metadata、可信 issuer 验证 |
| ClientAssertionSigner | 每次申请 Token 新签名 |
| DpopProofSigner | Token endpoint proof、resource proof、nonce |
| TokenManager | acquire/get/invalidate，按剩余有效期刷新 |
| SecureHttpTransport | 按认证模式注入 Header、TLS、可信目标检查 |
| SecureMcpClient | initialize、listTools、callTool、会话、关闭及重连 |
| RotationClient | 双密钥轮换、清理旧 Token 缓存 |

Token 缓存键 issuer+client_id+resource+排序后的 scopes+认证密钥版本+DPoP jkt。内存缓存、提前 30 秒刷新、并发 single-flight。API Key 不进入 OAuth 缓存，不自动续期；轮换后从 SecretProvider 重新加载。SDK 必须校验 DPoP token_type，拒绝 Bearer 降级；对 JWT 可检查返回绑定是否一致，资源服务器始终独立验签。Nonce 挑战可安全有限重试；网络超时、业务失败不得盲目重试非幂等工具。

### 12.1 TypeScript/Python SDK

```typescript
const client = new AgentSecurityClient({
  mode: 'api_key', tokenRef: 'env:BASTION_ACCESS_TOKEN',
  resource: 'https://bastion.example.com/mcp'
});
const mcp = await client.connectMcp();
await mcp.callTool('query_asset', {asset_id: 'server-001'});
// 安全模式切换 mode 为 oauth_dpop，提供 issuer、keyStore、identityStore；
// 首次调用 enroll，后续调用工具的代码不变。
```
```python
client = AgentSecurityClient(mode='oauth_dpop', issuer=issuer,
                             profile='agent-ops')
await client.enroll(code)  # 首次注册
async with client.mcp(url, scopes=['bastion:asset:read']) as mcp:
    result = await mcp.call_tool('query_asset', {'asset_id':'server-001'})
```
跨语言共享 JSON Schema、签名向量、JWK Thumbprint、URI 规范化、错误码及兼容测试。Java 使用成熟 JOSE 库，TS/Python 选用受维护 JOSE/HTTP 库；版本在实施时锁定。

### 12.2 CLI 与第三方 MCP

`agent-auth init`、`key generate`、`enroll --code-file`、`status`、`token info`（脱敏）、`key rotate`、`mcp list`、`mcp call`、`mcp-proxy`。API Key 客户端可直接配置 Authorization Header；支持 STDIO 的第三方客户端可调用本地代理完成 OAuth DPoP。代理进程按 Agent 隔离，限制本地 IPC 权限、远端地址、工具范围；不能成为任意进程通用签名服务。OpenCode 多 Agent 共享全局 MCP 配置不等于独立身份，需要可信 Runtime 路由或独立进程；实际版本配置需联调。

## 13. MCP 发现、错误与会话

受保护资源 `https://bastion.example.com/mcp` 可发布 `/.well-known/oauth-protected-resource/mcp`，包含 resource、authorization_servers、scopes_supported、dpop_signing_alg_values_supported；只发布实际支持的能力。API Key 通过产品配置/文档声明，不伪装成 OAuth grant。OAuth 客户端按所选 MCP 版本及扩展处理发现、认证挑战和机器间授权；通用 MCP Client 对 DPoP 的兼容不保证。

| 情况 | 响应 |
|---|---|
| 无认证/错误 Key/无效 Token | HTTP 401，适当认证挑战 |
| DPoP nonce 缺失 | AS 400 / RS 401，use_dpop_nonce |
| 客户端认证失败 | OAuth invalid_client |
| 资源或范围不允许 | OAuth invalid_target / invalid_scope |
| 用户认证合法但工具/资产拒绝 | HTTP 403 或相应 JSON-RPC/MCP 错误 |
| 防重放服务不可用 | 安全拒绝，记录可观测错误，不进入执行 |

MCP initialize 与 tools/list、tools/call 使用相同的身份校验；按实际版本处理协议版本头、会话 ID、通知及 SSE。操作审批必须绑定具体用户、资产、账号、操作参数及有效期。会话和操作审计不记录完整凭证、私钥、注册邀请或服务器密码。

## 14. 密钥轮换、撤销与迁移

- 用户禁用/删除：所有 Key 与 OAuth Client 在 MCP 侧立即失效（建议管理操作成功后目标传播 ≤5 秒，高风险操作实时校验）；异步同步外部 Keycloak；关闭相关会话。缓存失效失败时高风险操作 fail closed。
- 单个 Key 撤销：只影响该 Key，不影响其他凭证或用户角色；同一用户其他凭证按策略保持可用。
- Client 禁用：拒绝签发，拒绝其历史 JWT；不影响该用户其他 Client 或 Key。
- 认证方式变更：OAUTH_DPOP_ONLY 生效后拒绝所有 API Key；不得等旧 Key 自然过期。角色或资产授权变更从业务权威服务生效，不只依赖 JWT 声明。
- 密钥轮换：新旧钥分别证明，审批后注册新钥，正常轮换短暂共存；泄露时立即撤销旧钥及相关 Token/会话。丢失旧钥走管理员重新注册。服务端签名轮换先发布新公钥、再签发、旧 Token 全部过期后删除旧公钥。
- 迁移：旧用户默认 HUMAN，原有登录不变；已有 API Token 仅经明确迁移映射到 Key 记录，无法安全迁移的旧明文凭证重新签发；不把原有会话 Token 自动当 Agent API Key。

## 15. 配置示例（拟定）

```yaml
mcp-security:
  enabled: true
  oauth-provider: local # local / keycloak / disabled
  trusted-issuers:
    - https://auth.example.com/realms/bastion
  audience: https://bastion.example.com/mcp
  api-key:
    enabled: true
    default-ttl-seconds: 2592000
    pepper-ref: vault://bastion/api-key-pepper
  dpop:
    required: true
    registered-key-required: true
    allowed-algorithms: [ES256, RS256]
    proof-max-age-seconds: 60
    future-skew-seconds: 10
    nonce-enabled: true
    replay-store: redis
    fail-closed: true
  authorization:
    provider: bastion
    default-deny: true
    high-risk-requires-dpop: true
```
配置层允许的认证方式只是全局上限，用户策略和工具策略可以进一步收紧。禁止通过客户端配置关闭服务端 DPoP 要求。

## 16. 开发计划与交付验收

| 阶段 | 工作 | 退出标准 |
|---|---|---|
| P0 | 原用户扩展、SPI、Principal、认证路由 | 原登录回归无影响，权限体系无复制 |
| P1 | API Key 创建/轮换/撤销、MCP 接入、SDK 基础 | 两用户独立 Key，正确映射及资产拒绝 |
| P2 | JOSE、private_key_jwt、DPoP、防重放、OAuth LOCAL | 正负协议测试、双实例重放测试通过 |
| P3 | 双密钥注册、Java SDK、统一管理页 | 已有用户绑定多个 Client，完整安全调用 |
| P4 | Keycloak Adapter、Provider 切换 | 同一 SDK 业务代码通过两种 Provider 测试 |
| P5 | TS/Python SDK、CLI、STDIO Proxy | 跨语言测试向量及隔离测试通过 |
| P6 | 撤销、轮换、HA、审计、安全评审 | 故障与越权测试通过后方可生产上线 |

P1 可先用于低风险兼容验证，不允许在 P6 安全验收之前默认开放高风险生产运维。

### 16.1 强制验收用例

| ID | 测试 | 预期 |
|---|---|---|
| T01 | 同一用户使用 Key 与 DPoP | 同一 user_id、不同 auth_method |
| T02 | 两个 Agent 使用不同凭证 | 权限和审计隔离 |
| T03 | Key 错误、过期、撤销 | 401 |
| T04 | Key 调用 DPoP-only 工具 | 拒绝 |
| T05 | 用户切换 DPOP_ONLY | 历史 Key 不可用 |
| T06 | 注册码过期/重放/并发消费 | 拒绝或同一幂等结果 |
| T07 | 公钥与注册证明不匹配 | 拒绝 |
| T08 | Assertion 错误签名、aud、时间、重放 | 拒绝 |
| T09 | Token 错误 issuer/aud/alg/过期 | 拒绝 |
| T10 | DPoP Token 当 Bearer 使用 | 拒绝，不回退 |
| T11 | Token 被复制但无对应私钥 | 拒绝 |
| T12 | Proof htm/htu/ath/jkt/nonce 不匹配 | 拒绝 |
| T13 | 两实例并发消费同一 proof | 最多一次通过 |
| T14 | Redis 故障 | DPoP 拒绝，业务不执行 |
| T15 | 伪造 user_id、跨租户、未授权资产 | 拒绝 |
| T16 | tools/list 未展示工具直接调用 | 拒绝 |
| T17 | 其他用户或凭证访问已有会话 | 拒绝 |
| T18 | 禁用用户、角色或资产变更 | 在约定撤销窗口内生效 |
| T19 | 非幂等工具网络超时 | 不自动重复执行 |
| T20 | Keycloak 与 LOCAL 切换 | SDK 业务接口一致 |
| T21 | Keycloak 未注册 DPoP 公钥 | MCP 拒绝 |
| T22 | 普通网页登录及原业务 | 回归通过 |
| T23 | 三语言 SDK 签名和指纹一致 | 共同测试向量通过 |
| T24 | 非可信重定向、伪造代理头、重复认证头 | 拒绝且不泄露凭证 |
| T25 | 正常轮换与紧急撤销 | 正常无中断；紧急旧凭证失效 |

建议性能初始目标：本地 API Key/JWT+DPoP 认证附加延迟 p95 分别不超过 10/30 ms（不含业务耗时，需在客户实际硬件与 Redis 网络条件下压测）；记录吞吐、p50/p95/p99、失败率、缓存命中及撤销传播延迟。不能将建议值当作已测结果。

## 17. 参考规范与待确认事项

- Keycloak DPoP 官方指南：https://www.keycloak.org/securing-apps/dpop
- Keycloak 源码：https://github.com/keycloak/keycloak
- Keycloak Admin REST API：https://www.keycloak.org/docs-api/latest/rest-api/index.html
- RFC 9449 DPoP：https://www.rfc-editor.org/rfc/rfc9449
- RFC 7523 JWT 客户端认证：https://www.rfc-editor.org/rfc/rfc7523
- RFC 7638 JWK Thumbprint：https://www.rfc-editor.org/rfc/rfc7638
- RFC 6749、6750、7519、8414、9068、8707、7662、7009、8725、9700、9728：https://www.rfc-editor.org/
- MCP 规范：https://modelcontextprotocol.io/specification/

待开发前确认：堡垒机真实用户表、权限与会话服务接口；现有 API Token 格式与迁移策略；Java/Spring 版本；MCP transport 及协议版本；Keycloak 固定版本的 Signed JWT、DPoP、Audience 与管理接口；客户是否允许 API Key 执行高风险工具。本文不假设已经取得源码或完成测试。最终建议以“一个用户、多凭证、统一授权、双认证入口、可替换 OAuth Provider”为设计基线。
