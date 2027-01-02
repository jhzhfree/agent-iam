# EDWP 0.1 运行身份服务

独立的单机试点进程，由相邻 Octop/deploy/edwp-v01/start.py 启动，监听 127.0.0.1:18702。使用同目录 fixture.py 生成的租户、主体、资源、工作负载和委托人策略。策略文件每次请求重新读取；只允许受信操作员维护。更换密钥或停用主体后既有令牌不能通过重新验证。

- POST /v1/qualify 核对岗位资源和可用工作负载。/v1/issue 仅接受控制面服务凭据，签发最长 120 秒且不超过租约的运行令牌。
- POST /v1/verify 供连接器验证，/v1/confirm 供控制面提交时验证。验证签发者、受众、运行 ID、主体、上下文摘要、期限和实时权限，回查控制面的当前租约及员工状态。控制面不可用时禁止放行。
- 自主执行禁止带委托信息。代表用户执行要求指派人明确同意，任务 ID 作为本次只读委托引用，并检查独立的委托人白名单。

这里的短期服务令牌与 Java 企业目录、外部 OIDC 和生产密钥管理系统尚未联邦。试点只允许隔离主机回环访问，勿将配置、令牌或签发服务暴露到外网。

## 固定 HTTPS 查询授权

与 Octop V8 控制面和 EAC 只读代理一起升级。在 iam.json 的 tenants → 租户 UUID → 员工主体 UUID 下保留 active、workers、delegates、resources，另增 http_routes。例中资源 TICKETS 也必须出现在 resources 中。

```json
{"http_routes":{"TICKETS":{"registry":"00000000-0000-4000-8000-000000000001","operation":"listTickets","path":"/tickets"}}}
```

三个字段必须与控制面登记版本和 EAC 映射完全一致。授权按主体、资源与固定操作生效。令牌受众为 urn:edwp:http.read，绑定完整运行上下文。缺少映射时不授予 HTTP 查询。撤销可将主体 active 设为 false。原仓库资源继续使用 urn:edwp:repository.read，勿为同一资源同时配置两种用途。

### V9 查询参数

在 http_routes 的对应路由对象中可增加 `"query":{"status":["open","closed"]}`。与控制面和 EAC 的映射保持一致，包括枚举顺序。签发、验证和成果确认均检查请求键集合与枚举值，令牌绑定包含实际选择的完整上下文。已有无参数映射无需修改。

### V11 独立归档授权

默认关闭。iam.json 顶层配置独立高熵 archive_signing（至少 32 字符，与原签发、验证和签名密钥分离）。在对应租户主体配置中，保留 active、resources 等原授权，额外配置以下规则。route 须与 Octop archives.json 完全相同，两个名单使用真人身份 UUID。

```json
{"archives":{"TICKETS":{
  "route":{"registry":"registry-uuid","origin":"https://archive.example.org","submit":"/archive","lookup":"/archive/status"},
  "operators":["operator-uuid"],"reviewers":["reviewer-uuid"]
}}}
```

控制面在审批后通过 /v1/archivegrant 签发 30 秒令牌，EAC 通过 /v1/archiveverify 再查策略及绑定。归档和查证使用不同受众，令牌绑定申请、运行、成果摘要、路由及审批双方。IAM 信任控制面提供的审批记录，须保护签发服务凭证。移除规则或停用主体也会阻断后续结果查证，变更前请核对未结申请。

### V14 归档授权

每个启用归档的资源在 reviewers 中配置至少两位不同审核人。probearchive 与 sendarchive 均要求 first_reviewer 和 reviewer 同时在名单内，且两人与 creator 的 UUID 互不相同。签发和验证均检查当前授权，探测令牌不能用于发送。checkarchive 保留终审人只读查证，兼容历史单人批准的已发送申请。配套升级 EAC 与 Octop V14。

### V16 · Keycloak 企业工作台登录

