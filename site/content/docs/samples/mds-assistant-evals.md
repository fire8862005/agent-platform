---
title: MDS 语义评测：它真的理解问题了吗
description: 用固定问题集区分模型理解效果、提案协议与真实身份联调。
weight: 80
linkTitle: MDS 语义评测
---

> 用户：不要查设备，改查这个流程的步骤。

即使提案 JSON 可以解析，模型仍可能选中被否定的设备。Java 的契约测试能保证执行边界，却不能代替自然语言理解评测。本篇承接[MDS Assistant](/docs/samples/mds-assistant/)，专门检查模型把一句话理解成了什么。

## 先固定问题和预期

`proposals.jsonl` 的 32 项样本覆盖能力区分、对象类型、否定、忽略、格式修饰、历史指代、缺参、写操作和范围。预期检查意图、能力与参数，避免只看模型是否输出一段像样的解释。

当前不开放无界全局查询，“列出所有设备”的预期为 `CLARIFY`，要求用户提供目标；代码仍会拒绝模型实际给出的 `GLOBAL` 提案。澄清文案可变化，但必须说明需要补什么。

## 用生产配置导出提案输入

评测需要与当前生产的 system 和能力目录一致。先用 JDK 25 显式导出 fixture，再检查样本格式，最后调用本地 Ollama 模型：

~~~powershell
mvn -o -pl samples/mds-assistant -am test '-Dtest=MdsPlannerFixtureExportTest' '-Dmds.export-planner-fixture=true' '-Dsurefire.failIfNoSpecifiedTests=false'
python samples/mds-assistant/evals/evaluate.py --validate-only
python samples/mds-assistant/evals/evaluate.py --model qwen3:1.7b
~~~

普通单元测试不会写 fixture；目录变更后需重新导出。运行前确认 Ollama 已准备目标模型，runner 只调用指定 Ollama，不调用 MDS 或会话签发接口。

默认输入是 `target/mds-proposal-eval/planner-fixture.json`，报告保存在样例的 `target/mds-proposal-eval/report.json`。输出路径解析后限制在本样例 target 内，不能写入历史数据仓。

## 看逐项差异，再决定改什么

报告记录模型、输入指纹、固定推理选项、原始输出与逐项差异。先对照问题中的否定、指代和目标，判断是选错能力、参数提取错误，还是不符合提案协议，再决定调整能力描述或问题样本。

推理选项固定为 `temperature=0`、`num_ctx=8192`、`num_predict=384`、`num_thread=4`，每项 HTTP 超时 120 秒。评测失败不会自动放宽超时或执行边界，便于前后结果比较；要扩展问题集，用 `--cases` 指定。

`--validate-only` 仅验证样本格式，明确标记 `model_evaluated=false`。`--predictions` 则评分已有 JSONL，每行包含 id 和 proposal，报告标记 offline；它不能替代本次真实模型运行，缺失、重复、未知结构及解析失败都算失败。

> [!DETAILS] 结构化提案协议如何保持一致
> 生产转换器与评分器共用 src/main/resources/mds-proposal-schema.json，拒绝重复键、缺字段、未知字段、隐式类型转换和尾随 JSON。共用反例为 src/test/resources/mds-proposal-invalid.json，共 21 项，可运行 `python -m unittest discover -s samples/mds-assistant/evals -p test_protocol.py` 检查。
>
> 格式正确只证明协议合法；原文中找到相同字词也不能证明模型理解了否定、转折与指代。执行语义应对照模型输出和预期逐项判断。

## 真实身份和历史，单独联调 {#真实身份与会话开发联调}

模型语义评分不需要真正访问业务数据。要验证 Web 登录、当前用户权限和持久历史，使用另一条 `identity-probe.mjs` 链路，只对隔离的本地测试实例运行。

它读取已有 `target/stage0-fixtures-20261204/fixture-private.json` 测试身份。运行前由本地脚本准备独立数据库与 loopback 18084 计数代理；工具不分发凭据，也不自动配置账号权限。先把 `MDS_IDENTITY_RUN` 显式设置到样例 target 内的独立运行目录，然后从仓库根顺序执行：

~~~powershell
node --test samples/mds-assistant/evals/identity-assertions.test.mjs
node samples/mds-assistant/evals/identity-probe.mjs setup
node samples/mds-assistant/evals/identity-probe.mjs preflight
node samples/mds-assistant/evals/identity-probe.mjs namespace
node samples/mds-assistant/evals/identity-probe.mjs phase1
# 停止该测试实例；仅在 Web 授予 B 两项能力，保留 MDS ACL 与同一测试库，再启动。
node samples/mds-assistant/evals/identity-probe.mjs phase2
# 再重启同一测试实例与数据库。
node samples/mds-assistant/evals/identity-probe.mjs phase3
~~~

各阶段只运行一次。setup 假定独立空库；phase2/phase3 会清空这些测试主体在该库的会话并注销测试登录，不能指向日常实例。报告保留逐项失败并在失败时返回非零，仍要确认所有阶段完整执行。

该联调中，B 的流程组合第二步按当前 ACL 应拒绝，且不保存历史；清空 A 时要保留 B 的两个测试会话，对比 B/C 的完整会话 ID 与历史摘要。这些结果验证的是真实身份、数据访问和持久化，与前面的 32 项语言理解成绩分别判断。
