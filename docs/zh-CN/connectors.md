# V5.5 业务连接器与权限映射

## 111. 从业务接口目录到受管工具

### 111.1 导入与复核

在“业务接入”选择应用与智能体的有效绑定，进入工具边界步骤。先选择已授权的 API 或 MCP 权限，再选择本地 JSON 文件。界面列出可映射操作和跳过数量。选择工具后，手工输入经批准的 HTTPS 基础地址或 MCP 完整地址。浏览器不读取外部引用、不访问文档内的服务器地址，也不提交原始文件。

![MCP 工具目录更新与权限映射（合成数据）](connectors.png)

同一权限下连续导入同类目录，界面对比可映射操作的名称、固定路径和参数枚举，显示新增、变更和移除。结果仅保留在当前页面。变化提示不等于完整的协议兼容性检查，需由负责人确认接口语义、上游权限与实际资源范围。删除工具不会自动撤销既有授权。

### 111.2 约束和认证

|输入|可映射范围|接入前核查|
|---|---|---|
|OpenAPI 3.0 或 3.1 JSON|固定 POST 路径、operationId、内联 application/json 对象，无路径级或操作级参数|若声明安全方案，须包含单独的 HTTP Bearer 选项。适配器须以 HTTP 200 返回仅含非空 output 文本的对象|
|MCP tools/list JSON|完整目录，工具名与内联 inputSchema，可读取 JSON-RPC result 包装|运行网关须能直接发送 tools/call 并收到对应请求 ID 的纯文本 JSON 结果。要求持续会话的服务需另配适配器|
|参数与权限|最多 1 MiB、500 个可映射操作；只允许空对象或必填字符串枚举|跳过自由文本、可选字段、复杂结构和常见凭证字段。禁止在枚举、路径及工具名中放置密钥或业务敏感值|

例如将订单查询映射到 proxy:api:orders，网关从 SEC_UPSTREAM_orders 读取独立 Bearer 凭证。界面只显示变量名。MCP 采集凭证、网关运行凭证和用户委托应分别管理。文件不能授予新权限。填入草稿后重新选择读、写或删除动作及自主或代表用户模式，核对资源、版本和敏感标记。修改来源或地址后须重新填入。导出前 IAM 再次核验绑定和授权。

### 111.3 从工具服务采集目录

在受控运维环境为目标服务提供短期只读 MCP_CATALOG_TOKEN。运行 python3 scripts/mcp_catalog.py https://erp.example.org/mcp --ca /run/ca.pem > catalog.json。使用系统信任根时省略 --ca。仅允许已确认的 HTTPS 地址。命令按 MCP 2025-06-18 初始化会话，读取最多 20 页 tools/list，拒绝重定向、重复工具名和循环游标，不调用工具。仅支持 JSON 响应。输出只保留名称和输入模式，仍需核查模式内的描述与示例。

### 111.4 验收与发布

网关仓库 deploy/security 目录提供 catalog-openapi.example.json 和 catalog-mcp.example.json。分别选择 proxy:api:orders 与 proxy:mcp:search，使用 https://erp.example.org/agent 和 https://erp.example.org/mcp 预览。示例域名仅用于生成配置。运行第 105 章的 Go 注册工具验证清单。IAM 仓库可运行 node --experimental-strip-types tests/connectors.mjs 和 node --experimental-strip-types tests/catalog-bundle.mjs 验证映射及跨仓库输出。

在隔离环境确认上游拒绝错误凭证、越权用户和非法枚举。验证代理输出格式、审批与业务回执。写入操作使用测试数据并准备补偿。完成强制清单登记、证据复核和网关发布后，再从统一资产中心复查。目录采集与草稿导入均不直接部署或执行操作。
