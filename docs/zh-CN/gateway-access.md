# Agent IAM 代理访问治理

本版本沿用 Keycloak 签发令牌和项目的应用校验协议。参考 Okta 的[令牌验证与在线内省](https://github.com/okta/okta-developer-docs/blob/master/packages/@okta/vuepress-site/docs/guides/validate-access-tokens/main/index.md)及[令牌和会话撤销](https://github.com/okta/okta-developer-docs/blob/master/packages/@okta/vuepress-site/docs/guides/revoke-tokens/main/index.md)，将凭证有效性、应用授权、凭证失效及外部客户端同步分别处理。没有连接 Okta 租户，也不提供 Okta 私有 API 兼容层。

## 配置

升级控制面时由 Flyway 执行至 V16。V16 增加[治理运营中心与整改工单](operations.md)。V15 增加[强制防护清单与证据覆盖率](coverage.md)。V14 增加[身份源运行管理](source-console.md)。V13 增加[撤权自动重试与告警](disable-retry.md)。V12 增加[身份事件与撤权重试](identity-events.md)。V11 增加[转岗与应用联动撤权](lifecycle-access.md)。V10 增加[应用认证策略与权限复核](workforce-policy.md)。V8 和 V9 增加[员工身份与应用单点登录](workforce.md)。V7 增加[执行模式、任务委托和防护登记](execution.md)。V6 增加[组织层级与复核](organization.md)。V5 增加[目录组成员条件](directory-groups.md)。V4 增加[人员目录与跨应用撤权](directory-lifecycle.md)。V3 增加[应用权限组](application-groups.md)。原绑定到期时间为空，原有普通验证协议保持兼容。网关路由默认无授权。建议每个租户独立注册应用并使用独立校验密钥。应用的资源 URI 须等于网关对外的 HTTPS 代理地址，不能带查询参数。

1. 创建应用和智能体，绑定 local_subject。确保应用 ID、智能体 ID、主体同时匹配网关受信证书映射。
2. 按最小权限为绑定授予范围，例如 `proxy:llm:chat proxy:mcp:search`。凭证签发时也必须包含对应范围。收窄绑定立即限制旧凭证，后来新增的权限仍需新凭证。
3. 在“代理访问策略”选择应用和范围。默认要求 DPoP。仅测试或明确允许兼容模式时选择 DPoP / API Key。修改策略会增加 revision，待执行的旧审批需要新执行号重新申请。
4. 在“身份绑定”可设置带时区的未来截止时间。过期后续期会更换绑定版本，需重新签发凭证。重新保存原绑定不会删除有效期。
5. 在“智能体”可撤销全部应用的凭证。操作保留绑定，轮换 binding_epoch，禁用 API Key 并撤销注册记录。完成本地事务后尝试禁用关联 Keycloak 客户端。若同步失败可重试，重试也会撤销期间新签发的凭证。下游离线验签系统、独立 IdP 会话及在途请求需要单独处理。

## 接口

下列路径相对 /api/v1/admin，要求现有管理端 JWT 和 platform-admin 角色。

| 操作 | 路径 | 内容 |
|---|---|---|
| GET | /applications/{app}/gateway-access | 列出路由策略、认证模式与版本 |
| PUT | /applications/{app}/gateway-access/{scope} | `{"enabled":true,"require_dpop":true}` |
| PUT | /agents/{agent}/bindings/{app}/lease | `{"valid_until":"2030-01-01T00:00:00Z"}` |
| POST | /agents/{agent}/revoke-credentials | 提交审批，返回 id 和 PENDING，见[撤权审批](revocations.md) |

网关通过 X-App-Id、X-App-Secret 调用 POST /api/v1/verify，在原请求体增加 gateway_scope。格式为 proxy:类型:别名，类型限定 llm、mcp、agent。别名 1 至 63 个小写字母、数字、下划线或短横线，以字母开头。权限精确匹配，无通配符。授权结果返回 active、app_id、agent_id、local_subject、gateway_scope、revision、binding_epoch、credential_id、auth_method。校验方必须主动提供 gateway_scope 并核对所有绑定字段。普通身份校验成功不能代替此检查。

## 验证

使用 JDK 21、Maven 3.9 和隔离的 PostgreSQL 实例。在 control-plane 下设置 IAM_TEST_JDBC 为有权创建临时 schema 的测试库 JDBC URL，执行 `mvn test`。未设置时跳过数据库集成用例。测试覆盖到期、续期、强制 DPoP、策略停用、权限精确匹配、撤销和 Keycloak 同步失败。前端使用 `npm install --package-lock=false && npm run build`，目标浏览器须支持 ES2022。

### 网关隔离引用与凭证撤权

在智能体页选择“凭隔离单申请”，粘贴网关提供的 Agent UUID/隔离记录号/工单号，独立核实目标、工单和跨应用影响后提交，由另一管理员审批。管理接口 POST /api/v1/admin/agents/{agent}/revoke-credentials 可选 JSON 请求体 {"reference":"<Agent UUID>/<隔离记录号>/<工单号>"}。保留原无请求体调用。引用格式错误或 Agent 不一致返回 400。

关联撤权前由 IAM 在线核验网关隔离记录，外部工单仍需独立核对。GATEWAY_REVOCATION_REFERENCE 和 CREDENTIALS_REVOKED 在同一本地事务内记录。另行检查 keycloak_sync 和 failed_clients。网关解除隔离不会恢复凭证。

### 配置网关核验和结果补传

部署前设置 IAM_HOLD_URL（HTTPS 网关地址加 /api/v1/security/iam/revocation）、IAM_HOLD_P12（专用客户端 PKCS12 路径）、IAM_HOLD_PASSWORD（密钥注入）、IAM_HOLD_CA（网关服务端 CA 路径）。网关为证书 SPIFFE URI 配置 iam_reporter=true、tenant_id、application_id 和独立 subject。每个 IAM 实例绑定一个网关租户。未配置时带引用撤权失败，不影响独立撤权。

gateway_receipt 为 PENDING 时，在智能体页选择“补传撤权结果”或 POST /api/v1/admin/agents/{agent}/revocation-receipt，提交相同的 reference。仅补传审计中已记录的同步结果，不重新撤权。OK 表示已送达，NONE 表示无引用。keycloak_sync 为 FAILED 时本地凭证已撤销，仍须处理外部停用故障。若本地撤权后尚无同步记录，先核查客户端状态和审计，不要直接重放撤权。
