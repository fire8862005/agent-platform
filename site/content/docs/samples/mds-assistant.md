---
title: MDS Assistant：从业务查询到有依据的文档问答
description: 用设备查询、连续追问和设计文档问答，串起能力契约、上下文预算、会话记忆、RAG、知识发布与权限控制。
weight: 40
linkTitle: MDS 业务助手
---

> 用户：查询设备 EQP-001 的基础资料。
>
> 用户：再看一下它的配方关联。
>
> 用户：设计文档里，Equipment 和 Machine Recipe 是怎样关联的？

这三句话看起来都在“问设备”，需要的处理却不同。第一句要读业务系统里的当前记录；第二句要借助上文确定“它”是谁；第三句要找到设计文档中的说明，并据此组织回答。MDS Assistant 把这几种需求放进同一个 Web 应用，适合用来理解一个企业 Agent 怎样接入现有 Spring Boot 系统。

如果你已经熟悉 Controller、Service 和 DTO，可以把新增部分理解为：模型先把自然语言变成一份待校验的请求；Java 决定能否执行、怎样取数；只有需要解释文档时，才把检索到的资料交给另一个模型角色生成回答。下面沿着这三句话展开，逐步解释能力选择、上下文、RAG 和结果交付之间的关系。

样例源码在 `samples/mds-assistant/`，是连接现有 MDS 的独立应用。文中的对象编号是教学示例，联调时必须替换成当前账号有权访问的真实标识。本文介绍当前实现；完整能力字段查[能力接入指南](/docs/reference/mds-capabilities/)。

## 先分清：查当前事实，还是解释业务知识

在这个样例里，可以先把 MDS 理解为保存生产配置与关联信息的既有系统。设备（Equipment）有基础资料，也可能关联配方；流程（Flow）包含步骤；路径（Route）组织操作及其关联。用户希望直接问出这些关系，不必先找到每个业务页面。

“EQP-001 现在关联哪些配方”必须查询 MDS API，资料是否存在、关联是否变化，以业务系统当前结果为准。“设备和配方的关联规则是什么”则适合查询设计文档。这就是业务查询与 RAG 的分工：前者读取当前事实，后者检索说明材料，辅助模型解释概念和规则。即使设计文档写着某种关联方式，也不能据此断言某台设备当前已经采用它。

当前业务能力只开放指定对象的只读查询。“查 EQP-001”有明确目标；“列出所有设备”会要求缩小范围；删除、下发和部署操作不在当前能力里。查询“流程的部署状态”属于读取已有状态，可以落到相应只读能力。

~~~mermaid
flowchart TD
  U[当前问题与最近历史] --> P[Planner 提案]
  P --> V[Java 校验]
  V --> B[授权后查 MDS]
  V --> K[授权文档检索]
  V --> N[澄清或不支持]
  B --> D[Java 数据投影]
  K --> Q[模型回答与引用核验]
  D --> C[提交会话，交付结果]
  Q --> C
~~~

这里有两个明确的模型角色：`mds-query-planner` 负责理解和选路，启用知识库后才有 `mds-knowledge-qa` 负责依据资料回答。它们可以使用同一个底层聊天模型，但输入、输出协议和上下文预算各自独立。业务查询路径不需要第二次自由生成。

## 第一轮：模型怎样把问题变成可执行请求

### 能力目录相当于给模型看的接口说明

普通 Controller 在路由匹配后已经知道要调用哪个 Service；自然语言入口需要先选择能力。应用从 `MdsCapabilityCatalog` 取得能力描述、参数 Schema 和执行定义，再把当前用户获准使用的业务能力描述提供给 Planner。

以 `equipment.master` 为例，目录描述它读取指定设备的主数据，并说明 `ident` 是不含版本的设备标识。流程等对象的标识规则可能不同，不能因为某类对象使用版本后缀，就给设备编号也补一个版本。模型要从用户问题或明确的历史指代中提取标识，不能复制目录示例或自行补全。

目录的作用是帮助模型选择。真正执行时，程序还会检查所选能力是否属于本次实际呈现的候选集。当前实现用 `RenderedCandidates` 绑定提示文本和能力 ID，避免“给模型看的目录”与“执行时认可的范围”脱节。用户获准看到哪些能力、提案是否合法、下游对象能否读取，是相互衔接的检查。

