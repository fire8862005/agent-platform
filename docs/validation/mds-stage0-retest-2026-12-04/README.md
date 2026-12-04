# MDS Stage 0 独立实机复测与 Gemini 交接（2026-12-04）

**当前结论：MCP JSON 错误码、MCP 查询指标、Web null capability 指标修复已按本机实机范围关闭；Stage A 未放行。** 本轮于北京时间 11:15–11:28 执行回归、打包、协议和 Web 探针。文档及脚本交付检查另记于文末。主清单见[第 5.2 节](../../mds-mcp-stage0-live-acceptance-checklist-2026-12-04.md#52-2026-12-04-codex-独立复测与交接当前结论)，架构复核见[最新审核结论](../../capability-routing-architecture-review-2026-12-03.md#codex-stage0-protocol-metrics-retest-20261204)。

## 1. 执行对象与范围

- 工作区：`D:/code/ai/agent-platform`，HEAD `781f601d57d6081e91d3435d489c21cfa8514a1c`，分支 `codex/upgrade-spring-boot-4-spring-ai-2`。开始时已有 Gemini/用户未提交改动，未重置、暂存或提交这些改动。本轮未修改生产 Java 文件或测试类。
- Java：Temurin 25.0.4.1；Maven：3.8.9。重新打包的助手 JAR SHA-256 为 `4d667358815fa7db9420df0cac1e5cdadb722d75164f002126b64c16e4e1edbd`；9 份相关源码/测试指纹和各模块结果在 [source-manifest.json](source-manifest.json)。该 HEAD 单独不能代表受测源码，必须同时核对 dirty 文件指纹与 JAR。
- 复用真实本机 MDS `127.0.0.1:8082` 和 MaxKey `127.0.0.1:8096`。不新增账号、权限或业务数据；沿用前轮的 A/B/C 专用测试主体与对象。MCP 侧通过既有签名桥接接口为各账号签发独立 MDS 会话后绑定 LOCAL 委托；没有共享管理员回退。
- 新增隔离代理 `18083`，MCP 完整助手 `8098/9098`，Web 完整助手 `8095/9095`。所有 H2、日志、私有委托和临时产物在 `samples/mds-assistant/target/stage0-retest-20261204`。未触及只读数据仓。
- 本轮直接实机观测的是 MDS 请求计数与用户归属。没有生产 broker，因此不报告实机 broker 调用次数；supplier 零调用由已通过的垂直切片测试独立覆盖。签名会话签发与 LOCAL 验证不等同于生产 OIDC/JWT MCP 身份桥接验收。

## 2. 证据索引与通过标准

| 产物 | 内容与结果 |
| --- | --- |
| [core-results.json](core-results.json) | 24 组记录，failures=[]；严格白名单、5 类 Schema 非法参数、传输拒绝、真实权限、空结果/短路、错误注入、32 路并发和指标快照 |
| [timeouts-results.json](timeouts-results.json) | 2 组，failures=[]；21.5s 代理延迟下，原子约 20.013s 返回 INTERNAL_ERROR，组合约 20.009s 返回 DEADLINE_EXCEEDED；各 1 次下游请求 |
| [web-results.json](web-results.json) | 真实 MaxKey A 登录、OIDC 回调、会话创建和带 ID 的查询；HTTP 200 SSE QUERY_PLANNER_FAILED，unknown/failed 指标，无 NPE；failures=[] |
| [cleanup.json](cleanup.json) | A/B/C 撤销 204、原 token 再访问 401；本轮进程停止；3 份结果与 6 份日志的已知密钥/注入泄漏标记匹配均为 0 |
| [crapper.log](crapper.log)、[dryer.log](dryer.log)、[mutator-scan.log](mutator-scan.log) | 4 份生产文件的静态工具结果；无覆盖率/变异体执行；dryer 阈值 0.8 无重复候选，mutator 实际扫描 71 个候选点 |
| [retest.mjs](retest.mjs)、[web-retest.mjs](web-retest.mjs)、[counting-proxy.cjs](counting-proxy.cjs) | 脱敏探针源文件；私有 token、cookie、密码、bridge key 不归档 |

成功结果只归档 capability/source/displayMode/total/rowCount 与 rows SHA-256，不归档原始业务行。错误保留协议结构及公开脱敏文案。core 中并发段得到 A 的 16 个设备成功和 B 的 16 个组合拒绝，48 次下游请求分别归属 A 16 次/B 32 次，无 unmapped 或跨账号请求。

HTTP 200 内的 401/403/500、HTTP 503 和延迟由专用 loopback 代理注入，不对真实业务服务制造故障。真实查询使用 MDS 权限与缺失对象响应；本轮不重新捕获其原始错误包，前轮 code=400 证据仍见清单 5.1。上述注入验证不代替目标 MDS 版本的错误包/SLA 签收。

## 3. 回归、构建与质量工具

从仓库根目录执行（JAVA_HOME 指向 Temurin 25.0.4.1）：

~~~powershell
mvn -B -ntp -o -pl "agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant" -am test spring-javaformat:validate
mvn -B -ntp -o -pl samples/mds-assistant -am "-DskipTests" package
~~~

9 模块 reactor 包含 parent 和 8 个测试模块：

| 测试模块 | 运行 | 跳过 | 失败/错误 |
| --- | ---: | ---: | ---: |
| core | 23 | 0 | 0/0 |
| identity | 5 | 0 | 0/0 |
| spring-ai | 140 | 0 | 0/0 |
| task-state | 64 | 0 | 0/0 |
| knowledge-pgvector | 12 | 2 | 0/0 |
| web | 18 | 0 | 0/0 |
| mcp-adapter | 35 | 0 | 0/0 |
| mds-assistant | 119 | 6 | 0/0 |
| 合计 | 416 | 8 | 0/0 |

实际通过 408 项；不能把运行数或环境依赖跳过项写成全部通过。原始日志留在 `samples/mds-assistant/target/codex-stage0-retest-20261204.log` 与 `codex-stage0-repackage-20261204.log`。

crapper/dryer/mutator 的范围为 MdsMcpToolAdapter、MdsMcpConfiguration、MicrometerMdsQueryMetrics 和 McpSpringSecurityConfiguration。crapper --no-coverage 中既有 sourceGroup CC=20，executeTool CC=10；CRAP 无覆盖率不能计算，不宣称满足所有函数 CRAP<10。dryer --threshold 0.8 无候选。mutator --scan 为 6+1+51+13=71 个位置，未执行变异体。第一次 scan 使用 target 为 root 时跳过了源码，已改为仓库 root 重跑，归档的是实际扫描结果。

## 4. Web 证据更正及复跑前置

`MdsWeb.Chat` 的双参数构造器要求有效 `conversationId`；单参数 Java 便利构造器不会为外部 JSON 自动补 ID。本轮缺 ID 的 HTTP 请求前置返回 400，不进入 Planner/指标。旧 web-live-results.json 三条 400 未留完整请求，因此不能用其证明模型失败、指标 NPE 或多入口一致性。

新探针先调用 `POST /api/conversations`，再携带返回 ID、CSRF 与登录 cookie 访问 `POST /api/chat`。真实模型端点未启动，完整请求返回 QUERY_PLANNER_FAILED，并产生：

~~~text
mds_assistant_queries_total{capability="unknown",intent="unknown",outcome="failed",source_group="unknown"} 1.0
~~~

默认重试的一次请求在客户端 50s 截止前未结束，不能据此宣布代码越过 90s Planner 执行预算。本轮仅给第二个临时 Web 实例设置 `spring.ai.retry.max-attempts=1`，实测失败路径约 2.2s 完成指标记录；包含抓取指标/清理在内的脚本段约 3.4s。该覆盖不验收默认重试耗时或模型成功路径。新建 Web 会话探针最终删除其会话（204）并登出（302）。

复跑脚本不是环境恢复器。运行前需按以下实际配置准备独立 target workspace 与新的短期私有输入；旧凭据已撤销，不能直接复用：

1. 从既有私有 runtime 配置加载助手环境；凭据内容只放独立 target 目录。通过当前 MdsSessions 的签名协议为既有 A/B/C 测试账号签发新的 MDS 会话。
2. 在 run 目录写 `tokens-private.json`（a/b/c → 随机 MCP token）、`sessions-private.json`（a/b/c → sid/token/expiration）、`delegations-private.json`（subject/resource/tokenHash/headers/expiresAt）。resource 为 mds-stage0-retest，headers 绑定各用户自己的 MDS Authorization，expiresAt 有效；文件不进入 Git。fixture 目录沿用既有 fixture-private.json（设备/流程标识及 Web 探针所需 A 主体测试登录凭据）。
3. 将 counting-proxy.cjs 复制到 run 目录，以该目录为 WorkingDirectory 启动 node，绑定 loopback:18083。直接从 docs 目录启动会 fail-closed。
4. 用当前源码 JAR 启动 MCP 完整助手：MDS_MCP_ENABLED=true，server.address=127.0.0.1，server.port=8098，management.server.port=9098，protocol=STATELESS，adapter.mode=LOCAL，adapter.resource=mds-stage0-retest，delegations-file 指向私有文件，exposed-capabilities=equipment.master,flow.step.overview，mds.base-url=http://127.0.0.1:18083。audit/conversations JDBC URL 指向 run 目录下独立 H2 文件。
5. Web 失败探针使用另一个完整应用：8095/9095、MDS_MCP_ENABLED=false、max-attempts=1、独立 H2；载入既有 MaxKey 客户端和 A/B/C accounts 映射，保留注册的 8095 OIDC 回调地址。当前脚本预期模型端点不可用；已有真实模型时应执行 L-14 成功一致性用例，不停服务来满足此失败探针。

在仓库根目录执行，下面 run 路径只是新 workspace 示例；启动环境和签发输入后再运行：

~~~powershell
node docs/validation/mds-stage0-retest-2026-12-04/retest.mjs D:/code/ai/agent-platform/samples/mds-assistant/target/stage0-retest-next D:/code/ai/agent-platform/samples/mds-assistant/target/stage0-fixtures-20261204 core
node docs/validation/mds-stage0-retest-2026-12-04/retest.mjs D:/code/ai/agent-platform/samples/mds-assistant/target/stage0-retest-next D:/code/ai/agent-platform/samples/mds-assistant/target/stage0-fixtures-20261204 timeouts
node docs/validation/mds-stage0-retest-2026-12-04/web-retest.mjs D:/code/ai/agent-platform/samples/mds-assistant/target/stage0-retest-next D:/code/ai/agent-platform/samples/mds-assistant/target/stage0-fixtures-20261204
~~~

core 与 timeouts 串行运行，不能并发共享代理 mode/reset。每次复跑使用独立新目录；探针解析绝对路径和真实路径并限制输出到项目 target 子目录，拒绝只读数据仓。Windows 后台实例用 Start-Process -WindowStyle Hidden，结束后撤销本轮会话并停止本轮进程。

## 5. 操作日志与后续验收

| 操作 | 原因和结果 |
| --- | --- |
| 检查 Git 和最新三份文档、相关 session 与前轮产物 | 确定前轮修复、未闭环门控和已有多方改动，保留它们 |
| 用 CodeGraph 查询入口/凭据，再定向读源码 | 相关新适配器符号未被正确返回，按 skill 回退；以当前文件为准，未重建索引 |
| 完整 reactor 回归、格式校验并重新打包 | 排除旧 JAR；416 项运行/8 跳过，构建成功 |
| 在独立 target 目录签发各用户会话、启动代理和完整应用 | 使用真实权限验证，无业务数据/权限修改 |
| 执行 24 组 core、2 组 timeout 探针 | 检查公开 JSON、零下游、权限隔离、错误脱敏及超时归因，断言全部通过 |
| 建立真实 MaxKey/OIDC Web 会话 | 前置请求缺 conversationId 返回 400；补齐 ID 后进入真实 Planner，隔离重试后确认失败 SSE 与 unknown/failed 指标，无 NPE |
| 跑 crapper/dryer/mutator scan | 明确静态范围与没有覆盖率/变异执行的限制 |
| 撤销会话、检查 token 失效、停止新增进程 | revoke=204，原 token=401；未停止原有 MDS/MaxKey |
| 精确扫描已知密钥/注入标记，归档脱敏证据 | 9 份结果/应用日志均 0 匹配；不把精确扫描等同于全量秘密发现 |
| 更新三份主文档 | 将旧状态标记历史，修正 Web 400 归因、运行数/通过数，明确本机与生产边界 |

Gemini 接续顺序：

1. 在获准生产环境完成 HTTPS/audience/mcp.invoke scope/每用户 broker，补非法 JWT/scope/audience、L-02/03 broker 计数及 L-05 构造后执行前过期竞态；要求稳定 EXPIRED_MDS_CREDENTIAL 与零下游，而非 LOCAL 传输 401。
2. 启动真实模型，使用有效 conversationId 和同用户身份对比 Web/MCP 设备与流程，以及受限用户权限拒绝；记录模型版本、重试设置与时间。L-14 仍未完成。
3. 补目标 MDS 部署源提交、实际错误包、connect/read timeout 与组合预算的网络 SLA，最后取得业务/MDS/安全三方签收。之前保持默认关闭，不推进 Stage A、其余 19 项工具、内部候选路由或 HYBRID。

交付验证已完成：对三份主文档及本目录全部 12 份文件执行全局 `python "$env:USERPROFILE\.agents\tools\encoding_guard\encoding_guard.py" --check-question-runs <本轮15文件>`，结果 inspected=9、skipped=6、missing=0；6 份扩展名被跳过的脚本/日志另作严格 UTF-8 解码，15 份均通过。3 个探针 `node --check`、8 项输出工作区边界检查、所有本地 Markdown 文件链接及 `git diff --check` 均通过。归档探针在实跑版本上增加了输出工作区 fail-closed 校验，并将 metricNpe 字段改为日志实测值；执行版/归档版哈希分别记录于 source-manifest，不混称同一份源码已全量重跑。已核对 `git status -sb`、`git diff --name-only`、`git diff --cached --name-only`，staged 为空；本轮未把现有混合改动提交或推送。