EDWP 试点通过 Keycloak 授权码、S256 PKCE 和在线令牌内省解析账号。只允许 Core 使用 issue 服务凭证调用 portalstart、portalexchange 和 portalidentity。Keycloak 客户端使用独立的机密客户端密钥，开启标准流程，要求 PKCE S256，关闭密码和隐式流程，精确登记门户回调地址。不要用通配回调地址。

在受保护的 iam.json 中增加 portal 对象，例如下方结构。替换示例域名、密钥、主体及 UUID。issuer 使用完整 realm URL，subject 键必须为该 realm 的稳定 sub，不按邮箱或显示名关联。

```json
{
  "issuer": "https://login.example.org/realms/corp",
  "callback": "https://work.example.org/sso/callback",
  "client": "edwp",
  "secret": "<由部署环境注入>",
  "subjects": {
    "<Keycloak sub>": {
      "tenant": "<EDWP 租户 UUID>",
      "id": "<该员工唯一的 EDWP 用户 UUID>",
      "role": "operator",
      "group": "/finance/operators",
      "active": true
    }
  }
}
```

配置 Audience 和 Group Membership 映射器，确保内省返回 client 对应的 aud、azp、完整路径数组 groups、iss、sub、exp、typ=Bearer 及 active。每个账号绑定一个租户和一个角色，只支持 operator、reviewer。保留既有审批人的 UUID，禁止同一人员以多个主体参与双人审批。仅本地模拟允许 127.0.0.1 HTTP。生产接入前检查网络与 TLS 信任链，禁止将密钥写入仓库。

停用时将对应映射 active 设置为 false 并原子替换配置，或在 Keycloak 撤销会话并确认内省 inactive。组变更可能需重新签发令牌才能生效。门户逐请求内省，身份漂移或验证失败会注销本地会话。未使用 refresh token。门户退出不终止其他应用的 Keycloak 会话。

### V17 · 租户组授权、有效期和应用目录

下面的配置片段合并到 V16 的 portal 对象中。替换租户与用户标识并保留原有客户端配置。只在独立 HTTPS 主机上部署受信任的目标应用，使用固定首页地址，不配置跳转服务或带参数的地址。

```json
{
  "subjects": {
    "<sub>": {"tenant":"<tenant-uuid>","id":"<actor-uuid>","active":true,"assignment":"ops"}
  },
  "assignments": {
    "<tenant-uuid>": {
      "ops":{"active":true,"group":"/finance/operators","role":"operator"}
    }
  },
  "applications": {
    "<tenant-uuid>": {
      "akb":{"active":true,"url":"https://kb.example.org/workspace","grants":{"/finance/operators":["operator"]}},
      "gateway":{"active":true,"url":"https://gateway.example.org/","grants":{"/finance/reviewers":["reviewer"]}}
    }
  }
}
```

主体选择 assignment 或直接配置 group 和 role，两种方式互斥。每个主体仍需显式登记，在线内省返回的组路径须精确匹配。用户可选 valid_from、valid_until（Unix 秒，开始含，结束不含）。停用主体或组授权时将对应 active 设为 false。每次请求重新检查策略。角色、组、租户或获准应用发生变化时原会话失效，需重新登录。已签发令牌内组信息的更新仍取决于 Keycloak。

目录支持 iam、akb、eac、gateway。未明确授权时默认不展示。入口权限只控制门户导航，不能替代目标应用授权。配置修改需经过管理员复核并原子替换。错误的已授权 URL 会导致该账号身份校验失败。回滚时恢复上一份受保护的策略文件。

### V18 · 租户身份管理

这是单机 EDWP 试点功能，默认关闭。先升级 Agent-IAM 与 Octop。使用 IAM 服务账号在 iam.json 所在的私有目录初始化 SQLite 文件，目录和文件应分别仅服务账号可访问和读写。以下命令从 agent-iam 根目录执行，LAB 指向配置目录。

```sh
umask 077
sqlite3 "$LAB/portal-controls.db" < edwp/portal-controls.sql
```

