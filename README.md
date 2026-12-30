# plugin-mail-template

Halo 2.28.1 邮件模板插件重写版，已完成 **Phase 2 后端及 MCP 集成**。

- [设计方案与升级策略](docs/rewrite-design.md)涵盖按语言接管旧模板、隔离试发和服务端预览。
- [OpenAPI 3.1 契约](docs/console-api.yaml)保留原 Console 路径与操作标识。
- Console 目前只读展示系统变量。模板管理、预览、试发和 JSON 备份已可通过 Console API 调用。可选 MCP Server 1.x 提供八个工具。
- 插件 ID 与旧版相同。升级前请备份完整通知模板并停止旧版写入。verify 权限允许向自定义邮箱试发草稿，请只授予可信用户。

## 本地验证

使用 JDK 21、Node.js 24 和 pnpm 12.29.0。Gradle Wrapper 为 9.9.4。根工程构建会按锁文件安装 UI 依赖并把 ESM 产物放到 JAR 的 `ui/` 目录。

```bash
./gradlew check
(
  cd ui
  pnpm install --frozen-lockfile
  pnpm type-check && pnpm test:unit && pnpm build
)
./gradlew build
```

JUnit 5 测试覆盖服务、协调器、渲染校验、HTTP 契约、MCP 权限和本地 SMTP 投递。Vitest 检查路由、多语言和变量目录。真实环境验收见设计文档第 7 节。

许可协议为 [GPL-3.0](LICENSE)。
