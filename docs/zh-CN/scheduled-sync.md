# V3.3 目录同步服务账号与定时任务

## 71. 按来源隔离的机器身份

### 71.1 服务账号登记

为每个受信目录分配唯一 source。新实验环境可运行 DIRECTORY_SYNC_SOURCE=east python3 deploy/init.py，生成 management 域的机密客户端 agentiam-sync-east 和私有 .env 中的 IAM_SYNC_SECRET。不设置来源时不会创建该客户端。不要覆盖已初始化的域。

已有环境在 Keycloak 的 management 域为每个来源创建独立机密客户端，仅启用服务账号和客户端凭证流程，关闭浏览器、隐式、密码流程与全范围授权，保留 basic 范围以签发 sub。不要赋予 platform-admin。使用 audience mapper 签发受众 agentiam-sync，使用硬编码字符串声明 directory_source 固定为 east，均写入访问令牌。控制面核对签发者、签名、令牌类型、有效期、受众、主体及 azp 与来源的对应关系。不得将来源声明交给用户自行编辑。

|机器接口|允许的动作|权限边界|
|---|---|---|
|Users|外部标识精确查询、新增、转岗、停用|不能列举全员或重新启用，跨来源同名查询仅返回是否占用|
|Groups|精确查询、建立组、替换直属成员|仅限同一来源，成员需携带人员版本，既有组不能混入其他来源人员|
|管理接口|无|不能读取完整审计、签发 Agent 凭证、审批或修改策略|

机器接口前缀为 /api/v1/sync/scim/v2。人员标识格式为来源代号加冒号和小写 UUID，组标识在中间增加 group 段。来源前缀是授权边界，启用前应盘点历史标识并确认该来源可管理其全部人员及组。客户端本地的组名单和变更预算不构成服务端逐组授权。凭证泄露时应禁用客户端并轮换密钥，已签发令牌可能持续有效至到期。

### 71.2 手动执行与凭证轮换

在第 67 章配置中增加以下字段。source 必须与客户端一致，token_ca 可省略以使用系统信任库。管理员旧模式仅供兼容。配置 token_url 后使用 IAM_SYNC_SECRET，令牌获取失败会停止，不回退到管理员身份。服务令牌在进程内缓存，提前 30 秒重新获取。

```json
{"source":"east","token_url":"https://id.example.org/realms/management/protocol/openid-connect/token","token_ca":"/etc/agentiam/id-ca.pem","scheduled_apply":false,"scheduled_limit":20}
```

## 72. 定时同步与运行记录

### 72.1 部署和试运行

使用支持 DynamicUser 和 LoadCredential 的 Linux systemd 主机。在 /opt/agentiam 下放置 connectors 目录和安装了 requirements.txt 的 .venv。程序及依赖由管理员维护，动态用户只读。将两个 agentiam-directory@ 单元文件以 0644 权限装入 /etc/systemd/system，执行 systemctl daemon-reload。配置及凭证由 root 保管，建议文件权限 0600。CA 证书路径需允许动态用户读取。

|文件|内容|检查|
|---|---|---|
|/etc/agentiam/east.json|目录、IAM 和令牌端点配置|实例名必须与 source 一致，端点配置仅限可信管理员修改|
|/etc/agentiam/east.bind|LDAP 只读绑定密码|仅放密码原文|
|/etc/agentiam/east.sync|同源服务客户端密钥|仅放密钥原文，不放管理员令牌|

初次执行 systemctl start agentiam-directory@east.service 后用 journalctl -u agentiam-directory@east.service 查看阶段统计。默认只预览。核对无误后可通过 systemctl enable --now agentiam-directory@east.timer 开启定时预览。启用写入需将 scheduled_apply 设为布尔值 true。暂停定时器使用 systemctl disable --now agentiam-directory@east.timer，并另行检查在途服务状态。

### 72.2 失败和恢复

激活约一分钟后首次执行，此后每轮结束约 15 分钟再执行，附加最多 30 秒随机延迟。每轮超时 12 分钟。同一来源仅在一台主机启用。先同步人员，有冲突时停止后续组同步。预览发现人员变更时推迟组预览。人员及组阶段分别使用 scheduled_limit，自动任务不允许清空现有非空组。

日志记录来源、预览或写入模式、阶段和汇总数量。失败时检查退出码、HTTP 状态和 IAM 身份事件。失败前可能已有部分变更提交，下一轮重新对账。第 73 章说明任务登记与集中历史查询。定时器本身不提供跨主机锁或外部告警推送。上线前应在实际主机验证凭证装载、企业 LDAPS、网络故障恢复和日志留存。
