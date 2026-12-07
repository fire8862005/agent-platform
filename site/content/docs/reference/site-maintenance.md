---
title: 站点维护
description: 文档编辑、本地预览与 Pages 发布的项目参考资料。
weight: 80
---

本文是项目参考资料。直接编辑 site/content/ 中的正文，首页数据位于 site/data/home/zh.yaml；README 仅提供入口。

使用 Hugo 0.171.1 + Go 1.27.4 + OINK v1.9.0。架构图数据在 site/data/architecture/modules.json，修改后运行 python scripts/render_architecture.py 生成 SVG。

## 本地预览

在 site/ 下运行：

~~~shell
hugo server --bind 127.0.0.1 --port 1314 --disableFastRender
~~~

打开 http://127.0.0.1:1314/agent-platform/。

## 构建检查

在仓库根目录运行，确认 hugo 与 go 可用：

~~~powershell
python scripts/render_architecture.py --check
python scripts/check_docs.py
$env:GOWORK = 'off'
$env:HUGO_MODULE_WORKSPACE = 'off'
Remove-Item Env:HUGO_MODULE_REPLACEMENTS -ErrorAction SilentlyContinue
hugo --source site --cleanDestinationDir --gc --minify --environment production --printPathWarnings --panicOnWarning
python scripts/check_site.py
~~~

## 发布

GitHub Pages 使用 .github/workflows/knowledge-site.yml 构建，main 的相关变更会触发发布。默认地址为 https://fire8862005.github.io/agent-platform/ ，无需自有域名。
