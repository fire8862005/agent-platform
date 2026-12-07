# 站点维护约定

- 文档唯一来源及参考资料约定见 [项目约定](../AGENTS.md)；直接编辑 content/ 中对应 Markdown。
- 使用 Hugo + OINK v1.9.0，遵循 https://oink.pgsty.com/skill.zh.md；复用主题组件，不修改模块缓存。
- 架构图数据在 site/data/architecture/modules.json，通过 scripts/render_architecture.py 生成明暗 SVG；每个 Maven 模块须有独立正文与图示。
- 自有站点代码仅含绘图/检查脚本、SVG、assets/css/project.css 和部署工作流；内部记录不进入站点内容或导航。
- baseURL 保持 /agent-platform/。交付前运行绘图一致性、文档链接和生产构建检查；public/、resources/、缓存和构建锁不提交。
