# V3.7 企业 AI 资产核对与批量纳管

## 79. 业务资产与在线路由核对

### 79.1 确定核对范围

每个任务对应一组应用、Agent 和工作负载证书。管理员先确认这三者在目标环境中的对应关系。证书限定网关可见路由，目录响应不包含 IAM 主体证明。连接器通过 HTTPS 读取 IAM 清单，通过双向 TLS 读取网关目录，两次读取有时间差。每次执行重新读取各数据源，可由企业调度器定期运行。

|数据源|输入|核对方法|
|---|---|---|
|Go 网关|GET /api/v1/security/proxy/routes|核对可见作用域、执行模式和路由指纹|
|Agent IAM|GET /api/v1/admin/applications/{app}/coverage|按 Agent 过滤应保护项，保留独立复核结论|
|业务 API|OpenAPI 3 JSON 的 paths|优先用 operationId，缺失时用大写方法、空格和路径。预先展开路径引用|
|MCP|tools/list 的 JSON 响应|先合并所有分页，按工具名映射|
|Octop（AI-Tagent）|OPS_BUSINESS_ROUTES 或同结构 JSON 文件|读取 governed-operations 插件的别名和模式，仅映射同名 API 或 MCP 工具|

### 79.2 配置与预览

示例使用一个订单入口和一个检索工具。将示例中的标识、域名和文件替换为实际值。映射表中的外部键必须存在，重复名称应先在来源系统消歧。配置、证书、令牌和报告仅限运维账户读取，路径相对于运行目录。来自业务文件的 URL 不会被访问。

```json
{"iam":"https://iam.example.org","token_file":"/run/secrets/admin-token","jobs":[{"app":"28f190d8-1b8d-40a0-b076-d21809e1bf7e","agent":"fa403159-4dd5-4922-ab54-836777ddbe41","gateway":"https://gateway.example.org","cert":"client.pem","key":"client.key","openapi":["orders.json"],"mcp":["tools.json"],"octop":"@env","map":{"api:listOrders":"proxy:api:orders","octop:orders":"proxy:api:orders","mcp:search":"proxy:mcp:search"}}]}
```

在 agent-iam 根目录执行 python3 connectors/asset_sync.py inventory.json > current.json。使用受控配置和短期管理令牌，私有 CA 可分别通过顶层 iam_ca 和任务内 ca 指定。只配置可信 HTTPS 根地址。未启用的外部来源可省略。当前支持插件配置同步，尚未读取 Octop 全部智能体、工作流图或运行历史。

## 80. 批量纳管、告警与整改跟踪

### 80.1 告警口径

|差异|含义|业务处置|
|---|---|---|
|unmapped|外部操作没有明确映射|确认归属和路由后补充 map|
|UNMANAGED|缺少应保护清单项|确认是否需要纳管，核对已有登记|
|NOT_VISIBLE|当前证书看不到目标路由|核对证书、路由发布和调用范围|
|LIVE_HASH、LIVE_MODE|在线路由与清单不符|检查变更单，防止沿用旧基线|
|OCTOP_MODE|插件模式与网关不符|核对自主执行或代表用户执行的业务约定|
|其他复核结果|沿用第 78 章结论|按登记、复核和到期流程处置|

跨任务汇总时，required 为已配置工作负载的清单项数，verified 为其中证据有效数，aligned 为无差异的作用域数。gaps 统计有差异的作用域数加未映射来源数。退出码 2 表示发现差异，1 表示采集或写入失败，0 表示本次未发现差异。空目录也可能返回 0，调度器应另行核对预期资产数量。未配置的工作负载、未导出的业务资产和直连流量不在统计范围内。

### 80.2 从预览到复查

业务方审批后，在对应任务下增加 approved 对象。键为完整 scope，值包含预览中的 execution_mode、route_hash 和审批单号 reference。执行 python3 connectors/asset_sync.py inventory.json --apply。仅允许唯一差异为 UNMANAGED 的可见路由。提交前核对全部审批项，逐条以 revision 为 0 新建，禁止覆盖已有项。审批单号由运维提供，连接器不验证外部工单状态。

写入可能立即阻断缺少有效登记的业务。按第 77 章安排变更窗口，完成独立复核。批量写入不跨请求回滚，失败后重读清单，移除已成功项再重试。输出反映写入前快照，created_after_snapshot 记录本轮新建数。

将上次成功采集的报告路径填入顶层 previous，另选输出文件重新预览。相同工作负载集合下 changes 按应用与 Agent 列出新增和消失的差异。差异消失也可能源于资产被移除，须联合业务回执和直连拒绝记录确认整改。报告和告警投递由外部调度系统留存与处理。