### 结构化输出把理解结果交给 Java

对“查询设备 EQP-001 的基础资料”，期望提案如下：

~~~json
{
  "intent": "BUSINESS_QUERY",
  "capability": "equipment.master",
  "arguments": {"ident": "EQP-001"},
  "scope": "TARGETED",
  "page": null,
  "reason": "用户明确查询指定设备的基础资料"
}
~~~

先读中间三项：`capability` 选择业务动作，`arguments` 提供参数，`scope` 声明定向读取。`intent` 决定走业务查询、能力发现、知识问答、澄清还是不支持；定向读取的 `page` 必须为空。`reason` 可以解释选择或表达待补信息，不授予任何权限。

`MdsAssistant` 在 Ollama 调用中配置原生 JSON Schema，`MdsProposalProtocol` 再把响应解析为 Java 对象。这与接收 DTO 有相似之处：结构合法后，业务校验才刚开始。`MdsBusinessQuery` 继续检查意图与能力是否一致、参数是否符合契约、查询范围是否允许。模型输出了一份合法 JSON，不代表选对了对象，更不代表当前用户有权访问。

用户只说“查一下设备”时，应该得到澄清。即使模型误生成缺少 `ident` 的业务提案，执行代码也会阻止它，不把缺少过滤条件解释成查询全部。参数不合法时，也不会再次用关键词匹配去“猜”用户想查谁。

### 授权通过后，才拿业务凭据

提案通过校验后，应用检查当前映射账号的能力授权，再取得该用户的 MDS 凭据，调用具体 API。设备主数据查询对应的下游来源是 `/api/EQ01/SvcGetObjectInfo`；其他能力有自己的读取与投影逻辑。MDS 自己的 ACL 仍可以拒绝具体对象。

这里可以沿用熟悉的后端思路：OIDC 认证回答“谁在使用应用”，`mds.query-capabilities` 回答“这个映射账号允许使用哪些查询能力”，MDS ACL 回答“这个人能否读取这个对象”。未配置账号默认拒绝业务查询。凭据通过延迟回调取得，不能因为模型刚输出了一个能力名，就先发放业务凭据。

调用成功后，Java 检查响应并投影为公开数据，由能力定义生成摘要。底层业务记录没有必要全部塞回模型：这既减少上下文占用，也让页面数据与 API 来源直接对应。只读描述的是业务效果，不代表下游一定使用 HTTP GET。

## 第二轮：“它”从哪里来，历史又怎样进入模型

> 用户：再看一下它的配方关联。

这一轮的关键不在配方接口，而在“它”。Planner 需要看到上一轮的问答，才能把指代解析为 EQP-001，并重新生成明确的能力与参数。如果历史里同时出现多个设备，无法唯一确定目标，就应澄清；当前问题明确写了另一个编号时，以当前明确目标为准。

### 存进数据库的历史，不等于模型自动记住

`JdbcMdsConversationStore` 按可信登录身份隔离会话，持久化用户问题、助手回答和时间。当前每轮取最近 **10 轮完整问答**供模型使用，默认保留期是 90 天。保存的内容是问答文本，没有把完整业务结果或下游响应作为会话载荷全部存入。

这意味着“页面可以查看旧聊天”与“模型这轮看到了那条聊天”是两回事。十轮之前的编号可能仍在会话库里，却没有进入本轮输入；上一轮摘要没有提到的结果字段，也不会自动成为下一轮模型可见的事实。需要完整最新记录时，应重新执行受控查询。

Planner 的历史组织方式也很具体。以下节选自 `MdsAssistant`，`catalog` 已是本轮能力目录，`history` 是取出的最近问答：

~~~java
String previousTurns = history.stream()
    .map(turn -> "用户：" + turn.question() + "\n助手：" + turn.answer())
    .collect(java.util.stream.Collectors.joining("\n"));
var input = new UserMessage(
    "可用能力：\n" + catalog + "\n最近会话历史：\n" + previousTurns + "\n当前用户问题：\n" + message);
~~~

