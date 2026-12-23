# V0.1.0-alpha.1 开发差异与验收报告

> 后续版本已补充 [Keycloak 与 Go 代理端到端验证](zh-CN/keycloak-proxy.md)。以下记录保留初始 Alpha 验收范围。
## 结论

本轮交付的是可审查、可在具备依赖下载能力的环境构建的源码 Alpha。不是已经部署通过的正式 MVP。当前环境有 JDK 21、Node 22.16、Python 3，没有 Maven、Docker，Maven Central DNS 解析失败。没有 Keycloak 实例用于真实联调。未执行控制面完整依赖编译、前端 npm install/build、容器运行或真实数据库迁移。不能据此声称 Keycloak 兼容性已通过。

## 已执行测试

| 项目 | 结果 | 范围 |
|---|---|---|
| TypeScript SDK | 9/9 PASS + tsc noEmit | RSA/ES256 签名、JWK 指纹、ath、TLS URL、加密私钥存储、真实本地 HTTP mock Token/Nonce/缓存/请求签名、API Key、防降级、双签名注册 |
| Java 8 Resource Adapter | PASS | `javac --release 8` 编译；JDK21 上运行 mock verifier 测试，身份、权限、拒绝错误 URI/普通 JWT、DPoP 强度、失败关闭；未在 Java8 JRE 实际运行 |
| Java 21 Agent SDK | PASS | JDK21 编译，RSA/ES256 签名、指纹、hash、URL 策略；使用 fixture JSON codec，未真实联调 OAuth |
| Demo MCP | 1/1 PASS | 本地 HTTP + mock verifier，未认证拒绝、未知本地用户、scope、工具过滤和资产拒绝 |
| i18n | PASS | zh/en JSON key 集合一致；未进行浏览器渲染或逐页测试 |
| 配置检查 | PASS | POM XML / YAML 解析、Python 初始化生成 Realm 与文件权限检查、Node syntax check |
| Keycloak / Spring / Vue / Compose | NOT RUN | 环境限制，必须本地部署后验证 |

原始测试日志在 `tests/*-test-results.txt`；使用 `tests/run-local.sh` 复现。两份 JAR 已真实编译，控制面、前端只有源码，不提供虚假的已构建镜像。

## 相对设计 V1.0 的实现取舍

1. 使用 Keycloak 26.8.2 官方镜像 tag，Admin REST API 与 inline JWKS，未 fork 核心。固定 OCI digest、完整依赖锁定、版本维护及安全补丁需在 P0 联调确认。
2. Alpha 控制面使用一个集中验证入口 `/api/v1/verify`，应用专属秘密保护。Keycloak JWT/DPoP 验证集中实施；Java8 适配器只做请求封装和可信结果解析。未来再拆本地验签 Starter。服务故障时拒绝请求，不能降级。该设计引入控制面网络开销与可用性依赖。
3. 单企业、单 Agent Realm。管理 Realm 与 Agent Realm 隔离。只实现 platform-admin，不提供细粒度 APP_ADMIN/AUDITOR、租户或组织管理。管理台基础列表暂限 100 项，无完整分页、搜索、报表。
4. enrollment 即本阶段认证实例，每个应用/注册一个 OAuth Client。无独立运行实例生命周期表，无任意远程 JWKS URL。两套公钥预注册，资源端强制 DPoP 指纹一致。Keycloak 端默认仍能给其他 DPoP key 签发绑定 Token，但应用拒绝。
5. OAuth token 的 audience 来自原生 mapper；Alpha 不依赖 Keycloak 原生 scope 动态协商，权限由凭证签发/注册时快照与实时应用 grant 的交集决定。扩大权限需新凭证。绑定撤销/重建使用 epoch 阻止旧凭证映射到新本地用户。
6. 注册邀请一次性，原子状态转换；Keycloak 同步 best-effort，失败时业务拒绝并审计。尚无持久化 outbox、自动补偿/对账，存在未完成或残留 Client，必须管理员处理。Keycloak Client 禁用及并发竞态需真实测试。
7. API Key 固定 30 天，256-bit 随机秘密，HMAC 存储；没有 pepper 多版本轮换、应用 verifier secret 自助轮换。认证服务同步查状态，无正向缓存。简单 Redis 按源地址限流，不等于生产级配额/DoS 防护；Redis 故障 fail closed。资源端已实现 jti 防重放，尚未启用资源端 nonce 挑战；Token Endpoint nonce 由 SDK 处理。Keycloak 自身 Assertion/DPoP 重放保护需真实测试。
8. TypeScript SDK 支持加密文件存储；Java SDK caller-managed 密钥存储和 JSON Codec。没有 Windows Keychain/TPM/HSM 适配。命令行代理只支持无状态 JSON，不支持完整 Streamable HTTP SSE、会话绑定、服务端推送。Java8 adapter 不是完整 Starter。没有改造实际 OpenCode、堡垒机、AKB 或 Octop。
9. 中英文 UI 及部分业务 API 错误、事件代码映射已实现；Keycloak 原生 login locale 使用 Realm 设置，未做独立品牌主题或全站浏览器翻译验收。CLI 错误仍主要是英语，未完成双语完整 SDK 文档。尚未加入完整 OpenAPI、Prometheus、SBOM、依赖锁、HA、升级和备份恢复验证。
10. Compose `start-dev`，端口仅 localhost。禁止公网/生产使用。上线需 HTTPS、秘密管理、受维护版本、反代 URI 信任、Redis ACL/TLS、审计完整性和保存策略、系统安全评审、镜像扫描及全部负面测试。

## 下一阶段优先级

- P0 阻断：在实际 Docker 环境先运行完整 Maven/Vue 构建、Keycloak realm import、inline JWKS/Signed JWT/DPoP Token、audience、类型声明、Assertion 重放、Realm 角色及账号配置；固定通过测试的发行版与镜像 digest。
- P1：完整真实环境 E2E，两 Agent 两应用，验证绑定/授权/禁用/撤销/失败关闭/并发安全。修复所有集成问题后完善 outbox、Keycloak SPI 审计、资源 SDK 本地验证与分布式状态更新。
- P2：生产配置、凭证轮换、会话绑定、完整 Java8/Spring5 接入、SDK 流式 MCP、UI 分页和国际化覆盖、备份恢复、发布物安全审核。全部验收通过后才能标记 V0.1.0。

参考：Keycloak release https://www.keycloak.org/2026/11/keycloak-2682-released ; DPoP guide https://www.keycloak.org/securing-apps/dpop ; RFC 9449 https://www.rfc-editor.org/rfc/rfc9449 ; RFC 7523 https://www.rfc-editor.org/rfc/rfc7523 ; RFC 7638 https://www.rfc-editor.org/rfc/rfc7638 ; Keycloak Javadocs https://www.keycloak.org/docs-api/latest/javadocs/constant-values.html .
