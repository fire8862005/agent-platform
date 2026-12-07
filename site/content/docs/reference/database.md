---
title: "数据库管理"
description: "公共 PostgreSQL、schema 隔离与本地配置。"
weight: 30
---

## 最小可运行示例

本项目的运行时持久化统一使用公共 PostgreSQL 的 `quick_ai_local` 库。

从仓库根目录运行，先把 [私有配置模板](https://github.com/fire8862005/agent-platform/blob/main/config/database.local.properties.example)复制到 `.local/database.properties`，填写非空随机密码。初始化不会修改已有账号密码；改密需单独执行数据库角色变更并同步私有配置。

~~~powershell
./scripts/initialize-agent-database.ps1 -ComposeFile 'D:/code/java/develop platform/quick-start-boot-framwork/docker/postgres/docker-compose.yml'
./scripts/start-mds-rag.ps1 -Build -ApplicationConfigPath .local/mds-rag/application.properties
~~~

MDS Agent 的 OIDC、业务映射和知识模型配置仍按[能力接入指南](/docs/reference/mds-capabilities/)设置。初始化脚本只准备本项目角色和 schema，不修改 MDS 服务、认证账号、业务授权或已有角色密码。知识导入仍需显式传入 DOCX，不会因重启重新入库。

## 连接与部署归属

- Compose、镜像、端口和宿主机挂载目录唯一维护在公共仓库的 `docker/postgres/docker-compose.yml` 与同目录 `.env`。本机入口为 `15432`，当前镜像是 `pgvector/pgvector:0.8.1-pg17`；实际数据目录由 `POSTGRES_DATA_DIR` 管理。
- [公共连接默认值](https://github.com/fire8862005/agent-platform/blob/main/config/database.properties)只定义一次，再由 `.local/database.properties` 提供私有配置。MDS 的启动脚本显式加载两份文件，Context RAG 通过 `spring.config.import` 导入，Web Demo 按其[启动说明](/docs/architecture/modules/app/#%E5%90%AF%E5%8A%A8%E4%B8%8E%E8%AF%B7%E6%B1%82)设置 `SPRING_CONFIG_ADDITIONAL_LOCATION`。仅从仓库根目录启动不会让 Spring 自动加载 `config/database.properties`。对外契约统一为 `spring.datasource.url/username/password`，环境变量是 `AGENT_DB_URL/USERNAME/PASSWORD`。
- 预订、客服独立 CLI 通过 [run-pg-sample.ps1](https://github.com/fire8862005/agent-platform/blob/main/scripts/run-pg-sample.ps1)加载同一个私有文件，凭据仅进入当前子进程环境，退出后恢复。直接运行 Java 主类时须提供这三个环境变量。
- MDS 原先的 `MDS_AUDIT_JDBC_URL`、`MDS_CONVERSATION_JDBC_URL`、`MDS_KNOWLEDGE_JDBC_URL` 和各自用户名/密码不再作为运行时连接入口；通用 RAG 的 `sample.knowledge.jdbc-url/username/password` 也已退出。不要继续维护多份连接。
- 样例目录的 Compose 文件仅保留兼容转发，必须设置 `AGENT_PLATFORM_POSTGRES_COMPOSE` 指向公共文件，不再定义独立数据库或数据卷。

## 一个库中的数据边界

| Schema | 数据 | 使用方 |
| --- | --- | --- |
| `mds_conversation` | 会话目录、完整成功问答、revision | MDS Agent |
| `mds_audit` | 查询元数据审计，不含问答正文 | MDS Agent |
| `mds_knowledge` | 知识向量、不可变发布版、active 指针 | MDS Agent RAG |
| `agent_task` | 任务状态、运行状态、事件 | Web 预订演示 |
| `booking_demo` | 报价和幂等订单模拟 | Web 预订演示 |
| `context_memory` | 原生 JDBC memory、会话 revision | 通用上下文 CLI |
| `context_knowledge` | 通用 RAG 知识发布与向量 | 通用 RAG CLI |
| `support_conversation` | 客服持久历史 | 客服 CLI |
| `booking_cli_task` / `booking_cli_airline` | 基础预订演示 | BookingDemo |
| `booking_run_task` / `booking_run_airline` | 跨进程输入/审批演示 | BookingRunDemo |

默认应用账号为 `agent_platform`，拥有这些 schema，不使用公共 PG 管理员连接。schema 隔离用于组织数据；同一账号对各 schema 的访问不是租户安全边界，原有服务端身份、资料 ACL、owner 摘要与授权检查继续负责安全控制。更换 schema 名称须同步准备目标 DDL 和迁移数据，不能仅改配置后把空库当作迁移完成。

现存 MDS 业务系统及 MaxKey 认证系统作为外部服务接入，本次未迁移它们内部的数据库或改变架构。测试用 H2 仅保留在 test scope，运行时没有 H2/MySQL 自动回退。历史实验与测试夹具不自动混入现役数据。

## 初始化、升级与既有数据

[初始化 SQL](https://github.com/fire8862005/agent-platform/blob/main/scripts/database/agent-platform.sql)归本项目管理；[初始化入口](https://github.com/fire8862005/agent-platform/blob/main/scripts/initialize-agent-database.ps1)启动公共 Compose 后，通过容器本地管理员连接创建应用角色和 schema，密码走 stdin，不写命令行。它不会清库、删除 schema、迁移所有历史目录或自动修改已有数据结构；应用当前的权威 DDL 保持在各模块资源中。后续结构升级应提交显式 SQL 与对应验证，不借重启隐式搬迁数据。

本机这次迁移以停写后的五份 H2 快照和原 PG 知识库为来源，先按权威 DDL/原库 schema-only 导出准备目标表，再使用 [MigrateJdbc.java](https://github.com/fire8862005/agent-platform/blob/main/scripts/database/MigrateJdbc.java)复制。工具需要显式的来源清单和目标连接文件，目标只接受 PostgreSQL：

~~~powershell
# 仅用于准备新迁移：classpath 需含 H2 与 PostgreSQL JDBC 驱动，来源清单须另行准备。
# 本机旧库与原 sources.properties 已删除，不能重跑旧迁移。
java --class-path '<h2.jar>;<postgresql.jar>' scripts/database/MigrateJdbc.java '<source-manifest.properties>' .local/database.properties --apply
java --class-path '<h2.jar>;<postgresql.jar>' scripts/database/MigrateJdbc.java '<source-manifest.properties>' .local/database.properties --verify
~~~

来源清单使用 `stores=name1,name2`，每个 `source.<name>.` 定义 `url`、`username`、`password`、`schema`、`target-schema`、`tables`。必须先准备目标表，表名列表按外键依赖排序。H2 来源限定为已存在的只读文件快照，带 `ACCESS_MODE_DATA=r;FILE_LOCK=NO;IFEXISTS=TRUE`；不可变历史仓禁止作为迁移 workspace。

迁移按列名对齐，保留原主键、问答、时间精度、授权元数据、embedding 和版本指针，不重新生成向量。插入遇到主键冲突不覆盖；所有目标表按主键排序后的行数和 SHA-256 必须与源一致，才提交同一个目标事务，否则整体回滚。`--apply` 可在切换前重复执行以验证幂等；上线后目标已有新数据时，不能再拿旧快照做整表相等比较。运行时 DDL 初始化不是完整数据库迁移工具。

新迁移须单独准备来源清单、只读快照及目标表；完整备份恢复应在独立环境验证。

## 运行、备份与验证

首次运行独立 CLI 时，先安装本次工作区的模块依赖；随后各阶段使用独立 JVM，复用相同 PG 数据。

~~~powershell
. ./scripts/use-jdk25.ps1
mvn -B -ntp -pl samples/booking-agent,samples/customer-support-agent -am install -DskipTests -Dspring-javaformat.skip=true
./scripts/run-pg-sample.ps1 -Sample booking
./scripts/run-pg-sample.ps1 -Sample booking-run -Command start
./scripts/run-pg-sample.ps1 -Sample booking-run -Command answer
./scripts/run-pg-sample.ps1 -Sample booking-run -Command approve
./scripts/run-pg-sample.ps1 -Sample support
~~~

独立预订演示不再接受文件 workspace 作为运行时数据库位置；三个阶段复用同库中固定演示任务，已完成任务再次运行应恢复结果。需要全新演示时应显式准备独立场景/数据，不靠换目录偷偷创建数据库。

- 日常启停公共 Compose，不执行 `down -v`，也不删除/替换宿主机数据目录。已验收的旧知识库容器与卷已按明确名称删除；不要对兼容转发的旧 Compose 入口执行 down，以免操作公共服务。
- 备份由公共 PG 运维入口负责；项目需要覆盖 `quick_ai_local` 的 schema、数据与角色授权，不能只备份向量表。数据库级备份及一致性恢复验证应在独立恢复环境进行。
- PG 集成测试使用同库中临时的 `agent_test_<随机值>*` schema。先显式创建并授权，测试完成后仅清理本轮临时 schema，不将测试指向现役表；向量维度也与现役资料隔离。
- 编码、格式、全量回归、真实 PG 行为、数据摘要、真实 OIDC/RAG 与重启恢复分别留证。引用编号有效和一次成功问答不代表完整业务质量或容量验收。
