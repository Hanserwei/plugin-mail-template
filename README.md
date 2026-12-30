# plugin-mail-template

Halo 2.28.1 邮件模板插件重写版，当前处于 **Phase 1 工程与契约评审**。

- [设计方案与升级策略](docs/rewrite-design.md)涵盖按语言接管旧模板、隔离试发和服务端预览。
- [OpenAPI 3.1 设计稿](docs/console-api.yaml)保留原 Console 路径与操作标识。
- 现有 JAR 仅提供插件入口、角色模板与只读 Console 外壳。尚未接入业务接口、迁移或发送流程。插件 ID 与旧版相同，请勿覆盖生产实例。

## 本地验证

使用 JDK 21、Node.js 24 和 pnpm 12.29.0。Gradle Wrapper 为 9.9.4。根工程构建会按锁文件安装 UI 依赖并把 ESM 产物放到 JAR 的 `ui/` 目录。

```bash
./gradlew test
(
  cd ui
  pnpm install --frozen-lockfile
  pnpm type-check && pnpm test:unit && pnpm build
)
./gradlew build
```

Java 单测覆盖插件清单、角色范围、OpenAPI 操作、旧模板识别和稳定命名。Vitest 使用 Vue 服务端渲染检查 Console 路由、权限声明和多语言外壳。运行时验收见设计文档第 5 节。

许可协议为 [GPL-3.0](LICENSE)。
