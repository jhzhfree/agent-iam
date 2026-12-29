# Agent IAM — 0.1.0-alpha.1

通用 Agent 身份控制平台 / Universal Agent Identity Control Platform.

- [治理待办与审批定位](docs/governance-inbox.md)
- V5.16 发布构建入口为 deploy/build-release.sh，使用 JDK 21、Maven、Node 24 和隔离测试库，依赖由 console-web/package-lock.json 锁定。联合构建与回退参见网关仓库 docs/release.md。
- [V5.15 职责分离与互斥权限](docs/zh-CN/certification.md#123-职责分离与互斥权限)
- [V5.14 批量撤权与 Keycloak 停用重试](docs/zh-CN/certification.md#122-批量撤权与-keycloak-停用重试)
- [V5.13 权限周期复核、批量撤权与覆盖巡检](docs/zh-CN/certification.md)
- [V5.12 同类产品对比、限时审批与历史记录](docs/zh-CN/role.md#118-同类产品对比与限时审批)
- [V5.11 批准前复核预览版本](docs/zh-CN/role.md#117-批准前复核预览版本)
- [V5.10 角色条件影响预览](docs/zh-CN/role.md#116-角色条件影响预览)
- [V5.9 角色条件双人复核](docs/zh-CN/role.md#115-角色条件双人复核)
- [V5.8 应用角色与岗位条件](docs/zh-CN/role.md)
- [V5.7 连接器变更历史与恢复](docs/zh-CN/profile-history.md)
- [V5.6 连接器档案与上游认证](docs/zh-CN/profile.md)
- [V5.5 业务连接器与权限映射](docs/zh-CN/connectors.md)
- [V5.4 企业统一资产中心与强制防护核查](docs/zh-CN/assets.md)
- [V5.3 实例同步看板与故障处置](docs/zh-CN/fleet.md)
- [V5.1 业务路由发布、复核与回滚](docs/zh-CN/releases.md)
- [V5.0 业务接入向导与试点验收](docs/zh-CN/onboarding.md)
- [V4.9 企业安全运营首页与汇总权限](docs/zh-CN/security-overview.md)
- [V4.8 跨应用撤权双人审批与运营队列](docs/zh-CN/revocations.md)
- [V4.1 资产关系图、审计时间线与多实例采集](docs/zh-CN/route-graph.md)
- [V4.0 治理运营中心与整改工单](docs/zh-CN/operations.md)
- [V3.9 Octop 工作流关系核对与整改](docs/zh-CN/workflow-inventory.md)
- [V3.8 资产核对控制台与纳管计划](docs/zh-CN/asset-console.md)
- [V3.7 企业 AI 资产核对与批量纳管](docs/zh-CN/asset-sync.md)
- [V3.6 强制防护清单与证据覆盖率](docs/zh-CN/coverage.md)
- [V3.5 身份源权限关联与设计核对](docs/zh-CN/source-relations.md)
- [V3.4 身份源运行管理](docs/zh-CN/source-console.md)
- [V3.3 目录同步服务账号与定时任务](docs/zh-CN/scheduled-sync.md)
- [V3.2 企业目录用户组同步](docs/zh-CN/group-connector.md)
- [V3.1 企业目录人员同步](docs/zh-CN/directory-connector.md)
- [V3.0 管理员多因素认证与会话管理](docs/zh-CN/management-mfa.md)
- [V2.9 员工浏览器多因素认证](docs/zh-CN/workforce-mfa.md)
- [V2.8 撤权自动重试与告警](docs/zh-CN/disable-retry.md)
- [V2.7 身份事件与撤权重试](docs/zh-CN/identity-events.md)
- [V2.6 人员变动与应用联动撤权](docs/zh-CN/lifecycle-access.md)
- [V2.5 应用认证策略与权限复核](docs/zh-CN/workforce-policy.md)
- [V2.4 员工身份、企业应用单点登录与本人委托](docs/zh-CN/workforce.md)
- [执行模式、业务委托和防护登记](docs/zh-CN/execution.md)
- [V2.2 组织层级与双人复核](docs/zh-CN/organization.md)
- [V2.1 目录组、调岗与成员对账](docs/zh-CN/directory-groups.md)
- [V2.0 人员目录、跨应用撤权与复职](docs/zh-CN/directory-lifecycle.md)
- [应用权限组、调岗与离岗验收](docs/zh-CN/application-groups.md)
- [代理访问策略、授权有效期与凭证撤销](docs/zh-CN/gateway-access.md)
- [Keycloak 26.8.2 实际发证、升级说明与代理联调](docs/zh-CN/keycloak-proxy.md)

**开发验证版本，不是生产发布版。** 本次采用原生 Keycloak 26.8.2 + Java 21 Spring Boot 管理层，Vue 3 / TypeScript 管理台，PostgreSQL 与 Redis。保留 Keycloak 原生协议，不重新实现 OAuth Token Endpoint。不包含现有堡垒机、Octop 或 AKB 私有源码。

- 中文：[安装、联调和接口手册](docs/zh-CN/quickstart.md)
- English: [Quick start and limitations](docs/en-US/quickstart.md)
- [实现差异与验收报告](docs/IMPLEMENTATION_STATUS.md)
- [原始架构设计](docs/Agent_IAM_MVP_Architecture_V1.0.md)
- [堡垒机双模式认证设计](docs/Bastion_MCP_Identity_Design_V2.0.md)

## 本地安装（仅开发机）

需要 Docker Engine + Compose v2、Python 3、Node.js >= 22.13。可选 JDK 21 用于本地 SDK 测试。首次镜像构建需要访问 Quay、Docker Hub、Maven Central、npm registry。

```bash
python3 deploy/init.py
docker compose up -d --build
docker compose ps
```

打开 `http://localhost:5173`，用户名 `operator`，初始密码见生成的私有 `.env` 中 `CONSOLE_PASSWORD`，首次登录请绑定 TOTP 认证器并修改密码。Keycloak 管理端点 `http://localhost:8080/admin`，控制面 `http://localhost:8081/health`。全部宿主机端口绑定 loopback。此 Compose 不提供 TLS、生产级 Redis ACL、完整运维与高可用；禁止暴露公网或用于真实生产堡垒机。

## 已实际执行的离线测试

```bash
./tests/run-local.sh
```

无需 Maven 依赖下载即可编译 Java SDK/Java 8 资源适配器、运行 TypeScript SDK 和 MCP 示例的 mock 测试。端到端联调请另行运行 `./tests/run-keycloak-proxy.sh`，覆盖真实 Keycloak 登录、发证和撤销，模型上游使用测试服务。

## 目录

```text
control-plane/        Java 21 Spring Boot 控制面及集中验证服务
console-web/          Vue 3 + TypeScript + vue-i18n
sdk/java/             Java 21 Agent SDK（源码及已编译 JAR）
sdk/typescript/       Node 22 TypeScript SDK + CLI / JSON-only STDIO proxy
resource-security/    Java 8 集中验证适配器（源码及已编译 JAR）
examples/demo-mcp/    仅模拟资产查询，不执行实际命令
upstream/             Keycloak 版本锁定及来源
compose.yaml          本地实验部署
 deploy/              首次随机秘密及 Realm 初始化
 tests/               离线测试、真实部署验收清单
 docs/                设计、安装、差异及测试说明
```

## 安全与许可证

Keycloak 为 Apache-2.0 上游项目，本次未复制或修改其源文件；使用外部原生发行镜像，参见 https://github.com/keycloak/keycloak/blob/main/LICENSE.txt 。新产品源码的发布许可证由项目所有者决定，当前未擅自指定开源许可证。正式分发前需完成上游及传递依赖 LICENSE/NOTICE、SBOM、镜像扫描、漏洞修复与商标审核。禁止提交 `.env`、`deploy/generated/`、Agent 私钥及注册码。
