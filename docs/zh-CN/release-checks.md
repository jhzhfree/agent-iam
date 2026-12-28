# IAM 候选包验证

在一次性检出目录中使用 JDK 21、Maven 3.9、Node 24 和 Python 3.12。先在虚拟环境执行 `python3 -m pip install -r connectors/requirements.txt`。设置 IAM_TEST_JDBC 指向独立的空 PostgreSQL 测试库，VITE_KEYCLOAK_URL 指向该环境的 HTTPS 身份服务源地址。禁止使用生产库。

1. 运行 `bash deploy/build-release.sh`。清理旧测试报告，重新打包。网关数据库、员工、目录和网关访问四组 Java 测试必须存在并通过。连接器覆盖资产、巡检、工作流、目录、群组和定时同步。
2. 在配套网关 web 目录运行 `npm ci` 和 `npx playwright install chromium`，回到 IAM 执行 `bash deploy/verify-console.sh ../ai-governance-gateway`。可设置 PLAYWRIGHT_CHROMIUM_EXECUTABLE 指向已安装的 Chromium。六组组件测试使用模拟接口，无法验证真实身份域。
3. 对接 Octop 时，另安装 connectors/requirements-postgres.txt，指定 OCTOP_DIR 和 IAM_TEST_PG_SERVICE。服务必须指向专用空库，测试会创建表并写入样例。进入 connectors 执行 `python3 -m unittest test_workflow_postgres`，跳过不计成功。
4. 灰度前在目标域用测试账号复核自主执行与代表用户执行、撤销后拒绝、远端重试与批次核对。核实 Keycloak 中实际客户端状态。记录提交号、域、批次、脱敏结果和复核人，禁止记录令牌。

联合打包还会运行 `bash tests/run-keycloak-proxy.sh`。使用独立测试机，预留回环端口 8080、8081、18443，并确保 Docker 可用。脚本启动固定摘要的 Keycloak、Redis 和 PostgreSQL，使用临时身份域验证打包后的 JAR。可用 GATEWAY_DIR 指向已安装 Web 依赖的网关目录。测试域与目标域隔离。

复核接口必须在真实 Spring 容器启动后验证。Api 被多个控制器直接读取共享字段，给整个 Bean 引入事务代理可能导致代理上的字段未初始化。密钥创建与邀请使用 TransactionTemplate，在同一事务内锁定绑定、验证授权、写入凭证和审计。

### 控制台入口

Nginx 将 /health 精确转发给 control-plane:8081，/api/ 沿用控制面代理，其他前端路由回退到 index.html。运行 `bash tests/nginx-health.sh` 使用固定摘要的 Nginx 和容器内模拟上游验证路由。若已有企业反向代理，将规则合并到实际站点，按目标服务名调整上游。上线前核对 HTTPS /health 返回 JSON 且 status 为 UP，再比较根路径响应与 iam/web/index.html。健康端点只验证服务响应，依赖可用性另核对数据库、缓存、身份域和实际授权路径。