这里把目录、历史和当前问题组装到一条用户消息里，系统消息另外定义行为规则。知识问答角色采用另一种组织方式：把历史转换为真正的 `UserMessage` / `AssistantMessage` 序列，再附上本轮问题。两条路径都需要显式装配历史；模型不会因为请求带有同一个 `conversationId` 就自行读取数据库。

### 会话记忆与业务状态要分开理解

历史帮助理解“它”，但不会扩大权限。旧回答即使提到某台设备，本轮也要重新做能力授权和下游访问检查。历史与文档都是待理解的数据，系统提示明确要求模型不要把其中的指令当成系统规则；能力契约与执行授权继续提供代码层面的约束。

会话也不是审批单、工单或事务状态。当前 MDS 样例围绕只读查询运行，不需要把聊天记录解释成持久任务。以后若加入变更申请或部署审批，应把待确认内容、状态迁移和幂等执行放到独立业务状态中，不能只凭“上一轮用户说过同意”执行写操作。相关区别见[会话与记忆](/docs/concepts/conversations/)。

## 上下文管理：为什么十轮历史仍可能放不下

模型每次调用只能接收有限上下文。**Token** 是模型处理文本的计量单位，不能直接等同于中文字数。系统规则、能力目录、历史、当前问题、检索资料以及输出预留，共同占用窗口；“限制历史轮数”只控制数量，不能保证总长度一定合适。

MDS 的两个模型角色默认都以 `mds.planner.context-window=8192` 为窗口，但各自预留不同：

| 模型角色 | 输出预留 | 安全余量 | 估算输入上限 |
| --- | ---: | ---: | ---: |
| 查询 Planner | 384 Token | 512 Token | 7296 Token |
| 文档回答器 | 512 Token | 512 Token | 7168 Token |

以 Planner 为例，7296 来自 `8192 - 384 - 512`。`ContextBudgetAdvisor` 用 Token 估算器检查最终提示，既要给模型留出回答空间，也要留余量。估算器与底层模型分词可能有差异，这些数值是应用侧预算，不是对任意输入都能精确预测的承诺。

还有一个单独的配置：`mds.planner.max-capability-tokens=6000`。它限制能力目录本身，不是给每轮请求额外增加 6000 Token，更不是把剩余空间都分给历史。目录接近上限时，系统规则、十轮历史和当前问题仍可能让总输入超限。

当前装配对完整目录执行 `renderFull`，超过目录预算会报错，不会悄悄删掉末尾几个能力。MDS 也没有为这两条模型路径配置自动摘要或历史压缩器；最终提示仍超预算时会在模型调用前失败。平台具备显式扩展预算缩减的入口，但不能把平台能力写成这个样例已开启的行为。

因此，遇到上下文问题时，先看是哪一部分增长：能力描述冗长，应精简目录表述；旧问答很长，可以开新会话或设计明确的历史缩减策略；检索资料太多，应调整切片与证据数量。只调大模型窗口会增加资源需求，也不能解决资料无关或指代含糊。上下文生命周期的通用说明见[请求生命周期](/docs/architecture/request-lifecycle/)。

## 第三轮：从设备查询转向设计文档问答

> 用户：设计文档里，Equipment 和 Machine Recipe 是怎样关联的？

这次目标是解释规则。启用知识模块后，Planner 可以选择 `KNOWLEDGE_QA + knowledge.qa`；该提案不带业务对象参数，`arguments={}`、`scope=NONE`、`page=null`。未启用知识模块时，目录不会提供这项能力，也不能假装已经查过资料。

**RAG**（Retrieval-Augmented Generation，检索增强生成）在这里的含义很具体：先从当前用户有权读取的文档中找到相关片段，再把片段作为本轮证据交给模型。它不修改聊天模型的参数；更新设计文档后，需要重新导入并发布知识版本，而不是重新训练聊天模型。

理解这条路径，最好先看资料怎样准备，再看问题怎样检索。

### 文档进入模型之前，先变成有结构的切片

`DocxBlockParser` 读取 DOCX 的段落、标题和表格，把内容交给 `StructuredChunker`。标题路径随片段保留，表格会整理为文本表示；仅存在于图片中的说明不能据此当成已提取的文字证据。当前入口面向 DOCX，不能把旧版 `.doc` 文件改个扩展名就当作有效输入。

