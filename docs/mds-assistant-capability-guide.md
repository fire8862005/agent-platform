# MDS 助手能力扩展

新增查询能力时，按能力目录、MDS 适配、结果展示和行为测试逐层接入。Planner 只负责提出目录中已有的 `capability + arguments`，真实权限和数据仍由 MDS 当前用户会话决定。

## 代码位置

- `MdsCapabilityCatalog` 集中定义能力 ID、说明、参数格式和路由提示，并按流程、主数据、CPO 归类。
- `MdsQueries` 调用 MDS 只读接口，将响应投影为助手自己的结果记录。HTTP 路径和请求字段只在适配层定义。
- 跨接口查询在 `MdsQueries` 中定义固定执行计划，逐步调用已有适配方法，并在组装阶段关联真实返回值。
- `MdsBusinessQuery` 负责调用 planner、校验提案、拒绝不支持或不完整的问题，以及生成面向用户的简短答复。
- `app.js` 按稳定的 `capability` 和 `displayMode` 展示表格或详情。业务查询记录保持明确字段，不让页面依赖原始 MDS JSON。
- `MdsQueriesTest` 验证接口路径、认证凭据、请求参数、投影字段和组合结果。`MdsBusinessQueryTest` 验证 planner 路由及提案边界。

## 单项查询

1. 从 MDS endpoint、权限注解、请求 DTO 和 service 实现确认接口及可见字段。
2. 在 `MdsQueries` 中新增只读适配方法和结果记录，校验返回标识与请求一致。
3. 在 `MdsCapabilityCatalog` 对应业务分组注册能力 ID、业务说明、必填参数和路由提示，并绑定适配方法。
4. 在结果页面按新的 capability 展示投影字段。
5. 添加接口行为测试和 planner 路由测试。

## 组合查询

1. 先确定用户问题需要哪些 MDS 接口及每一步依赖的真实字段。
2. 在 `MdsQueries` 定义固定 `BusinessQueryPlanExecutor.Plan`，每一步复用单项适配方法。
3. 组装时仅按 MDS 返回的业务标识关联结果。缺失的关联记录应保留原业务行并明确留空，不能补造数据。
4. 在 `MdsCapabilityCatalog` 注册组合能力，并提供能说明跨接口关系的路由提示。
5. 测试每个接口调用、凭据传递、关联结果、空结果和未匹配记录，再验证 planner 能选中该能力。

新增能力不能只改路由提示或前端文案。只有真实 MDS 接口及其权限路径已核实、响应经过适配并有对应测试后，才应出现在 planner 目录中。
