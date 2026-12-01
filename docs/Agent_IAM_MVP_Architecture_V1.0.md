# Agent IAM 通用身份控制平台产品规划与架构设计

设计版本 V1.0 | 首发产品 V0.1.0 | 状态：待评审

## 1. 产品定义与范围

以真实 Keycloak 为身份协议引擎，建设独立的 Agent 身份控制平台。首版仅管理 Agent、实例、凭证、应用和访问授权；管理员登录属于控制面，不建设完整自然人 IAM。继承《堡垒机 MCP 双模式身份认证模块详细设计 V2.0》的原则：堡垒机 Agent 等同本地用户，原角色、资产、账号、审批、会话和审计仍归堡垒机。平台全局 Agent 不替代本地用户；通过显式绑定关联多个应用。统一身份不等于共享 Token。

MVP 必须：Agent CRUD/禁用、应用注册、用户绑定、应用授权、API Key、双密钥注册、OAuth client_credentials/private_key_jwt/DPoP、资源安全 SDK、Java/TypeScript 客户端、最小 CLI/STDIO proxy、审计、中文英文、Compose 安装。Python SDK 后续。排除自然人治理、复杂组织、工作流、通用 ABAC、设备证明、跨域联邦、任务编排。

## 2. 底座与架构决策

采用未修改的 Keycloak 发行版 + 必要 SPI + 自研管理层；不重写 OAuth/JWT/DPoP 签发，不复制 Keycloak 数据库。26.4 起 DPoP 正式支持；选受安全维护的版本并固定 tag/commit/image digest，具体版本待 P0 核验。Keycloak Admin API 是稳定集成边界；SPI 尤其 private SPI 可能变化。仅在无法扩展时维护最小补丁，保留 Apache-2.0 版权、NOTICE 和修改记录。独立产品品牌。

```mermaid
flowchart TD
 UI[Vue3 管理控制台] --> CP[Spring Boot 控制面]
 CP --> DB[(产品 PostgreSQL)]
 CP -->|Admin REST| KC[Keycloak 协议引擎]
 KC --> KD[(Keycloak 独立数据库)]
 AG[Agent SDK] -->|注册/API Key管理| CP
 AG -->|private_key_jwt + DPoP| KC
 AG -->|API Key 或 DPoP| RS[资源安全 SDK / MCP Starter]
 RS -->|API Key introspection / 状态| CP
 RS -->|JWKS 缓存| KC
 RS --> RD[(Redis 防重放)]
 RS --> BA[应用本地用户与业务授权]
```

控制面 Java21/Spring Boot、Vue3/TS/Element Plus/vue-i18n；Keycloak Quarkus 原生运行；PostgreSQL 分库分账号、Flyway 仅管理产品库；Redis 外部资源 replay 与状态缓存；Docker Compose；OpenAPI 3；Prometheus。旧堡垒机 Java8 接入使用独立兼容 SDK 或安全 sidecar，不加载 Java21 字节码。MVP 单企业部署、单 Agent Realm，管理 Realm/客户端隔离；schema 保留 tenant_id，暂不承诺 SaaS 多租户隔离。

## 3. 身份、应用与授权模型

| 对象 | 含义 | 权威来源 |
|---|---|---|
| Agent | 不可变 UUID，全局逻辑身份、显示名、负责人、状态 | 产品库 |
| Instance | Agent 运行实例，可独立撤销 | 产品库 |
| OAuth Client | 每实例一个专用机密客户端（MVP 每实例每应用一个，确保 audience 隔离） | Keycloak + 映射 |
| Application | 独立资源 URI、audience、允许认证方式、验证服务身份 | 产品库 + Keycloak resource client |
| Binding | agent_id + app_id -> local_subject_id | 应用确认、产品记录 |
| Grant | Agent 对应用允许的粗粒度 scopes、认证模式 | 产品库 |
| Credential | API Key 或 auth/DPoP 公钥，独立状态与版本 | 产品库，认证公钥同步 Keycloak |

一个 Agent 可以绑定堡垒机 user_id=10086、知识库 user_id=20012。绑定须由应用管理员确认或由可信应用管理接口完成，不能由 Agent 自报。默认不自动创建本地用户。用户禁用、映射缺失、权限不足任一条件均拒绝。所有应用授权取平台 grant ∩ 凭证限制 ∩ 本地业务权限 ∩ 动态风险策略。认证等级不是业务角色。