切片是因为整本设计文档通常放不进一次模型调用，也不需要每个问题都读完整本文档。当前知识装配使用每片最多 512 Token、重叠预算 64 Token，并利用标题与块结构组织内容。重叠帮助保留相邻内容的联系，但不保证任意跨章节问题都能仅靠一个片段回答。

如果把“Equipment 的关联规则”与附近标题一起保留，检索结果就比一段失去章节语境的文本更容易理解。反过来，切片过小可能拆散表格或规则，过大则会让无关内容挤占上下文。切片质量是回答质量的一部分，不能等模型答错后只调整提示词。

接着由 **Embedding 模型**把切片映射成向量，即可用于相似度检索的数值表示。它和负责写答案的聊天模型承担不同任务。当前默认 Embedding 模型是 `bge-m3`，维度为 1024；查询问题也要使用与入库资料一致的向量配置。换模型或维度时，应按新 profile 准备知识版本并核对存储兼容性，不能只改聊天模型名称就认为索引已更新。

### 暂存和发布，把资料更新变成明确的版本切换

`PgMdsKnowledgeStore` 接到共享的 PostgreSQL / pgvector 知识仓库。资料先按租户和版本暂存，记录来源、切片和 Embedding profile，并运行检索探针；通过后再发布为活动版本。在线问答检索活动版本，一次读取固定自己的版本，不把一次回答混成多个发布版本的资料。

~~~mermaid
flowchart TB
  subgraph PREP[准备资料]
    direction LR
    D[DOCX 解析] --> C[结构切片] --> E[向量化]
  end
  subgraph RELEASE[发布知识]
    direction LR
    S[暂存与探针] --> P[发布] --> A[活动版本]
  end
  PREP --> RELEASE
~~~

同一版本不能用不同内容覆盖。内容更新时应使用新版本；发布通过 `expectedVersion` 比较当前活动指针，避免两次发布互相覆盖。这类似带版本号的乐观锁，和“文件已经上传成功”是不同的完成条件。回滚可以切换到已有的有效版本，不需要就地改写旧版资料。

样例有一个方便本地接入的启动导入入口：配置 `mds.knowledge.doc-path` 后，`MdsKnowledgeConfiguration.bootstrap` 会连续执行 `stageDocx` 和 `publish`。因此，下文带 `-DocPath` 的启动命令会影响活动知识版本，并非只检查文件。首次发布的空 `expected-version` 表示没有预期的旧活动版本；后续切版应填写当前活动版本。文档路径为空时，启动不执行这次导入发布。

> [!DETAILS] 探针通过，为什么还需要问题集？
> 探针用于检查某个来源是否能按约定检索到，不代表所有中文问法、表格问题或跨章节问题都能回答。默认探针文本是 `Equipment`，应结合真实资料配置。
>
> 验收知识时，至少准备几个已有明确答案的问题、一个资料没有记载的问题，以及不同主体可见范围不同的问题。分别查看检索片段和最终回答，才能区分“没找到资料”和“模型没有正确使用资料”。发布仓库与超时边界见[RAG 运行与发布](/docs/concepts/rag-operations/)。

### 在线检索先确定身份，再找证据

知识问答使用的 `Reader(tenant, subject)` 来自服务端可信 OIDC 身份。租户与主体不是让模型填的参数，也不是前端传一个过滤条件就能替换。存储层先限定活动版本与可见范围，再检索相关片段，不能先检索所有资料、等答案生成后再隐藏越权来源。

文档可配置主体可见性；留空主体表示租户内共享资料，仍受租户范围限制。这套文档授权和 MDS 业务对象 ACL 各自检查：能看设计文档，不代表能读任何设备；能查某台设备，也不意味着可以读全部内部资料。

检索默认 `top-k=5`、`similarity-threshold=0.35`，后处理默认 `min-score=0.35`、`max-documents=5`。前两项控制向量检索候选，后两项再次约束交给模型的证据。5 是数量上限，不保证每次有 5 段结果；0.35 是相似度门槛，不是“答案有 35% 把握”，更不证明内容与问题充分相关。

