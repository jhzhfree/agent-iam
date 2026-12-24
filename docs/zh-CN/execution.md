# 任务执行与防护范围管理

Octop 与 AI-Tagent 是同一平台。所有受管工作流请求必须显式提交 execution_mode、execution_id 和 tool_id。SDK 接入示例见 [Keycloak 代理](keycloak-proxy.md)。部署需 Flyway V9。管理接口以下均以 /api/v1/admin/execution 为前缀，只允许管理域 agentiam-console 客户端的 platform-admin 操作。

## 登记与独立复核

1. 经目标工作负载 mTLS 访问网关 GET /api/v1/security/proxy/routes。核对 scope、execution_mode、route_hash、resource、action、version，查验网关实际端点与密钥隔离情况。
2. 在管理台代理接入页按应用登记，或 POST /scopes。下例指纹仅示意，实际必须使用工作负载查到的值。相同 Agent、应用、范围再次登记会替换原记录，清除其任务委托并立即暂停访问。
3. 另一名管理员从 GET /scopes?app_id={app} 查询记录并对照受控测试、直连拒绝和策略阻断的证据，再调用 POST /scopes/{id}/attest。登记人不能自批。有效期 1 至 720 小时。PENDING、EXPIRED 均拒绝调用。ATTESTED 表示证据经人工确认，实际请求指纹还须匹配。

```json
{"agent_id":"11111111-1111-1111-1111-111111111111","app_id":"22222222-2222-2222-2222-222222222222","scope":"proxy:api:orders","execution_mode":"on_behalf_of","route_hash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
```

```json
{"proxy_allowed":true,"direct_denied":true,"policy_blocked":true,"hours":24,"evidence":"SEC-TEST-723"}
```

## 任务委托

代表用户执行时，可填写 workforce_client_id 关联员工应用。复核人需检查该关联与业务工具一致，参见[人员变动与应用联动撤权](lifecycle-access.md)。

autonomous 只使用 Agent 工作负载授权。on_behalf_of 额外要求已关联的有效人员。管理员核对外部用户授权单及受托任务后，向 POST /scopes/{id}/delegations 发送以下内容。owner_id 来自已关联目录记录，不能使用模型提交的用户名。授权限时 1 至 60 分钟，不超过防护证据期限。同一登记和执行号只能签发一次。撤销使用 DELETE /delegations/{delegation_id}。

```json
{"owner_id":"33333333-3333-3333-3333-333333333333","execution_id":"order-task-007","mandate":"REQUEST-728","minutes":10}
```

管理员核验外部授权单的责任没有自动转移给 IAM。管理员创建申请后，员工必须在[员工门户](workforce.md)亲自批准。外部工单真实性仍须单独核实。执行号和证据引用只使用英文字母、数字、点、下划线、冒号或短横线，长度 1 到 128，避免填写敏感数据。

## 生产边界

登记、复核、委托、撤销分别记录 SCOPE_REGISTERED、SCOPE_ATTESTED、TASK_REQUESTED、TASK_CONSENTED、TASK_WITHDRAWN、TASK_REVOKED。保护范围要求 DPoP，每次校验都要检查权限组、应用、有效期及已登记的指纹。API 和代表用户模式必须登记。未经登记的其他自主工具不计入已复核范围。旧的网关和客户端无法满足新协议，升级前先暂停工作流并完成历史任务对账。