在 iam.json 的 portal 中设置 controls 为布尔值 true。对指定的 subjects 条目单独设置 directory_admin 为布尔值 true。运营与审核角色均不会默认取得管理权。管理员的授权变更须走配置复核流程。每个租户内账号 UUID 必须唯一且不得复用。门户按 UUID 展示账号，不返回身份源主体标识、业务令牌和应用 URL。

- 管理员可暂停、恢复同租户非管理员的门户访问和已分配应用的入口。恢复只解除相应限制。账号或组策略停用、有效期、Keycloak 组声明和基础应用授权仍然生效。门户暂停不会关闭 Keycloak 账号、已打开的外部应用会话或已授权的自主任务。
- 每次操作在一个事务中验证账号版本并追加变更记录，身份校验按每个范围的最近记录判断。变更会使目标的旧门户会话在下次校验时失效。变更原因仅限管理用途，勿填凭证和敏感数据。控制台显示本租户最近 30 条变更，账本保留历史。
- 启用后若账本缺失或不可读，IAM 会拒绝门户身份校验。请保留 controls 和管理员配置，停机备份、恢复同一版本的策略与 SQLite 数据，重启 Core 清空会话。删除或关闭 controls 会绕开账本中的暂停记录，回滚前须将仍有效的限制纳入基础策略。多实例生产部署尚需共享存储和独立审计留存。

### V19 · 临时应用入口申请

先停止试点并备份 V18 SQLite 账本。在 IAM 目录重新执行 V18 的 portal-controls.sql 初始化命令，保留原有记录并新增 portal_requests 表。配套升级 Core、门户和身份服务后，在 portal 下同时启用 controls 和 requests（布尔值 true）。默认未开启。请先确认本租户有独立的 directory_admin 账号。

在具体租户的应用配置中新增 requestable，使用与 grants 相同的精确组路径和角色格式。例如以下配置允许审核员申请临时入口，运营人员继续使用常驻入口。

```json
{
  "active": true,
  "url": "https://kb.example.org/workspace",
  "grants": {"/ops":["operator"]},
  "requestable": {"/audit":["reviewer"]}
}
```

- 仅普通企业账号可提交。不能申请已常驻授权或被暂停的入口。同一账号同一应用仅允许一条待审或已批准记录。审批前校验申请主体、目标地址、租户、组、角色、账号有效期及访问变更版本。
- 申请等待 24 小时，获批后按申请时长开放 1、4 或 24 小时。授权检查直接比较服务端时间，列表查询时同步过期状态。时间以 Unix 秒计。
- 申请人可撤销待审项。同租户身份管理员可批准或退回他人申请。获批后申请人或管理员可提前收回。变更记录存放在 SQLite，列表显示待审、已批准及最近 30 条结束记录。
- 启用 requests 时，V18 控制台中的账号或应用访问变更会在同一事务中收回该账号的待审和已批准记录，恢复账号后须重新申请。永久移除授权前请收回仍有效的批准记录，避免策略恢复后重新生效。
- 本能力不向 Keycloak 写入角色，不同步目标应用账号，也不会终止已打开的外部会话。目标系统应独立执行认证、鉴权及撤权。

### V20 · 组织与角色权限矩阵

沿用 V18 的管理员限制及 V19 数据库结构。目录按账号返回授权来源 assignment、允许申请的入口 eligible 和权限快照 permissions。仅展示本租户已登记的账号及其应用标识，不返回应用 URL、Keycloak sub、令牌或审批理由。

常驻授权标记 BASE，可申请标记 ELIGIBLE。有效期内的申请按 PENDING、APPROVED 展示并附截止时间。策略与申请绑定不匹配时显示 STALE。账号或应用受限时显示 BLOCKED。无记录表示未分配。快照依据门户策略和账本生成，实际登录仍须通过 Keycloak 组和令牌校验。

管理员可对可申请入口执行暂停与恢复。暂停后禁止新申请。与 V18 其他控制操作一致，V19 开启时变更将收回该账号全部待审及已批准临时申请。恢复只恢复申请资格。组和角色绑定继续由受控配置管理。