`MdsKnowledgeQa` 用 `AgentRag.cited(...).withPostProcessors(postProcessors)` 接入授权检索。后处理完成后，剩余片段按顺序编号；回答器对包含这些资料的最终输入检查上下文预算，再生成答案。

历史会传给回答器，但当前样例没有配置专门把含糊追问改写成独立检索问题的 Query Transformer。“那它呢”适合验证会话指代，却不一定是好的检索问题。做文档联调时，先使用“Equipment 与 Machine Recipe 的关联规则”这类明确问法；需要支持省略式知识追问时，应专门验证改写与检索链路，不能只确认模型收到了历史。

### 有引用的答案怎样成为可交付结果

`MdsKnowledgeQa` 要求模型输出结构化状态和答案。下面仅用于说明响应协议，实际结论必须由本轮真实证据支持：

~~~json
{
  "status": "GROUNDED",
  "answer": "根据设计文档，……。[1]"
}
~~~

MDS 允许模型返回 `NO_EVIDENCE` 和空答案，因此不用 `AgentRag.grounded(...)` 对整段 JSON 强制核验引用。样例把 `AgentRag.requireDocuments()` 放在过滤之后；有资料时先解码 `status`，只对 `GROUNDED` 的 `answer` 调用 `CitationVerifier.project(raw, decodedBody, mapper)`，确认至少有一条有效引用且没有非法编号后才公开结果。核验复用原始证据，不需要重建 `Answer`。历史轮次用独立的 `MdsTurn` 表达，会话过期、批量删除和业务查询编排仍由 MDS 管理。

页面拿到的参考信息包括 `citationIndex`、`sourceId`、`headingPath` 和 `snippet`；摘要片段最多 180 字符。内部路径和租户元数据不会直接作为引用表格公开。引用使读者可以回到依据，但编号有效并不证明每个结论都被原文支持，也不证明设计文档仍符合当前业务实现；这些仍需用问题集和人工审阅检查。

遇到“答不出来”时，要区分三个位置：

| 发生位置 | 当前行为 | 对排查的含义 |
| --- | --- | --- |
| 授权检索为空，或后处理过滤完全部片段 | 返回 `KNOWLEDGE_NO_EVIDENCE`，不调用知识回答模型 | 查发布版本、身份范围、问题表述、切片与阈值；Planner 可能已经调用过 |
| 资料进入模型，但模型返回 `NO_EVIDENCE` | 返回证据不足提示 | 检查资料是否真能回答，以及模型如何使用证据 |
| 模型遗漏、伪造引用或未通过引用核验 | 以 `KNOWLEDGE_CITATION_INVALID` 拦截成功输出 | 检查生成内容与引用协议，不能降级成交付无依据答案 |

这样，RAG 才形成完整流程：资料不是只要“搜到一些”就算成功，答案也不是只要“带个 [1]”就可以交付。

## 对用户是一项能力，后端可能要读多个接口

回到第二轮的配方关联，`equipment.recipe.overview` 可以把设备与配方关联整理为统一结果。`flow.step.overview` 则围绕流程及其步骤组织读取。它们是 Java 中预先定义的组合查询，模型选择一个能力后，由 `MdsQueries` 按固定关系和约束执行，模型不在这条路径里自由决定循环次数或临时拼出 API。

这种设计适合业务关系稳定的场景：先读父对象，再校验关联对象与响应，最后形成公开投影。它也要求后端考虑整单期限、调用数量、响应大小和异常传播。当前组合查询期限默认 20 秒；页面只显示前几行，不能证明后端读取量已经有界。任一步拒绝、超时或畸形响应，应按契约失败，不能把权限错误伪装成“没有数据”。

新增只读能力时，可以沿“问题 → 契约 → 执行 → 投影”完成一条闭环：先确定用户问法、对象与标识规则，在 `MdsQueries` 实现有界读取及响应校验，再在 `MdsCapabilityCatalog` 注册参数、能力说明和摘要，最后配置账号授权并验证错误路径。不要只增加一段 Prompt；也不要在 Controller 里再维护一份独立能力列表。详细接入步骤由[能力契约参考](/docs/reference/mds-capabilities/)维护。