Keycloak service account 的 sub 并非业务 Agent ID；以受信 issuer+sub+azp 映射 client/instance/agent，校验 aud。自定义 mapper 可输出 agent_id、instance_id，但来源必须是受控注册元数据。关闭 Full Scope Allowed、网页登录、password/implicit grant；启用 service accounts、Signed JWT、Require DPoP bound tokens。每实例每应用专用 client，audience mapper 仅目标应用，避免默认 audience/role 泄漏。后续验证 RFC8707 后再优化为每实例单 client；不依赖未验证 resource 参数语义。

## 4. 双认证模式

每 Agent 和每应用均有 API_KEY_ONLY / OAUTH_DPOP_ONLY / BOTH 策略，实际允许集合取交集；新 Agent 默认 DPoP。API Key 仅访问明确允许的资源及工具，高风险默认强制 DPoP 并保留应用审批。禁止失败后自动降级。

### 4.1 API Key
管理员创建应用范围内的 key，默认 30 天、可配置上限，CSPRNG 256-bit secret，格式 `agk_<keyid>.<secret>`，只显示一次。DB 保存 keyid、HMAC-SHA256(secret, pepper)、agent/app/instance、scope、expires/status；pepper 放秘密存储，常量时间比较。标准请求 `Authorization: Bearer agk_...`；不是 OAuth Token、不是 Client Secret。外部资源使用经过认证的专用 `/api/v1/credentials/api-keys/introspect` 验证，按调用方绑定 app 检查，返回 active、subject、scope、expiry、auth_method。不可任意查询其他应用；不记录凭证明文。首版不缓存正向结果以便立即撤销，故障拒绝。限流、HTTPS、禁止 URL 参数传 key。

### 4.2 公私钥注册
管理员创建绑定 agent/instance/app 的一次性邀请，随机码只显示一次、哈希保存，10分钟过期。SDK 本地生成 RSA/EC auth key 和 ES256 DPoP key；提交公钥，服务端产生 60 秒挑战；两私钥各自签名绑定 challenge、nonce、aud、双方 jkt、iat/exp/jti 的专用 JWT。服务端验签、原子消费、审核（首版管理员邀请即预授权）、建立 PENDING_PROVISIONING，后台幂等配置 Keycloak client、证书、公钥和角色，再转 ACTIVE。仅返回公钥/引用、issuer/client_id/resource。失败重试/补偿、禁用残留 client。状态查询使用短期注册事务凭证或签名挑战。Keycloak 原生证书导入优先，SDK 可生成自签公钥证书（只作为预注册密钥载体，非 CA 信任）；不上传私钥，不接受任意外部 JWKS URL。Keycloak API 字段和证书格式在 P0 实测。

```mermaid
sequenceDiagram
 participant M as 管理员
 participant C as 控制面
 participant A as Agent SDK
 participant K as Keycloak
 M->>C: 创建Agent与应用授权及邀请
 A->>A: 本地生成双密钥
 A->>C: 邀请码与公钥
 C-->>A: Challenge
 A->>C: 双签名证明
 C->>C: 验证并原子消费邀请
 C->>K: 幂等创建client及配置凭证
 K-->>C: 就绪
 C-->>A: ACTIVE及issuer/client_id
```

### 4.3 OAuth + DPoP
SDK 发现可信 issuer，生成 auth 私钥签名 assertion（iss=sub=client_id，aud=经验证的 token endpoint/所选版本支持的 audience，exp 60s，唯一 jti），另生成 DPoP proof（typ=dpop+jwt、非对称 alg、公开 jwk、htm、htu、iat、jti、必要 nonce）。调用原生 `/realms/{realm}/protocol/openid-connect/token`，form grant_type=client_credentials、client_id、client_assertion_type=urn:ietf:params:oauth:client-assertion-type:jwt-bearer、client_assertion、scope，DPoP header。Keycloak 验证并签发 cnf.jkt 绑定 Token。MVP 不使用 refresh token。真实 Keycloak 签发 JWT 格式不强改为 at+jwt，验证按固定发行版 profile，禁止 ID Token 混用。Token 有效期建议 300 秒。

预注册 DPoP key 与原生 DPoP 不同：MVP 在资源端检查 cnf.jkt 属于该实例的 ACTIVE credential；即使攻击者用另一 DPoP key 取得 Token 也不可访问应用。若要求签发阶段即拒绝，P0 评估 Keycloak Client Policy executor 的可靠扩展点，后续实现；不声称默认支持。Keycloak Assertion 防重放、nonce 能力及集群行为须测试，必要时最小扩展。

