---
title: "MDS MCP 部署"
description: "最小工具暴露与目标环境联调清单。"
weight: 60
---

MDS 助手的业务能力目录与 MCP 工具暴露集分别管理。当前 MCP 默认关闭；需要开放时，由应用显式选择最小工具集合。业务能力的标识、参数和组合计划见[能力指南](/docs/reference/mds-capabilities/)，模型提案见[查询协议](/docs/reference/proposal-design/)。

## 工具暴露与执行边界

- 通过 MdsCapabilityCatalog.Assembly 复用目录、固定查询计划与公开投影。工具列表与 tools/call 使用同一份启动时冻结的 exposed scope。
- 在工具专属参数解析和 Schema 校验前先拒绝未登记、未暴露的 tool ID。获准工具继续经过参数、领域约束、scope 和执行器检查，之后才解析当前用户凭据。
- 工具只接收固定业务参数，不暴露任意 URL、class、transaction、权限码或计划图。
- Web 的账号能力配置与 MCP 的入口准入分别负责各自入口；下游 MDS 始终按当前用户重新执行接口与数据权限检查。
- 当前最小暴露集为 equipment.master 与 flow.step.overview。后续扩展逐项确认业务价值、真实 API、参数、权限、投影、调用上限和整单期限，不按底层交易数批量生成工具。

## 配置入口

~~~yaml
mds:
  mcp:
    enabled: true
    exposed-capabilities:
      - equipment.master
      - flow.step.overview
spring:
  ai:
    mcp:
      server:
        enabled: true
~~~

这只是显式启用和最小暴露示意；认证模式、可信 issuer、audience、资源与凭据 broker 仍按应用配置完整设置。通用认证与凭据桥接接线见[MCP 服务适配模块](/docs/architecture/modules/mcp-adapter/)。

## 部署检查清单

| 范围 | 要确认的行为 |
| --- | --- |
| 默认关闭与白名单 | 未启用时不装配业务工具；启动拒绝空白、未知 ID；tools/list 与调用面同源 |
| 入站身份 | HTTPS、可信 issuer、正确 audience 和所需 scope；匿名与过期身份被拒绝 |
| 当前用户凭据 | 按用户从可信 broker 取得短期凭据；撤销、过期和资源不匹配拒绝，无共享账号回退 |
| 下游权限 | 显式 MPERM_OP_ID；Utility 独立授权；允许、拒绝和数据范围与当前用户一致 |
| 组合完整性 | 父缺失短路；任一子步骤拒绝、超时、业务错误或畸形响应均整单失败 |
| 读取与展示预算 | 完整关联集先校验；明确单批、调用数、deadline、响应大小与投影行数 |
| 并发与隔离 | 多用户不共享凭据或上下文；执行中的过期竞态按真实 broker 行为确认 |
| 公开交付 | 错误脱敏；日志和指标不泄漏 token、权限头和原始业务响应 |
| 跨入口一致性 | Web 入口获准后，使用同一用户对照 MCP 的下游 ACL、投影和失败语义 |

真实身份、真实模型理解质量与确定性执行契约分别验证。旧协议下的历史成功次数不能用于宣称当前环境已上线；部署推进状态统一维护在[TODO](https://github.com/fire8862005/agent-platform/blob/main/docs/todo.md#stage-0-mcp-目标环境验收)。

## 联调入口

- [通用 MCP 场景](/docs/scenarios/09-mcp-client-and-adapter/)说明客户端、服务端与可信身份的组合方式。
- [历史联调证据](https://github.com/fire8862005/agent-platform/tree/main/docs/validation/mds-stage0-retest-2026-12-04)保留已有环境记录；当前部署使用上表逐项确认。
- [能力接入指南](/docs/reference/mds-capabilities/)维护当前注册能力和扩展规则。
