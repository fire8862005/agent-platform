# MDS 结构化提案改造记录（2026-12-05）

本轮按 ub-mode 完成“LLM 理解语言、代码验证确定性约束”的本地实现替换。在已有未提交路由改造上继续，保留无关变更；未提交或推送整个工作区，也未删除仍在使用的其他工作树。

## 变更

- 删除 MdsTurnContext、原文 QueryRequirement、写操作/公式正则与词法路由全部类型；不提供旧提案适配。
- 提案新增显式 scope、page、reason 和 CLARIFY；拒绝缺失范围、定向缺参、非法分页、未知 JSON 字段、未注册或超出本次目录的能力、Schema/领域格式不符。
- 增加当前映射账号的 mds.query-capabilities 授权，默认拒绝；Schema 与授权均在签发凭据前执行。MDS 仍负责当前用户的数据权限，失败不换身份。
- 全局能力允许集合当前为空：尚无可验证的服务端分页契约，不能用返回后截断代替有界读取。GLOBAL 提案分页合法后仍返回 QUERY_SCOPE_DENIED。
- 流程定向查询把 processId 下推到上游；Oracle Text 等上游故障不得用全量读取绕过。
- 新增独立 32 项语义评测及生产消息模板导出。只完成数据与评分器验证，**默认本地 Ollama 服务不可达（无环境覆盖），未运行真实模型，不报告新协议语义正确率**。

## 验证

最终 Maven 9 模块构建与格式检查通过：436 项记录 / 428 通过 / 8 按环境条件跳过 / 0 失败 / 0 错误；前端 7/7。完整统计见 [test-summary.json](test-summary.json)，主要运行证据随本目录保留。所有运行产物写入 samples/mds-assistant/target/llm-proposal-refactor-20261205，不访问或写入受保护数据仓。

先红证据：test-red.log 的 2 项测试分别复现多余参数被忽略、代码复判历史；filter-red.log 复现定向 HTTP 载荷发送空 processId。test-second.log 的首批 58 项通过，test-refined.log 的结构/查询定向 64 项通过。中途编译迁移与旧载荷断言失败保留在 test-first.log、test-all-first.log，不作为最终成功记录。

静态质量限定在本次重写业务入口与授权类：crapper --no-coverage 显示最高 CC=9；coverage/CRAP=N/A。dryer 0.8 阈值无重复候选。mutator 实际执行缺少对象检查的 2 个变异体，2 个均检出；其余扫描点未执行，不代表全仓变异得分。

源码范围、删除项与指纹见 [source-verification.json](source-verification.json)；全局 encoding_guard --check-question-runs 检查 34 项通过；工具按扩展名跳过 8 项 JSONL/日志，另对全部 42 项执行严格 UTF-8 解码、BOM 与替换字符检查通过。git diff --check 通过。范围含源码、配置、文档、评测与本轮验证记录。[操作及原因](action-log.json)逐项记录了本轮主要操作。

## 重放

~~~powershell
$env:JAVA_HOME='C:\Users\roggie\.jdks\temurin-25.0.4.1'
$env:PATH=$env:JAVA_HOME+'\bin;'+$env:PATH
mvn -B -ntp -o -pl samples/mds-assistant -am test spring-javaformat:validate
node --test samples/mds-assistant/src/test/js/app.test.js
python samples/mds-assistant/evals/evaluate.py --validate-only
~~~

真实模型评测按 [evals 说明](../../../site/content/docs/samples/mds-assistant-evals.md)执行。原文引用位置只证明某段文本存在，不证明模型理解了否定或转折。旧 capability-routing-* 矩阵与驱动是历史档案，依赖已删除 API，不参与当前回归。
