# V3.1 企业目录人员同步

## 67. AD 与 LDAP 人员接入

### 67.1 数据来源和身份映射

连接器在企业内网以只读账号访问 LDAPS 636，通过 HTTPS 调用 Agent IAM 的 SCIM Users 管理接口。每次读取整个配置范围，每页 250 人，先比对再按差异写入。不会向 IAM 传送员工密码。员工登录仍需配置 Keycloak 和本人身份关联。目录同步不代替 Agent 执行时的在线验证。

|目录|稳定标识和登录名|状态与部门|
|---|---|---|
|Active Directory|objectGUID 按小端字节序转换为 UUID，sAMAccountName 作为登录名|userAccountControl 的禁用位决定停用，department 作为部门|
|通用 LDAP|inetOrgPerson 的 entryUUID 与 uid|active_attribute 指定明确返回 TRUE 或 FALSE 的属性，ou 作为部门|

externalId 由永久来源代号、冒号和 UUID 组成。每个目录使用唯一且固定的 source。不同来源同名、现有登录名变更和停用后重新启用均列为 conflict，须人工核对。已有 HR 用户不会被同名接管。目录缺少既有部门时不清空 IAM 部门。新用户可不带部门。明确停用优先于改名及部门变化。

AD 仅识别账号禁用位，临时锁定、密码过期、账户到期和记录消失不会触发自动停用。人员离开查询范围前应先在源目录显式停用并完成同步，紧急情况直接通过 IAM 处置。

### 67.2 运行与对账

从 agent-iam 根目录执行 python3 -m venv .venv，然后执行 .venv/bin/python -m pip install -r connectors/requirements.txt。复制 connectors/ad.example.json 或 connectors/ldap.example.json 至受控配置目录，替换域名、查询范围、只读绑定账号和可信 CA 路径。未指定 CA 时使用系统信任库。通用 LDAP 示例的 accountEnabled 为示意字段，必须按企业实际 schema 设置。目录需支持分页且只返回所选范围的人员，遇到转介将停止。

由受控进程注入 LDAP_BIND_PASSWORD 和短期 IAM_ADMIN_TOKEN。当前使用管理域控制台的管理员令牌，须满足平台管理角色和受众约束。禁止将令牌或密码写入配置、命令行参数、日志或代码仓库。建议小范围试点，按令牌有效期分批。推荐使用第 71 章的独立服务账号。

执行 .venv/bin/python connectors/directory_sync.py /etc/iam/east.json 预览。检查 counts、changes 中的来源标识和动作。确认后追加 --apply --limit 20 执行。默认上限为 20 条写入，超限整批拒绝。执行时重新读取目录，预览不会冻结上游数据。每次运行只处理一个来源，不应并发执行同一来源的同步。

## 68. 撤权联动及异常处置

### 68.1 操作范围

|比对结果|控制面动作|核查重点|
|---|---|---|
|create|按源状态新增目录人员|新员工仍需关联登录身份和分配权限|
|disable|优先提交 active=false|核查旧绑定、密钥、任务委托与外部停用队列|
|transfer|替换企业扩展 department|部门更名同样触发原权限回收，按新岗位重新分配|
|unchanged 或 conflict|不写该行|冲突需人工核实，其他合格记录仍可写入|

PATCH 携带 IAM 当前 meta.version 作为 If-Match。版本冲突、HTTP 异常或外部停用失败会停止后续写入。已提交动作不会全批回滚。先查看身份事件与待办，再重新运行预览。外部 Keycloak 停用失败时，本地撤权可能已提交，按第 61 章处理。返回码 0 表示完成且无冲突，2 表示结果含待核对人员或命令参数错误，1 表示运行失败。

### 68.2 验收和边界

运行 .venv/bin/python connectors/test_directory_sync.py 验证模拟 LDAP 分页、AD 标识转换、缺少部门时的停用、同名冲突、空快照和写入上限。隔离联调 tests/run-keycloak-proxy.sh 将合成 AD 属性送入真实 IAM SCIM 接口，核查新增、重复同步、转岗、停用及重新启用拦截。实验回环 HTTP 仅用于隔离测试，连接器命令要求 HTTPS。

生产接入需独立验证企业 LDAPS 证书链、账号权限、分页完整性、实际字段及源数据时效。用户组同步见第 69 章。定时任务见第 72 章。当前尚无目录变更游标或缺失人员清单。同步结果包含标识符，应按人员数据限制留存和访问。
