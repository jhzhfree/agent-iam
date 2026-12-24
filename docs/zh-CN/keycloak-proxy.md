# Keycloak 26.8.2 与 Go 代理的端到端验证

## 版本与升级

新环境使用 deploy/init.py 生成临时测试域。该脚本不会覆盖现有 .env 或已导入的域。已有环境升级控制面前，请先备份并在测试域验证以下设置。Keycloak 启动时会跳过同名域，修改导入文件不会更新正在使用的配置。

1. 在 agents 域给 agentiam-provisioner 分配 basic 和 roles 默认客户端作用域，添加 kc-admin-api 可选客户端作用域。控制面获取服务令牌时显式请求 kc-admin-api。保持 Keycloak 的管理端受众校验开启。
2. 在 agents 域的 allowedProtocolMapperTypesForClientAdministrators 属性中允许 oidc-audience-mapper。保留已审批的其他类型。该属性影响此域的所有客户端管理员，建议使用独立域，核对 manage-clients 角色持有人。不要给自动注册服务授予 manage-realm。参考上游 [AdminRoot](https://github.com/keycloak/keycloak/blob/26.8.2/services/src/main/java/org/keycloak/services/resources/admin/AdminRoot.java) 和 [ProtocolMappersResource](https://github.com/keycloak/keycloak/blob/26.8.2/services/src/main/java/org/keycloak/services/resources/admin/ProtocolMappersResource.java)。
3. 更新控制面后新注册的客户端使用 basic 默认作用域和显式标注签名用途、算法的内嵌公钥。已有客户端不会自动更新。核对公钥、签名用途、主体和受众，优先重新注册并撤销旧客户端。已失败的注册应使用新邀请码。
4. 新建管理域为 operator 设置首次登录更新密码的必需动作。示例邮箱为不可投递的本地占位符，正式部署请配置实际管理员及恢复方式。

## 一键联调

需要两个同级代码目录 agent-iam 和 ai-governance-gateway。最低要求为 JDK 21、Maven 3.9、Go 1.27.3、Node 22.13、Python 3、Docker、Chromium、OpenSSL、curl。可通过 GATEWAY_DIR、CHROMIUM 指定网关仓库和浏览器可执行文件的绝对路径。请在隔离开发机运行，确保 8080、8081、18443 回环端口空闲。

在 agent-iam 根目录执行

```bash
(cd ../ai-governance-gateway/web && npm ci)
(cd control-plane && mvn package)
./tests/run-keycloak-proxy.sh
```

测试为临时测试域生成一次性口令、CA 和测试证书，不使用现有部署的凭证。管理登录走浏览器授权码和 PKCE，使用真实 Keycloak 客户端注册、private_key_jwt、DPoP、Spring 控制面、Redis、PostgreSQL 和 Go 安全服务。测试域使用 Keycloak 内置开发数据库。浏览器回调由 Playwright 接收，模型上游仅返回固定文本。脚本退出时清理本次创建的容器、进程和临时目录。

验收包括注册双密钥、验证令牌与公钥绑定、拒绝重复证明与错误方法、mTLS 代理调用、停用并恢复路由、批量撤销后拒绝旧令牌以及禁止重新发证。整个过程中只有两次请求可以到达模型模拟服务。

## TypeScript 调用

使用 sdk/typescript/src/proxy.ts 的 invokeProxy。第一个参数为已经注册的 AgentClient，第二个参数包含客户端证书、私钥和信任根的 Buffer。客户端身份的 resource 必须是注册的 HTTPS 代理地址，路径固定为 /api/v1/security/proxy。

```ts
const result = await invokeProxy(client, {cert, key, ca}, {
  execution_mode: 'autonomous', tool_id: 'chat', execution_id: crypto.randomUUID(), text: '总结公开资料'
})
if (result.decision === 'ALLOW') console.log(result.output)
```

APPROVAL 时保存原始调用，批准后使用相同执行号、原参数及 approval_id 再次调用。网络异常或执行结果不明时先核对业务结果。SDK 不跟随重定向、不自动重试。测试 CA 与管理口令不得用于生产。

## 工单审批与查单

实验绑定增加 proxy:mcp:ticket，独立于 proxy:llm:chat 授权。网关使用另一套 EAC 设备凭证签名。默认脚本模拟 EAC 的 HTTP 响应。要验证 EAC 自身的 DPoP、审批和持久化，请从同级 eac 工程按 docs/gateway-receipt.md 运行跨仓库测试。

应用先保存稳定执行号。首次调用返回 APPROVAL 后等待独立审批，通过后仅提交一次原请求及 approval_id。遇到回执丢失、超时或处理中，使用原执行号查询。

```ts
const result = await invokeProxy(client, tls, {
  execution_mode: 'autonomous', tool_id: 'ticket', execution_id: savedExecution, operation: 'status'
})
if (result.decision === 'RECEIPT' && result.business_status === 'SUCCESS') {
  await markCompleted(savedExecution, result.invocation_id)
}
```

SDK 只返回经过校验的回执字段。调用者需处理 RECEIPT 联合类型和 403、404、502、503 异常。撤权后查单也会被拒绝，请转授权人员核账。

## Octop 与审批台账联调

先准备同级 Octop 工程的 .venv、Node 24 和插件目录 plugins/governed-operations。设置 LAB_OCTOP 为该可信工程的绝对路径，再执行 tests/run-keycloak-proxy.sh。也可以从 EAC 的 TestLostReceiptRecovery 同时设置 LAB_OCTOP 与 EAC_IAM_LAB，验证真实 EAC 运行时。测试将运行指定路径中的代码，使用临时身份及自签证书，请在隔离环境运行。

实验在三个独立 Python 进程中注入相同的 LangGraph 运行上下文。插件分别申请、兑换、查询，TypeScript SDK 每次从加密身份文件加载密钥。最后用 Chromium 审批员证书检查台账的成功行以及未完结、成功筛选。仅实验浏览器信任临时自签服务，SDK 使用测试 CA 验证网关。该测试未启动完整 Octop 对话界面或真实 LLM。

## AKB 正文访问联测

在上述 LAB_OCTOP 实验基础上，可通过 LAB_AKB_DIR 指向权限为 0700 的临时目录。仅用于回环测试，网关连接 https://127.0.0.1:18446/api/knowledge/agent/passages。部署测试 AKB，准备以下文件，禁止提交到仓库。

- local.pem 为 AKB HTTPS 服务的测试信任证书，包含 127.0.0.1 地址。
- user 为登录的 AKB 用户编码，session 为临时登录令牌，shared 为与 AKB_GATEWAY_KEY 一致的随机密钥。

在知识库 1 内准备关键词 procedure 仅可命中一个授权片段 safe-unit 的数据，并增加同词但无权访问的片段。另准备 trapcase 命中的提示注入测试文本和 maskedcase 命中的模拟口令文本。测试使用专用试验数据，避免导入真实业务资料。

tests/run-keycloak-proxy.sh 会单独授予并关闭 proxy:mcp:passages 策略。它通过 Octop 调用网关，断言仅返回授权片段，危险结果被拦截，关闭权限后不能再检索。浏览器还会检查审批员的审计原因筛选。未设置 LAB_AKB_DIR 时保持原测试流程。

联测刻意在关闭知识检索权限后继续提交工单，验证同一 Agent 的两个授权可以独立管理。默认使用本地工单模拟接口。若需要同时验证真实 EAC 运行时，在 EAC 目录按 docs/gateway-receipt.md 准备 PostgreSQL 和 Redis，再运行以下命令。LAB_AKB_DIR 需要在调用前设定并导出。

```sh
LAB_OCTOP="$(cd ../Octop && pwd)" EAC_IAM_LAB="$(cd ../agent-iam && pwd)" \
  go test -race -timeout 240s -count=1 -v -run '^TestLostReceiptRecovery$' ./internal/pilot
```

### Agent 委派与路由停用

使用 LAB_OCTOP 指定 Octop 仓库运行 tests/run-keycloak-proxy.sh 时，联调还会为测试 Agent 分配 proxy:agent:research，并要求 DPoP。注册表 caller_agent_id 使用本次创建的 Agent ID。浏览器以管理员证书停用和恢复研究助手，验证停用时拒绝调用、恢复后旧审批仍失效、重新申请后研究和复核两个目标各收到一次 message/send。两跳使用独立服务凭证，复核端只收到上一跳的结果。联调读取网关的 chain-registry 和 chain-proxy-policy 示例，IAM 授权范围覆盖整条路由。Keycloak 和 IAM 使用本地实例，研究助手、复核助手与模型使用回环测试服务。生产中将 route_admin 限定给负责应急处置的审批人。

### 双人策略发布

启用 LAB_OCTOP 后，浏览器用 reviewer 和 publisher 两个临时证书分别提交、发布与回滚 chat 文本上限，校验自审按钮禁用、超限请求不触发模拟模型、恢复后可调用，并展开两跳交接审计。两个身份由本地测试映射授予管理权限。生产环境须使用不同人员的独立身份。

### 输入上限预评估

联调使用两次合成模型请求验证历史样本。提交人与发布人分别在控制台模拟 5 字节上限，均应看到两条超限样本。模拟期间模型调用次数保持不变。正式发布、拦截与回滚后，核对最近两条发布历史和 UTC 七日合计一次输入超限。

### 文本规则验证

联调依赖网关迁移 006。提交人同时设置字节上限、禁用词、注入短语和输入邮箱开关，另一名管理员检查草稿后发布。确认禁用词和注入短语均不触发模拟模型，正常输入命中返回禁用词时已调用模型但不交付文本。复核回滚后正常调用恢复。身份与路由范围仍由 IAM 独立校验。

### 应用权限组

先构建 control-plane 和 console-web。设置 LAB_GROUP_UI=1 与 LAB_OCTOP 后运行 tests/run-keycloak-proxy.sh，测试会在 localhost:5173 启动临时管理台，使用本地管理域登录并创建和分配权限组。随后验证范围收窄、停用、恢复、旧审批失效和原身份查单。详情见[应用权限组](application-groups.md)。

Flyway V4 增加[人员目录](directory-lifecycle.md)。浏览器测试同时关联人员，随后通过管理接口验证离岗撤权、过期版本拒绝、复职与重新注册。