## 5. 资源服务器安全

请求 `Authorization: DPoP <access_token>` + `DPoP: <proof>`，每次 HTTP 请求新 proof，资源 proof 附 ath=base64url(SHA256(ASCII(token)))。检查受信 issuer、JWT 签名及算法、exp/nbf/必要声明、aud、client/subject 映射、token 类型、cnf.jkt；验证 proof typ/alg/公钥合法性/签名/htm/htu（不含 query fragment）/iat/nonce/ath/jkt；Redis SET NX EX 原子消费按安全域+jkt+jti 的哈希，TTL 覆盖完整接受窗口；检查预注册 key、Agent/应用/grant/binding 状态。然后 MCP Dispatcher 检查 tool scope 及本地授权。任何失败不执行。普通 Bearer 不可使用 DPoP-bound token；API Key 独立识别，不做模糊回退。可信代理还原 URI、禁止任意 forwarded header；HTTPS、限制 JWT/JWK 尺寸、未知 kid 刷新限流。DPoP 不签请求体、不证明设备硬件身份。nonce 只在支持/要求时处理，资源端可启用；Keycloak nonce 互操作实测。

MCP 采用 Streamable HTTP，保护 initialize、tools/list、tools/call 及后续会话请求，绑定会话到 agent/client/app，tools/list 过滤不能代替 tools/call 强制授权。发布 `/.well-known/oauth-protected-resource/mcp`（资源 URI 对应路径），声明 authorization_servers、scope；OAuth 客户端凭证扩展及通用 MCP 客户端 DPoP 兼容性测试。无支持时使用独立 SDK/STDIO proxy；非幂等工具不可盲目重试，审批和会话撤销仍由应用负责。

## 6. 接口设计

保留 Keycloak 原生 URL、Discovery、JWKS、introspect、revoke 和 Admin REST，不仿造另一套同名接口。产品 API `/api/v1` 独立：

| Method / Path | 用途 |
|---|---|
| POST/GET /agents | 创建/分页查询 |
| PATCH /agents/{id} | 修改/禁用 |
| POST /agents/{id}/instances | 实例创建 |
| POST/GET /applications | 应用注册/列表 |
| PUT /agents/{id}/bindings/{appId} | 经应用确认的本地用户绑定 |
| PUT /agents/{id}/grants/{appId} | 应用授权及认证策略 |
| POST /agents/{id}/api-keys | 生成应用限定 Key |
| DELETE /api-keys/{id} | 撤销 |
| POST /enrollments | 管理员发邀请 |
| POST /enrollments/challenges | SDK 申请挑战 |
| POST /enrollments/complete | 双签名绑定 |
| GET /enrollments/{id}/status | 受保护状态查询 |
| POST /credentials/{id}/rotate | 认证并证明新旧密钥轮换 |
| POST /credentials/api-keys/introspect | 应用认证后验证 Key |
| POST /identity/resolve | 受信资源服务查询绑定和实时状态 |
| GET /audit-events | 分页审计 |

管理 API 用独立管理 OIDC client，RBAC PLATFORM_ADMIN/IDENTITY_OPERATOR/APP_ADMIN/AUDITOR，应用管理员限自己的应用；资源查询使用独立服务凭证，不能使用 Agent token。审计不记录秘密。统一业务错误 `{code,message,args,trace_id}`，OAuth 错误保持标准字段不翻译 code。HTTP 401 无效身份，403 权限不足；MCP 工具错误按协议映射。OpenAPI、JSON Schema、契约测试。

## 7. 数据库及一致性

