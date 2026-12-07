---
title: "结构化提案设计"
description: "MDS 模型理解、确定性校验与服务端授权契约。"
weight: 40
---

MDS 使用六字段结构化提案。模型负责理解意图和对象，服务端负责严格解析、范围、预算、授权及只读执行。这是 MDS 应用协议，普通 Agent 按自身业务定义协议。



## 职责与数据流

1. JDBC 按已认证身份提供最近 10 轮会话，用户原文和历史直接进入 LLM。
2. LLM 理解能力、对象、否定、转折、忽略、格式修饰、历史指代和查询范围，返回唯一结构化提案。含糊时返回 CLARIFY，写操作或目录外请求返回 UNSUPPORTED。
3. 代码验证提案结构、注册和本次目录白名单、参数 Schema、对象标识的领域格式、显式范围与预算；之后验证账号能力授权，最后延迟获取当前用户 MDS 凭据并执行固定只读 handler。
4. 成功才保存对话。结构、范围、授权失败均不签发凭据、不调用业务 API、不保存成功轮次。审计可以记录失败元数据。

能力目录及执行白名单由可信配置或结构化授权决定，不能根据问题关键词扩大执行范围。

## 提案协议

所有字段显式输出，按严格 Schema 解析，字段不得隐式省略：

~~~json
{
  "intent": "BUSINESS_QUERY",
  "capability": "equipment.master",
  "arguments": {"ident": "EQ1"},
  "scope": "TARGETED",
  "page": null,
  "reason": null
}
~~~

| intent | capability / arguments | scope / page | 处理 |
| --- | --- | --- | --- |
| BUSINESS_QUERY | 已注册且在本次目录内；参数符合 Schema | TARGETED；ident 必须非空；page=null | 验证账号授权后执行 |
| BUSINESS_QUERY | 全局提案不得夹带定向参数 | GLOBAL；显式 offset/limit | 先验证分页，再按当前策略拒绝全局执行 |
| CAPABILITY_DISCOVERY | assistant.capabilities / {} | NONE / null | 返回目录；不调用 MDS |
| KNOWLEDGE_QA | knowledge.qa / {} | NONE / null | 仅启用知识能力并提供可信 Reader 时检索 |
| CLARIFY | null / {}；reason 非空 | NONE / null | QUERY_CLARIFY；无业务调用 |
| UNSUPPORTED | null / {} | NONE / null | QUERY_UNSUPPORTED；无业务调用 |

原始模型输出由 MdsProposalProtocol 在托管调用内严格解析；生产和评测共用 mds-proposal-schema.json 及协议反例。六字段必须显式存在；未知/重复键、非字符串或 null 参数、非整数分页和尾随内容均拒绝，不做隐式强转或 JSON 修复。参数先由 BusinessQueryCatalog 校验 Schema 与未知字段并 strip，再执行装配时注入的领域约束，最后授权、签发凭据；Planner 与 MCP 共用此顺序。

参数只在边界解析和验证；代码不填补 ident，不从历史重新找对象，不根据原文改写能力或纠正模型。对象 ID、版本、命名空间以及 objectType 枚举是确定性领域格式约束，可以验证；“用户说的是哪个对象”是模型任务。

## 范围与执行预算

定向提案即使省略 ident，也保持定向并失败，绝不能转成全局。定向提案不得携带分页。流程列表、历史版本与部署状态查询把 processId 发给 MDS，再精确过滤响应，禁止先把请求改成空条件后读取全集。

GLOBAL 提案必须显式携带 page：offset 0..1000，limit 1..20；缺字段、越界或混入定向参数均拒绝，不默认、不截断、不扩大。**当前允许全局执行的能力集合为空**：现有列表接口没有已验证的服务端分页与有界读取契约；返回后 limit(20) 只限制显示，不能作为执行预算证明。已注册能力的 GLOBAL 提案均返回 QUERY_SCOPE_DENIED，不签发凭据。equipment.list 及其无界列表 HTTP 适配已从现役路径删除；flow.latest 仅按指定流程 ID 查询。模型 Prompt、能力发现和首页引导保持相同的定向能力边界。

未来开放全局必须同时交付：能力显式允许全局、当前账号获授权、服务端分页/数量/超时预算、上游数据权限证明及对应行为测试；如业务要求用户确认，应从经过认证的结构化交互中取得确认，而不能匹配“确认”“所有”等词。当前不引入空壳确认流程或未经证实的分页请求字段。

能力目录完整渲染，MDS_PLANNER_MAX_CAPABILITY_TOKENS 默认 6000；超过预算直接拒绝，不转词法或静默裁剪。MDS_PLANNER_CONTEXT_WINDOW 默认 8192，预留 384 个输出 Token 与 512 个余量，系统指令、目录、历史、当前问题合并预算。现有 HTTP 超时、组合整单 deadline 与投影数量限制继续生效。

## 用户和数据授权

Web 层传入服务端的 authorize 回调，模型不能提供或替换。MdsSessions 先核对可信 OIDC 身份及 MDS 账号映射，再检查 mds.query-capabilities 中该 MDS 账号的具体能力 ID。缺少配置默认拒绝；不支持通配符。

~~~yaml
mds:
  query-capabilities:
    auditor:
      - equipment.master
      - flow.detail
      - flow.step.overview
~~~

账号级能力授权不会替代行、工厂或对象权限。上游请求仍使用当前用户的会话与既有业务权限码，MDS 必须在数据查询阶段强制自己的 ACL；401/403 整单失败，不换管理员、不回退其他数据源。当前本地测试不能代替目标 MDS/MaxKey 的权限验收。能力发现不兑换凭据；知识问答继续使用服务端 Reader 的租户/主体过滤。

## 验证分工

代码测试只检查提案结构、意图/能力字段一致性、注册与本次白名单、Schema、领域格式、范围、预算、授权顺序及失败无副作用。Mock 返回一个提案并执行成功，不能证明模型理解自然语言正确。

否定/转折、忽略目标、格式修饰、历史指代、对象类型、能力区别与全局意图使用真实模型评测。评测集和运行说明位于 samples/mds-assistant/evals；必须记录模型、提示与目录输入、原始输出和逐项结果。未运行真实模型时，只能报告评测资产已校验，不能报告语义质量已通过。

若以后提案增加原文引用位置，代码最多验证范围合法且该位置文本确实存在；这不证明模型理解了否定、转折或引用对象的角色，也不授权扩大查询范围。


## 实现入口

MdsAssistant、MdsProposalProtocol、MdsBusinessQuery、MdsCapabilityCatalog、MdsSessions、MdsWeb 与 MdsQueries。新增能力参考[能力接入指南](/docs/reference/mds-capabilities/)，MCP 发布参考[部署与联调](/docs/reference/mds-mcp-deployment/)。
