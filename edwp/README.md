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