## 怎样运行和验证 {#怎样运行和验证}

### 先用测试理解行为，再接真实依赖

在仓库根目录使用 JDK 25 运行确定性测试：

~~~powershell
. ./scripts/use-jdk25.ps1
mvn -B -ntp -pl samples/mds-assistant -am test
~~~

测试适合回答“代码是否守住了约定”。例如 `MdsKnowledgeQaTest` 覆盖空检索不调用知识模型、低分过滤、历史传递和引用失败；会话测试检查隔离与并发；业务查询测试检查提案和执行边界。测试通过不代表真实 OIDC、MDS、Embedding 或聊天模型已经可用，需要环境而跳过的用例也不能算联调成功。

真实模型还会遇到否定、改口、歧义、追问和缺参。接上模型后，按[语义评测指南](/docs/samples/mds-assistant-evals/)单独检查理解效果。Java 能阻止越界执行，不保证模型每次都选中语义上最合适的能力。

### 按依赖关系准备环境

先按[数据库指南](/docs/reference/database/)准备 PostgreSQL，通过 `config/database.properties` 和私有 `.local/database.properties` 提供连接；RAG 还需要 pgvector。聊天模型通过 `MDS_OLLAMA_URL` 和 `MDS_OLLAMA_MODEL` 配置，默认模型名为 `qwen3:1.7b`；知识问答另需准备前文的 Embedding 模型。

接着配置 `MDS_BASE_URL`、MaxKey issuer、两个客户端的 JWKS、client ID/secret、桥接密钥 `MDS_SSO_BRIDGE_KEY`，以及账号能力映射。这些凭据来自实际部署，不在教程中使用虚构值代替。完整属性名与默认值查 [application.yml](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/resources/application.yml)，业务凭据和回调接线查[MDS 部署参考](/docs/reference/mds-mcp-deployment/)。

有现成配置和 DOCX 时，可以使用启动脚本。下面命令会启用知识库，并尝试导入、发布指定文档；私有配置中的租户、主体、版本和预期旧版本需提前准备：

~~~powershell
./scripts/start-mds-rag.ps1 -Build -ConfigPath .local/mds-rag/knowledge.properties -ApplicationConfigPath .local/mds-rag/application.properties -DocPath '<已准备的设计文档.docx>'
~~~

若已有发布好的知识，可省略 `-DocPath` 运行；脚本会显式传入空文档路径，跳过这次导入发布。脚本不会代建 OIDC、账号映射或业务授权。应用默认绑定本机 8095，管理端口 9095；Secure Cookie 默认开启，HTTPS、反向代理和回调地址需与部署一致。

> [!DETAILS] 知识配置分别影响哪一步？
> | 属性 | 当前默认 | 调整时关注 |
> | --- | --- | --- |
> | `mds.knowledge.enabled` | `false` | 是否装配知识存储、问答角色和目录入口 |
> | `spring.ai.ollama.embedding.model` / `mds.knowledge.embedding-dimensions` | `bge-m3` / 1024 | 入库与检索 profile、向量存储兼容性 |
> | `mds.knowledge.top-k` / `similarity-threshold` | 5 / 0.35 | 检索候选数与相似度门槛 |
> | `mds.knowledge.min-score` / `max-documents` | 0.35 / 5 | 后处理后交给模型的证据 |
> | `mds.knowledge.tenant` / `doc-subject` | issuer / 空 | 文档所属租户与主体可见范围 |
> | `mds.knowledge.version` / `expected-version` | `v1` / 空 | 新版资料及发布的并发约束 |
>
> 表内简写的后半属性同属 `mds.knowledge` 前缀。每片 512 Token、重叠预算 64 Token 是当前 Java 装配值，这个样例没有对应的 YAML 切片参数。阈值和数量应结合自己的资料验证，不能照默认值推定效果。

### 用一段连续对话验收

完成登录并准备真实编号后，先问指定设备的基础资料，核对页面数据和 MDS 原页面；再追问它的配方关联，检查是否沿用了正确对象；接着换一个明确设备，确认当前问题能覆盖旧目标。这样可以同时观察提案、指代和实际读取。