表：agent(id,tenant_id,code,name,owner,status,version)、agent_instance(id,agent_id,status)、application(id,resource_uri,audience,auth_policy,status)、agent_app_binding(agent_id,app_id,local_subject_id,status)、agent_app_grant(agent_id,app_id,scope,auth_policy)、oauth_client_binding(instance_id,app_id,issuer,kc_client_uuid,client_id,service_account_sub,status)、credential(id,client_id,agent_id,app_id,purpose,kid,jkt,public_jwk,status,version,expires_at)、api_key(id,agent_id,app_id,digest,pepper_version,scope,status,expires_at)、enrollment(id,code_hash,agent_id,instance_id,app_id,status,expires_at)、challenge(id,enrollment_id,nonce_hash,auth_jkt,dpop_jkt,expires_at)、outbox(id,type,payload,status,retry_at)、audit_event(id,actor,agent_id,app_id,credential_id,auth_method,result,trace_id,created_at)。所有业务唯一键含 tenant 范围（首版固定 tenant）；绑定、grant 唯一，issuer+client_id 唯一，keyid 唯一；乐观锁、外键、时间索引。状态 CREATED/PROVISIONING/ACTIVE/SUSPENDED/REVOKED/FAILED。凭证 PENDING/ACTIVE/RETIRING/REVOKED。跨 Keycloak 与产品库不做伪分布式事务，使用 outbox、幂等 client id、对账与失败补偿；只有双方就绪才激活。禁用先在产品库拒绝资源访问，再同步 Keycloak。资源端首版实时 resolve，不依赖 JWT 到期；故障 fail closed。轮换可先建立新 client/key 后短暂并行、再撤销旧，避免依赖未验证的 Keycloak 多证书能力。私钥泄露立即禁用、重新邀请；禁止旧凭证恢复。Keycloak realm signing key 使用原生轮换，JWKS 缓存过渡。

## 8. SDK 与工程结构

```
agent-iam/
  upstream/                 # 锁定上游版本与补丁清单，不复制全源码
  keycloak-extension/       # mapper/event listener/必要client policy
  control-plane/           # Spring Boot 模块化单体
  console-web/             # Vue3 TS
  protocol-spec/           # OpenAPI、schemas、fixtures
  resource-security-java/  # JWT/DPoP、API Key verifier、resolve
  resource-security-spring5/ # 兼容性验证后交付
  resource-security-spring6/
  mcp-security-starter/
  sdk/java/
  sdk/typescript/
  cli/                     # TS CLI + stdio proxy
  examples/bastion-mcp/
  examples/agent/
  tests/conformance/
  tests/integration/
  deploy/compose/
  docs/zh-CN/
  docs/en-US/
```

SDK API（拟定）：`AgentSecurityClient.keys().generate()`、`enroll(invite)`、`identity()`、`tokens().get(resource,scopes)`、`http().send(request)`、`mcp().connect(resource)`、`rotate()`；API Key 模式 `fromApiKey(secretRef,resource)`，不调用 Token Endpoint。KeyStore SPI 只暴露 generate/publicKey/sign/destroy；默认 OS 权限保护的加密 keystore，私钥不进入 prompt/log，后续 HSM/TPM。Token cache key=issuer/client/resource/normalized scopes/key version/jkt；内存缓存、单飞刷新、每次新 proof、nonce 按服务器隔离。拒绝不可信重定向/issuer/JWKS，HTTPS 默认。CLI init/key generate/enroll/status/mcp list/mcp call/mcp-proxy/rotate/doctor。多 Agent 运行隔离，proxy 不允许任意进程调用签名；不保证通用 OpenCode 全局配置能区分 Agent。Java/TS 共用 RFC7638、ath、URI、签名测试向量。

## 9. 国际化与前端

V0.1 zh-CN / en-US，默认 English（可部署设置默认中文）；管理 UI 优先用户显式语言 > 个人设置 > Accept-Language > 系统默认。Vue i18n 使用稳定 key，禁止拼接文案，参数化复数/日期/数字；后端 Spring MessageSource，错误 code 不变，message 按 Accept-Language，审计事件保存 code+参数而非翻译文本；Keycloak 启用 Realm localization、独立 login theme/messages，按实际 Keycloak 支持 locale 映射 zh-CN/en-US 到对应语言。时间 UTC 存储、IANA 时区显示，UTF-8、Unicode 名称，内部 ID 不受语言影响。SDK CLI 支持 --locale 与 LANG，文档 zh-CN/en-US 双语、API 字段不翻译。CI 比较 key 集合、占位符、缺失翻译、Playwright 两语言流程；长英文和中文布局、键盘无障碍。后续 RTL 预留 CSS logical properties。品牌主题不修改上游核心。

导航：Overview / 概览；Agents / 智能体；Applications / 应用；Credentials / 凭证；Enrollments / 注册绑定；Audit / 审计；Settings / 设置。Agent 详情 tabs：基本信息、应用授权、实例与密钥、API Keys、审计。应用页显示 issuer/audience/resource、接入示例、绑定和认证策略。密钥明文一次显示、之后仅指纹/尾号；管理操作二次确认。首版不复制 Keycloak 全量管理后台。

