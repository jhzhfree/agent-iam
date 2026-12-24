# V2.4 企业员工身份、应用单点登录与 Agent 委托

## 52. 企业身份平台与 Okta 能力对照

企业有三类主体。员工登录后使用业务应用并管理自己的授权。管理员维护目录、应用与防护范围。Agent 用独立工作负载凭证执行任务。员工登录状态不能替代 Agent 身份，管理员登记授权单也不能替代本人确认。

|参考能力|当前实现|边界与后续工作|
|---|---|---|
|统一人员目录|SCIM Users、Groups 子集，多级组织，员工域登录标识映射|每个控制面隔离部署，支持[AD 与 LDAP 人员同步](directory-connector.md)，HR 自动调度待接入|
|应用单点登录|Keycloak 员工域、OIDC 授权码与 PKCE、员工应用入口、按组分配和在线校验|业务系统须注册 OIDC 客户端，尚无通用 SAML 接入向导|
|多因素与自助服务|员工可进入 Keycloak 账户安全中心，IAM 支持批准时检查 acr|新域默认要求[TOTP](workforce-mfa.md)，已有域、WebAuthn 与联合登录须单独配置和验收|
|访问治理|组织调整独立复核、任务本人确认、撤销及离岗回收|V2.5 增加[逐人周期复核](workforce-policy.md)，待补职责分离策略及异常登录处置|
|审计与会话|员工域开启身份事件记录，IAM 记录绑定、应用访问、授权与撤销|尚无统一 SIEM 导出、设备风险引擎和跨业务系统强制注销|

本版以 Okta Workforce Identity 常见业务场景作为功能对照。身份协议由原生 Keycloak 承担。没有调用真实 Okta 租户接口，也没有验证与 Okta 的全部功能或管理 API 等价。

### 52.1 凭证边界

|身份域|客户端与受众|允许的操作|
|---|---|---|
|management|agentiam-console，受众 agentiam-control|platform-admin 管理目录、应用和委托申请|
|workforce|agentiam-portal，受众 agentiam-self|本人查询、批准、拒绝与撤销|
|workforce|业务客户端，受众 agentiam-app-access|仅查询令牌 azp 所指客户端的当前登录授权|
|agents|独立工作负载，受众为目标资源|按网关作用域、DPoP 及任务授权执行操作|

管理员在代理接入页查找目录人员，核对员工域用户的不可变 sub，再绑定到目录 UUID。唯一键为 issuer 与 sub，同名、同邮箱不会自动关联。POST /api/v1/admin/directory/{owner}/identity 使用当前人员版本，已有映射或版本冲突返回 409。GET 同一路径查看关联。DELETE 同一路径并传入 subject 查询参数，解除关联并撤销此人的全部任务委托。

```json
{"subject":"8b652584-31a4-4f13-ad62-e5d0a74d18a2","revision":1}
```

## 53. 员工应用分配与单点登录

### 53.1 示例场景

员工从 /me 登录门户，看到所在部门已分配的应用。点击人事系统后，浏览器打开该系统固定的 HTTPS 登录入口。业务系统发起自己的 OIDC 授权码流程，复用员工域会话并取得自己的令牌。门户不通过链接传递令牌。应用登录后及敏感操作前，业务后端均应校验员工当前访问权。

参考 deploy/workforce-client.example.json，将示例域名替换为受控业务地址，在 workforce 域配置独立客户端 hr-app，限定准确回调地址，启用授权码与 S256 PKCE，禁用隐式流和密码直授。配置访问令牌 audience mapper 增加 agentiam-app-access。不要向该客户端授予 agentiam-self。通过管理台员工应用区或 PUT /api/v1/admin/workforce/apps/hr-app 登记分配。revision 为 0 表示创建，更新须提交 GET /api/v1/admin/workforce/apps 读取的当前版本。配置入口只登记访问策略，Keycloak 客户端需单独维护。

```json
{"name":"人事工作台","login_url":"https://hr.example.org/login","directory_group_id":"22222222-2222-4222-8222-222222222222","enabled":true,"revision":0}
```

每个客户端对应一个目录组，含有效下级成员。后端验证令牌签名、签发者、受众和有效期后，将员工访问令牌通过 Authorization Bearer 传至 GET /api/v1/workforce/access/hr-app。只有 HTTP 200、active 为 true、client_id 与本地配置相符时才能放行。人员停用、未分配、令牌错误或服务不可用时停止访问。使用返回的 owner_id 关联业务账号，禁止让用户填写替代值。

隐藏入口无法阻止直接访问。业务系统必须执行在线授权判定。此功能不会自动清除应用自身的长会话。应用仍需限制会话寿命并在高风险操作前复查。目录组变化影响其关联的员工应用和 Agent 权限组，组织调整时由复核页分别显示受影响的员工应用和 Agent 权限组。改变员工应用分配会让旧组织变更申请失效。

## 54. 本人确认、授权强度与发布

### 54.1 代表用户执行

员工通过 Octop（AI-Tagent）准备任务。管理员按第 51 章完成范围登记与证据复核，核对授权单后发起委托申请。此时网关仍拒绝执行。员工在 /me 核对 Agent、应用、工具范围、执行号、授权单和到期时间，再批准或拒绝。门户 GET /api/v1/me 返回本人资料、应用与未过期委托。POST /api/v1/me/delegations/{id} 提交以下决定，false 表示拒绝或撤销。

```json
{"approve":true}
```

只有本人能批准自己的待确认任务。重复批准、他人代批、已撤销授权恢复均被拒绝。自主执行无须个人委托，仍须通过工作负载验证。员工同意只覆盖指定工具和任务，不替代具体业务参数审批或数据权限检查。撤销只影响后续验证，已经送达上游的请求需要单独对账。

CONSENT_ACR 设置为身份源已配置的认证等级字符串时，批准必须精确匹配令牌 acr。值为空时只检查有效员工令牌。撤销无需提升认证等级。生产应配置真实多因素流程并验证令牌声明，不能把默认登录视为通过 MFA。本版尚未实现审批时自动跳转二次认证。

### 54.2 迁移与验收

先停止旧控制面及委托派发，记录待处理任务，备份数据库。Flyway V8 新增登录映射和本人确认时间，并撤销历史未确认委托。V9 新增企业应用分配表。旧委托需使用新执行号重新申请，先核查原任务是否已产生副作用。不得恢复旧版绕过确认的控制面。

全新实验环境使用 deploy/init.py 生成三个域。已有环境不要覆盖密钥，应单独导入 workforce 域并配置回调、Web Origin、WORKFORCE_ISSUER、KC_INTERNAL 和前端构建变量 VITE_KEYCLOAK_URL。生产要求 HTTPS，门户地址为控制台同源 /me。默认不创建员工或设置通用密码。管理员需先在员工域创建用户并进行身份核对。

验收应覆盖跨域令牌拒绝、同名身份隔离、跨应用单点登录、部门调动、本人批准与撤销、离岗阻断、解除关联、证据时效和认证等级不足。审计按 WORKFORCE_LINKED、WORKFORCE_APP_UPDATED、WORKFORCE_ACCESS_GRANTED、WORKFORCE_ACCESS_DENIED、TASK_REQUESTED、TASK_CONSENTED、TASK_WITHDRAWN 和 TASK_REVOKED 查询。
