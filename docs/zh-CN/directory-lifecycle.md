# V2.0 人员目录与跨应用撤权

## 43. 从人员入职到跨应用撤权

### 43.1 业务边界

客服人员同时操作工单和知识库，夜间巡检也使用同一个 Agent。管理员将前两个应用绑定关联到该员工的目录 UUID，保留独立的巡检绑定。离岗时按 UUID 回收前两项。即使三个应用的本地账号同名，巡检仍可运行。共享服务账号应单独登记并指定运维负责人，避免关联到个人。

|场景|V1.9 控制点|V2.0 新增行为|
|---|---|---|
|调岗|单应用权限组限制可用范围|部门变化撤销旧权限，管理员按新岗位重新分配|
|离岗|逐绑定撤权，或撤销整个 Agent 的凭证|按人员关联跨应用停用，未关联的绑定不变|
|复职|检查绑定和组状态|先恢复人员，再逐项确认授权并重新签发凭证|

设计借鉴 Okta 的人员生命周期与应用分配分离方式。目录仅在一个 IAM 控制面内有效，外部 ID 和用户名在该控制面内唯一。独立租户应使用隔离的控制面。V2.0 只实现 SCIM Users 子集，未接入企业 Okta 或 HR 租户，V2.1 补充 Groups 子集，见第 45 章。V2.2 增加组织继承，自动推送和通用 SCIM 发现接口仍待实现。

### 43.2 建档和关联

以下路径以 /api/v1/admin 为前缀。管理域令牌须满足 agentiam-console 客户端和 platform-admin 角色校验。人员接口可用 application/scim+json。POST /scim/v2/Users 创建人员并返回 201、id 和 ETag。重复身份返回 409。

```json
{"schemas":["urn:ietf:params:scim:schemas:core:2.0:User"],"externalId":"hr-001","userName":"alice","active":true}
```

GET /scim/v2/Users 支持 startIndex 从 1 起、count 默认 50 且最多 100。filter 支持 externalId eq "hr-001" 精确匹配或 userName eq "alice" 忽略大小写匹配，传输时需 URL 编码。GET /scim/v2/Users/{id} 返回最新版本。

在管理台代理接入页选择应用，按外部 ID 查找人员，核对 Agent、本地账号和范围。界面仅展示 GET /bindings 返回的前 100 条中符合条件的记录，不能用空结果证明所有授权均已清理。PUT /directory/{id}/bindings/{agent}/{app} 采用 JSON，请从绑定读取分配版本，从人员 meta.version 提取版本数字。

```json
{"local_subject":"alice","assignment_revision":0,"user_revision":1}
```

首次关联要求绑定已启用且没有所有者，保留有效凭证并递增分配版本，旧审批需重新申请。已归属他人的绑定不可直接转移。人员已停用或版本冲突返回 412，绑定不匹配返回 409，管理员应重新读取并核对。

### 43.3 离岗与复职

PATCH /scim/v2/Users/{id} 必须携带最新 If-Match，例如 W/"1"。每次接受一项 replace，可修改 active 或企业扩展 department，详见第 57 章。版本缺失或过期返回 412。遇到乱序事件需先向人员系统确认最新任职状态，禁止直接覆盖。

```json
{"schemas":["urn:ietf:params:scim:api:messages:2.0:PatchOp"],"Operations":[{"op":"replace","path":"active","value":false}]}
```

IAM 在事务内锁定人员，停用关联绑定，更新 binding_epoch 和分配版本，禁用 API Key，撤销注册记录并写入 DIRECTORY_OFFBOARDED。提交后再逐个停用 Keycloak 客户端。在线校验拒绝旧凭证，已派发给上游的任务需要业务系统自行取消或补偿。

HTTP 200 仍需检查 X-Keycloak-Sync 和 X-Failed-Clients。若为 FAILED，记录 DIRECTORY_SYNC_FAILED，保持本地撤权，使用最新 ETag 重发停用操作，重试已撤销客户端且不重复轮换绑定。应在复职前完成故障核对。当前没有后台自动重试队列。

复职将 value 改为 true，仅恢复人员。管理员重新核对权限组、范围和有效期，通过同一关联接口对原人员逐项重新授权，再签发新密钥或重新注册 DPoP。其他应用继续停用，旧凭证保持失效。

## 44. 目录接入验收与发布

### 44.1 验收清单

|检查项|操作|通过条件|
|---|---|---|
|隔离|同一 Agent 的三个应用仅关联两个|离岗后两项拒绝，第三项仍可使用|
|事务|模拟审计写入失败|人员和凭证变更回滚，未调用 Keycloak|
|同步|模拟客户端停用失败后重试|本地先拒绝，重试成功且不重复写离岗事件|
|复职|重放过期版本，再按最新版本恢复|旧版本被拒绝，仅重新授权并注册的应用恢复调用|

### 44.2 灰度与回退

先部署识别 assignment_version 的 V1.9 Go 网关，再由 Flyway V4 新建 directory_user 和 binding.owner_id。历史绑定默认无所有者。排空旧 IAM 实例后再开放关联操作，避免旧逻辑绕过复职限制。先选测试人员和非关键应用，按清单验收，再比对 HR 名册与全部绑定，核查遗漏及共享账号。

若发现误关联，暂停目录写入和新授权，保留撤权结果及审计记录，人工复核后恢复。已有人员关联时不可直接切回忽略 owner_id 的旧控制面。生产接入前还需验证事件来源、乱序处理、跨系统对账、同步失败告警和业务端禁止绕过在线校验。