## 10. 部署与运维

Compose: console、control-plane、keycloak、postgres、redis、reverse-proxy、demo-mcp（测试 profile）。Keycloak production start + build 后的固定镜像，TLS、公开 issuer URL 固定，管理端点限制网络，非 root、secrets、备份、health/readiness；数据库独立账号，Redis ACL。初始管理员通过受保护 bootstrap 注入，禁止默认密码。安装后自动初始化 agent realm/client policy/管理 client，幂等、不得覆盖客户配置。升级先备份、读上游 migration guide、预生产测试、产品 Flyway 与 Keycloak 各自迁移；不承诺数据库降级，回滚使用一致备份。日志脱敏、Prometheus 低基数 metrics、时钟同步。首版单节点，不承诺 HA；多节点上线前共享 replay、状态一致性和 Keycloak 集群测试。

## 11. 实施计划及退出条件

| 阶段 | 任务 | 退出条件 |
|---|---|---|
| P0 | 固定 Keycloak 版本，真实验证 private_key_jwt+DPoP、证书导入、aud、replay、nonce、SPI | 两个 client 独立签发且错误凭证拒绝；记录兼容矩阵 |
| P1 | 产品骨架、管理员、Agent/应用/绑定、国际化、DB | 中英文创建 Agent、应用及权限，幂等 provisioning |
| P2 | API Key、资源认证、审计、撤销 | 应用 A key 不可访问 B，撤销即时生效 |
| P3 | 注册、双密钥、SDK、资源 DPoP | 盗用 Token、错误 jkt、重放均拒绝 |
| P4 | Java/TS SDK、CLI proxy、堡垒机 demo | 两 Agent 两应用完整闭环，旧本地用户权限不变 |
| P5 | 安全测试、安装升级、双语文档 | 所有阻断测试通过，Compose 干净环境可复现 |

验收必测：正确/错误 assertion、过期/重放 assertion；邀请码过期、并发消费、公钥替换；无 proof、错误签名、错 htm/htu/ath/jkt、过期、并发重放、Bearer 降级、错误 aud/iss/ID token；API Key 过期/撤销/跨应用、策略变更；Agent 禁用及旧 Token、Redis/控制面故障、Keycloak provisioning 失败重试；本地 user 禁用、资产越权、会话串用、直接调用隐藏工具；新旧密钥轮换；管理权限越权；语言切换/翻译覆盖；干净安装、备份恢复。性能目标建议实验环境 4vCPU/8GB 下先测 50 并发，认证验证 P95<100ms（含实时 resolve，排除业务），token P95<500ms；不是实测承诺，记录硬件/负载/冷暖缓存/失败率再定 SLA。

## 12. 版本路线与交付

V0.1 Agent MVP；V0.2 自动轮换、批量同步和 Python SDK；V0.3 动态策略、委托/审批；V0.5 工作负载/设备身份；V1.0 自然人和联邦、多租户。首版交付产品镜像、Keycloak 扩展 JAR、Java/TS SDK、CLI、Compose、demo、OpenAPI、双语手册、测试报告、SBOM/license 清单。不要在 MVP 引入完整微服务、通用工作流、完整 Keycloak UI fork。

## 13. 参考与待验证

- https://www.keycloak.org/2025/10/dpop-support-26-4
- https://www.keycloak.org/securing-apps/dpop
- https://www.keycloak.org/docs/26.4.7/server_admin/
- https://www.keycloak.org/docs/26.4.7/server_development/
- https://github.com/keycloak/keycloak
- https://www.keycloak.org/docs-api/latest/rest-api/index.html
- https://www.rfc-editor.org/rfc/rfc9449 ; RFC 7523/7638/8414/9728/9700/8725/6749/7662/7009
- https://modelcontextprotocol.io/specification/ ; https://github.com/modelcontextprotocol/ext-auth

依据上版 V2.0 文档及公开 Keycloak 文档规划；未编译、未运行真实 Keycloak 或读取堡垒机源码。具体版本、API 属性、SPI 兼容性、证书导入、多语言覆盖、MCP client 扩展兼容性和性能均为 P0/P5 实测项。首版选择单企业、每实例每应用 client、实时状态检查及 Java/TS SDK 是设计决策，可评审修改。