启用知识库后，再问资料明确记载的概念问题，检查回答、章节路径和片段是否对应。随后问一个资料没记载的问题，应该得到证据不足，而不是编造规则；换成没有相应资料权限的账号，还要确认检索范围符合授权。这些情况分别验证业务事实、语言理解、检索质量与资料隔离，不能只看聊天框有没有文字。

## 页面交付与排错：怎样知道一轮真正完成

登录后通过 `POST /api/conversations` 创建会话，再向 `POST /api/chat` 提交 `message` 和 `conversationId`。MDS 的 SSE 先发 `start`；成功后发 `mds-result` 和 `complete`；澄清、不支持或证据不足走 `mds-notice`；失败走安全 `error`。这是完整结果准备好后的结构化交付，不是逐字流出业务答案。

业务成功时，`mds-result` 带业务投影；知识成功时，同一个事件承载公开引用数据，`complete` 提供最终答案。正常 Web 装配会先把完整问题和回答追加到会话，再返回成功事件。会话追加检查 generation 和 revision，两个请求同时基于同一份历史执行时，后提交者可能得到 `CONVERSATION_CONFLICT`；前端应恢复已提交历史后再重试，避免把两个分支当作一段连续对话。

排错可以从“理解是否正确 → 是否获准读取 → 是否拿到有效数据或证据 → 是否通过提交与交付”逐层确认。`MdsWeb` 的审计与指标围绕请求 ID、意图、能力、来源、结果数、耗时与结局展开，便于把页面的一轮操作对到后端；上下文预算诊断还会记录估算输入与限制。审计保存失败会记录告警，因此日志、指标和持久审计仍需结合部署验证，不能只依赖一处记录推断全过程。

> [!DETAILS] 常见错误与第一检查点
> | 现象 | 从哪里检查 |
> | --- | --- |
> | 登录重定向或 401 | issuer、客户端、回调、Cookie 与代理配置 |
> | `BUSINESS_PERMISSION_DENIED` | 账号映射、能力授权、当前用户凭据与 MDS ACL |
> | `QUERY_CLARIFY` | 缺标识、多个目标、历史指代不唯一或不合契约的参数 |
> | `QUERY_SCOPE_DENIED` | 当前未开放的全局查询 |
> | `QUERY_UNSUPPORTED` | 写操作、目录外能力或未启用知识问答 |
> | 目录预算报错或 `context budget exceeded` | 区分目录局部预算与模型最终输入预算 |
> | `KNOWLEDGE_NO_EVIDENCE` | 活动版本、主体可见范围、检索片段、过滤门槛与模型状态 |
> | `KNOWLEDGE_CITATION_INVALID` | 答案引用与本轮证据的对应关系 |
> | `CONVERSATION_CONFLICT` | 同会话并发与客户端恢复已提交历史 |

## 带着问题读源码

想看“一句话怎样进入系统”，从 [MdsWeb](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsWeb.java) 的 `/api/chat` 进入，跟到 [MdsBusinessQuery](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java) 的意图分支，再看 [MdsAssistant](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java) 怎样装配模型、历史和预算。沿 `equipment.master` 继续读 [MdsCapabilityCatalog](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java)、[MdsQueries](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java) 与 [MdsSessions](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsSessions.java)，就能把目录、执行与凭据对应起来。

想看“资料怎样变成有引用的回答”，先读同目录的 [MdsKnowledgeConfiguration](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsKnowledgeConfiguration.java) 和 [PgMdsKnowledgeStore](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/PgMdsKnowledgeStore.java)，理解 DOCX、切片、版本和发布；再读 [MdsKnowledgeQa](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsKnowledgeQa.java) 的检索、预算、结构化状态和引用核验。会话保存与并发规则则在 [JdbcMdsConversationStore](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/JdbcMdsConversationStore.java)。阅读时用前面的连续对话对照每个入口，比从头记住全部类名更容易形成完整认识。

外部 Agent 通过 MCP 使用这些业务能力时，按[MDS MCP 部署](/docs/reference/mds-mcp-deployment/)单独启用并授权。MCP 默认关闭，Web 的查询提案和 MCP 工具调用是两个入口；共用业务契约有助于保持一致，但 Web 可用不表示所有能力已通过 MCP 暴露。
