# 真实环境发布验收（尚未运行，全部为阻断项）

- [ ] `docker compose up --build` 全新环境成功，Keycloak 两个 Realm 导入、数据库隔离、Flyway 迁移、Redis 可用。
- [ ] 管理员登录成功，Agent token 访问管理 API 被拒绝；无角色的管理用户拒绝，登录/界面中英文正确。
- [ ] 创建两 Agent、两不同资源 URI 应用，绑定两个不同本地用户；同一 Agent 允许绑定两个应用；本地用户 ID 不可未经撤销直接替换。
- [ ] API Key 正常调用，错误/过期/撤销 Key 拒绝，应用 B 的 verifier 无法验证应用 A key；普通 Bearer JWT 拒绝。
- [ ] 双密钥注册合法，过期/重复邀请、错误签名、替换公钥、竞争消费挑战拒绝；注册失败无法使用身份。
- [ ] 检查 Keycloak Client 为 client-jwt、禁用浏览器/password/implicit、开启 Service Account 和 DPoP；inline JWKS 实际可用，签名算法配置正确。
- [ ] 原生 Client Credentials + private_key_jwt 获得 DPoP Token；正确 azp/sub/aud/cnf；无 Proof、错误私钥、旧 Assertion 重放拒绝，测试 Keycloak 实际 nonce 响应。
- [ ] 正确 DPoP 调用，缺 Proof、错误签名/typ/alg/htm/htu/ath/jkt、过期/未来 iat、重复 proof 拒绝；并发相同 proof 仅一个通过。
- [ ] 用注册认证密钥及另一套 DPoP key 申请 token：即使 Keycloak 允许签发，资源端必须拒绝；把 DPoP Token 作为 Bearer 拒绝。
- [ ] 跨应用 Token audience/Client 映射拒绝；未注册 Client、错误 issuer、错误签名、ID Token 拒绝。
- [ ] 权限扩张不使旧凭证提升权限，缩小后立即生效；绑定撤销/重绑后旧凭证不映射新用户。
- [ ] Agent、应用、注册、Key 禁用/撤销后旧 token 拒绝；Keycloak 同步失败依然拒绝应用访问；重新启用的状态行为符合预期。
- [ ] Redis/DB/验证服务故障 fail closed；Keycloak 暂停时既有 JWT 验签行为受 JWKS 缓存影响，未知 key 不放行。
- [ ] MCP tools/list 过滤、tools/call 强制校验、本地禁用用户、未授权资产拒绝；DPoP-required 操作拒绝 API Key。
- [ ] 真 Java8 堡垒机环境加载适配器；Java SDK 完整注册/Token/调用；TypeScript SDK CLI 和实际 OpenCode 配置互通（无 SSE 仅 demo 适用）。
- [ ] 真实浏览器验证所有界面、语言、表单、错误、退出、密钥只显示一次；无秘密日志与持久化浏览器 token。
- [ ] 生产 TLS、可信代理、密钥/secret 管理、备份恢复、依赖漏洞扫描和 OCI digest 锁定；独立安全审查。
