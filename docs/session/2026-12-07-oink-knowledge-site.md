# OINK 知识库 · 2026-12-07

## 当前维护方式

- 用户明确要求只在站点维护知识库；唯一正文为 site/content/，首页数据为 site/data/home/zh.yaml。
- 已移除 docs/ 的 34 份重复正文、目录副本与同步脚本、映射清单。仓库和 10 个模块 README 只保留入口；8 份样例使用说明迁入站点 docs/samples/，原 README 只链接正文。
- docs/ 只保留内部待办、会话记录与验证证据，不进入读者导航。原始测试日志、JSON、补丁和历史计数未改写；Markdown 中的正文链接已修复。
- 架构为一张总览图和十张模块图，均提供明暗 SVG。绘图数据在 site/data/architecture/modules.json，脚本 scripts/render_architecture.py；其余交互使用 OINK 原生组件。
- 正文已按当前源码修正 Runtime 路由、SSE 订阅、ToolResultPolicy、事件通知、会话/任务提交、公共 PG、41 项 MDS 目录及 RAG 超时等边界。审查与核对过程不进入站点。
- 站点固定 Hugo 0.171.1、Go 1.27.4、OINK v1.9.0。site/README.md 包含预览与构建命令；直接编辑站点即可，无正文同步步骤。

## 检查与发布状态

- scripts/check_docs.py 检查唯一正文、仓库链接、Maven 模块与架构图覆盖，以及九场景验收清单的站点入口；CI 直接检查并构建站点。
- 既有业务验证：九类场景 756 项、专项 484 项通过，详见 knowledge-audit.md。本次只迁移文档与入口配置，未改业务代码，不重复运行 Maven 测试。
- 仓库已设为 public，Pages Source 已设为 GitHub Actions。目标地址 https://fire8862005.github.io/agent-platform/ 。
- 用户已授权整理提交、推送至 GitHub 并触发 Pages 发布；发布使用 main 分支工作流，部署结果以对应 GitHub Actions 运行记录为准。

## 本次迁移验证

- 42 篇迁移内容的 157 个代码块逐块一致；删除 37 份重复正文、目录与同步文件。
- 52 个站点内容文件、63 份生产 HTML 的链接、锚点、搜索、LLMS 与导航输出检查通过；24 份架构 SVG 重建一致，Hugo 生产构建无告警。
- 九场景验收清单指向站点正文，--list 正常；本次 101 个文本文件通过 encoding_guard --check-question-runs。
- 浏览器确认样例正文、页面排版与编辑入口；编辑链接直接指向 site/content/，页面无横向溢出。预览服务重启后监听 1314，本轮会话为 46444。

## 发布前收尾

- 项目根 AGENTS.md 明确站点是项目参考资料，知识库正文仅在 site/content/ 维护，实际行为以当前代码为准。
- 维护说明迁入站点 reference/site-maintenance/，site/README.md 只留入口；根 README 优先链接线上知识库。
- 发布前已获取远程状态：origin/main 与当前代码基线相同，仓库 public，Pages 使用 GitHub Actions；工作流引用的 Actions 标签均存在。
