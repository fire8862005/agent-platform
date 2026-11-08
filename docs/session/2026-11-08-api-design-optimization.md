# Agent API 接入优化（2026-11-08）

## 范围与结果

按本轮评审建议及用户明确调用的 ub-mode，优化托管结构化输出、准备参数扩展及局部执行上限。保持现有定义、请求、执行器及 Spring AI 装配主干，不增加工作流引擎或业务存储。

开始时 tracked 文件及暂存区干净，已有未跟踪 `.codegraph/`、`target-platform-install.log` 原样保留。本轮仅编辑 API、相关示例、文档与新增行为测试。没有新建 worktree，仓库未配置 remote，没有推送目标。

## 对外使用

```java
Summary summary = agent.entity(request, Summary.class);
List<Summary> summaries = runtime.entity(request,
    new ParameterizedTypeReference<List<Summary>>() {});

var policy = AgentExecutionPolicy.builder()
    .executionTimeout(Duration.ofSeconds(20))
    .limits(new AgentExecutionLimits(10, 2, 1))
    .build();
var definition = AgentDefinition.builder("report", client)
    .executionPolicy(policy).build();
var request = AgentRequest.builder(message).agentId("report")
    .executionPolicy(AgentExecutionPolicy.builder()
        .executionTimeout(Duration.ofSeconds(5)).build())
    .build();

var prepared = AgentPreparationResult.builder()
    .options(ollamaOptions, OllamaChatOptions::copy)
    .build();
```

结构化入口复用原生同步托管路径，使用 Spring AI 类型 Schema 提示，在执行期限内转换，类型化生命周期在交付前处理转换结果。转换失败携带执行 ID 和已有证据，不走成功提交。与原生响应一样，不应用文本 EvidencePolicy 或文本长度限制；业务负责 DTO 字段校验。没有把未完成 JSON 片段当作 DTO 的流式接口。

准备结果保留内置复制；其他供应商显式提供线程安全复制函数，build 和每次读取都验证非 null、独立对象及相同具体类型，并执行相同工具门禁。供应商可变嵌套字段的深复制由应用负责，不通过反射猜测，也不将 SDK 的任意 copy 自动认定为深复制。现有 OpenAI usage 兼容处理保持生效。

执行器全局、定义、请求的策略逐字段取最严格值；未设置字段继承。子执行期限取自身与父剩余期限的较小值，工具及子调用同时扣减自身和所有祖先的子树预算，深度按各自起点计算。每次调用/订阅独立计数，不改变注册表查询及生命周期启动/清理的原有期限边界。原有四参数 AgentDefinition 构造器保留，默认继承策略。

## 操作记录与原因

1. 读取技能、最新评审和 OpenAI 修复记录，用 CodeGraph 确定托管装配、执行器与父子预算的实际路径，避免另建执行链。
2. 先新增 ManagedEntityTest，确认缺失 entity API 的编译红灯，再实现 Class/ParameterizedTypeReference 与类型化生命周期重载；同步原生响应和结构化输出共用局部 call 实现。
3. 先新增 PreparedProviderOptionsTest，核对当前依赖实际类型为 OllamaChatOptions，确认缺失显式 copier 重载的红灯；以类型安全闭包保存快照，无 unchecked cast。
4. 使用真实 ChatClient 与 OllamaChatModel 的回环 HTTP 替身，检查同步/流式最终 model、num_ctx、temperature、stream 参数及重复调用；同时运行原有 OpenAI HTTP 回归。
5. 先新增 AgentExecutionPolicyTest，确认缺失策略类型和绑定 API 的红灯，再增加不可变局部上限，贯通文本、原生、结构化及 Runtime 入口；父子治理从单一根计数改为所有祖先的子树上限。
6. 验证十类托管入口的请求期限、定义不能被请求放宽、流空闲超时、请求预算隔离、父与子各自上限。变异测试发现相对深度断言缺口，补三层实际委派，验证中间 Agent 仍可继续委派、子请求保留较短期限，以及 Runtime entity 能使用子调用。
7. 添加 `/api/examples/runtime/{agentId}/entity` 和 HTTP 请求，更新快速上手、模块说明及扩展契约，明确普通配置与 prepare 的使用条件。
8. 仅格式化本轮 Java 文件，运行全量构建、覆盖率报告、crapper、dryer、定向 mutator。隔离变异 class 经 CodeSource 核对，并用独立 javac/JUnit 执行，避免复用未变异的 class。
9. 变异运行器原先在核对来源时触发静态初始化，三项变异先于 JUnit 失败；改成不初始化的类加载后重新执行，确认这些失败由 JUnit 实际报告。保留首轮记录，不把预加载失败当作有效测试检出。
10. 对本轮文件运行全局 encoding_guard、diff 和行尾空白检查，核对暂存范围，工具产物归入 target/api-optimization；按本轮功能创建本地提交，保留原有未跟踪文件。

## 验证证据

- JDK 22、Maven offline：`mvn -o -B -ntp org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent verify` 通过，**353 项测试**（demo 338、web 15），无失败、错误或跳过；所有模块格式检查通过。日志：`target/api-optimization/final-verify.log`。
- 本轮新增 25 项：结构化输出 2、供应商复制及 HTTP 验证 5、执行策略与期限/预算/嵌套委派 18。红灯日志为 `target/api-entity-red.log`、`target/api-provider-red.log`、`target/api-policy-red.log`，对应首轮绿灯也保留在 target。
- 依据最终 JaCoCo 报告运行 `crapper --use-existing-coverage --threshold 9.99` 通过，全仓最高仍为 selectTools，CRAP 约 9.0。本轮 copyOptions=3、checkChildBudget=4、beforeTool=3，均为 100% 指令覆盖；日志：`target/api-optimization/crapper-final.log`。
- `dryer --threshold 0.8` 报告 45 对候选。新增候选主要为不同字段和类型的 builder setter，另有 Client/Runtime 的 Class 到 ParameterizedTypeReference 门面适配；保留具名边界，不为赋值或四行转发增加通用抽象。结构化与原生同步执行、参数验证和上限合并已各自集中。日志：`target/api-optimization/dryer.log`。
- 定向变异共 21 个不同位点：策略 10、复制身份/类型校验 3、父子治理 8。最终按相同差异的最新独立执行记录去重，**20 个 failed_tests、1 个等价存活**，无未解决的基础设施错误或无效编译。审计索引：`target/api-optimization/mutation-audit.json`；完整差异、JUnit 摘要位于 mutation-runs。`--no-coverage` 仅表示显式选择执行，不是覆盖率测量，也不代表全仓库变异覆盖。
- 唯一等价存活是 Duration 最小值判断 `<=` 改成 `<`：两值相等时选择另一个不可变 Duration，所有有效期限相同。保留直接实现，不为杀死等价变异增加身份断言。
- UTF-8 检查使用 `python C:/Users/roggie/.codex/tools/encoding_guard/encoding_guard.py --check-question-runs <本轮文件>`：19 个变更文件中 18 个支持的文件通过，HTTP 请求集合因扩展名被工具跳过，已另行检查 UTF-8 和行尾空白；完整清单在 `target/api-optimization/changed-files.txt`，结果在 encoding.log。第三方模型服务及 MCP 实际部署仍未联调，本轮没有将协议替身测试当作模型质量验收。
