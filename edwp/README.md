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
