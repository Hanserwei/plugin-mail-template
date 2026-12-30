# Mail Template · Halo 邮件模板管理

在 Halo 控制台的「工具 → 邮件模板管理」中，按通知类型和语言编辑标题、HTML 和纯文本。可以在保存前校验语法、查看服务端渲染结果、对比默认版本，并向指定邮箱试发样例。

[下载插件](https://github.com/Hanserwei/plugin-mail-template/releases/latest) · [Console API](docs/console-api.yaml) · [选择规则与升级设计](docs/rewrite-design.md) · [CI 验收记录](https://github.com/Hanserwei/plugin-mail-template/actions/workflows/ci.yaml)

## 安装与升级

| 项目 | 兼容性 |
| --- | --- |
| Halo | 2.0.0 要求 Halo **2.28.0 及以上**，编译基线为 2.28.0，实际升级和工作台回归使用 **2.28.1**。请先升级旧版 Halo |
| 邮件渠道 | 试发使用 Halo 默认邮件通知器的 SMTP 发件配置。查看、编辑和预览无需启用发件 |
| MCP | 可选安装 Halo MCP Server 1.x，参见[八个工具及权限](docs/rewrite-design.md#6-mcp-工具) |

在 Releases 下载 `plugin-mail-template-<版本>.jar` 和对应的 `.jar.sha256`，在同一目录运行 `sha256sum -c plugin-mail-template-<版本>.jar.sha256` 校验文件。首次使用时，在「插件」页面上传 JAR 并启用。

**从 1.1.5 升级前，请备份 Halo 数据库和完整的 NotificationTemplate 资源。**

1. 暂停模板编辑，停用旧插件，在原插件上上传新 JAR 升级并启用。插件 ID 仍为 `plugin-mail-template`。
2. 核对已有语言和正文，先导出一份 JSON。符合选择器的 `template-one-*` 记录按原名读取，首次保存时原地更新。新增语言独立保存，不移动旧记录。历史空语言按 `default` 处理。
3. 旧模板若使用超出支持范围的表达式，仍可查看和导出。预览、保存、试发和导入前需修正相关字段。例如 HTML 中的验证码请将 `[(${code})]` 改成 `[[${code}]]` 或 `<b th:text="${code}"></b>`。标题和纯文本仍可用 `[(${code})]`。
4. 遇到来源冲突或恢复中提示，请保留原记录，按[升级与还原规则](docs/rewrite-design.md#23-升级接管与还原)核对。旧版无法管理新增的多语言记录，回滚前需另存升级后的修改。

## 工作台

- **选择语言**。按名称、描述或资源名搜索，筛选已自定义的通知。切换已有语言或新增 `zh_CN`、`en` 等 Halo 语言键。新增时先显示回退内容，保存后创建独立版本。
- **编辑与校验**。输入 `${` 或按 `Ctrl+Space` 补全变量，也可以从「模板变量」复制或插入表达式。语法错误会标出字段和行列。
- **预览与 Diff**。预览在服务端渲染当前草稿，可切换桌面和移动宽度，模拟非系统变量及页脚。预览框禁用脚本、外链和远程图片。Diff 分别展示标题、HTML 和纯文本相对基础模板的变化。
- **保存与还原**。保存会影响使用该模板的实际通知。收到并发冲突提示时先复制草稿，再刷新核对。还原仅移除所选语言的自定义版本，其他语言仍可作为回退来源。
- **测试发送**。可选当前草稿或已保存版本，收件人留空使用本人已验证邮箱。默认使用示例验证码或无效重置链接，邮件标题带 `[模板测试]`。每个用户每 10 秒最多试发一次。成功表示 SMTP 接受了请求，超时后请先查收再决定是否重试。
- **导出与导入**。JSON 备份只包含已保存的自定义模板。单个文件最多 500 条、8 MiB。导入先校验全部条目，再覆盖同通知、同语言的记录，保留其余记录。写入期间发生冲突时可能已有部分条目保存。

| 权限 | 控制台操作 |
| --- | --- |
| `plugin:mail-template:view` | 查看、搜索、切换已有语言、对比、复制变量、导出 |
| `plugin:mail-template:manage` | 编辑、校验、预览、保存、还原、导入 |
| `plugin:mail-template:verify` | 测试发送。在工作台中，试发当前草稿还需要管理权限 |

管理和试发权限相互独立，均依赖查看权限。**试发 API 允许提交草稿并指定单个收件地址，请仅将 verify 授予可信用户。**

### 工作台截图

以下截图来自 Halo 2.28.1 隔离实例，使用虚构站点和示例验证码。

![编辑登录邮件并预览服务端渲染结果](docs/images/preview.png)

<details>
<summary>查看与默认模板的 Diff</summary>

![对比默认邮件与当前草稿的标题和 HTML](docs/images/diff.png)

</details>

**截图占位说明**

移动端预览和试发弹窗预留为 `docs/images/mobile.png` 与 `docs/images/test-send.png`。补图时使用示例数据，隐藏真实邮箱和验证码。下方集成测试会在 `ui/build/acceptance/` 重新生成预览和 Diff 截图。

## 2.0.0 API 变更记录

Console 前缀继续使用 `/apis/console.api.mail-template.halo.run/v1alpha1`，`{name}` 为 URL 编码后的 `ReasonType.metadata.name`。原有七个 Console 操作保留原路径和 operationId，完整请求及错误结构见 [OpenAPI 3.1](docs/console-api.yaml)。

| 操作 | 相对 1.1.5 的变化 |
| --- | --- |
| `GET /mailtemplates`、`GET /mailtemplates/{name}` | 可按 `language` 选择语言。新增语言列表、目标语言、来源语言、自定义语言和覆盖状态。单条响应另含 `defaultTemplate` 和 `ETag` |
| `PUT /mailtemplates/{name}`、`DELETE /mailtemplates/{name}` | 支持 `If-Match`，版本过期返回 412。多语言还原请显式传 `?language=...`，目标不明确返回 409 |
| `POST /mailtemplates/{name}/validate` | 继续接受扁平草稿，语法错误可返回 `field`、`line` 和 `column` |
| `POST /mailtemplates/{name}/preview` | 新增。接受草稿、`variables` 和 `includeFooter`，返回渲染后的三种字段、模板来源和回退提示，不写入或发送 |
| `POST /mailtemplates/{name}/verify-send` | 兼容无请求体调用。新增草稿、语言、模拟变量及 `recipient`。直接等待 SMTP 结果，跳过通知订阅和认证流程 |
| `GET /mailtemplatebundles`、`POST /mailtemplatebundles` | 新增。导出和导入 `mail-template.halo.run/v1` JSON，导入返回 `imported` 数量 |

旧试发别名 `/apis/api.mail.template.kunkunyu.com/v1alpha1/...` 已移除，调用方请改用上述 Console 接口。自建角色请检查新增的 `mailtemplates/preview` 和 `mailtemplatebundles` 授权。

## 构建与回归

需要 JDK 21、Node.js 24 和 pnpm 12.29.0。使用仓库自带的 Gradle Wrapper，构建会按锁文件安装 UI 依赖。

```bash
./gradlew build
./gradlew verifyPluginJar
```

`build` 包含 JUnit、Vitest、Vue 类型检查及 `verifyPluginJar`。第二条命令可单独运行。该任务直接打开 `build/libs/plugin-mail-template-<版本>.jar`，核对根目录 `plugin.yaml`、版本、兼容范围、组件索引、权限和图标，解析 `console/ui-plugin.json`，验证入口、样式和懒加载分包与生产构建一致，并拒绝开发配置、源码映射和重复资源。

### 在本机复现升级

需要 Bash、Git、GitHub CLI、Docker 和 Playwright Chromium。Podman 用户可设置 `CONTAINER_ENGINE=podman`。请在包含旧版提交的完整仓库根目录执行。

```bash
./gradlew build
pnpm --dir ui exec playwright install chromium --only-shell
mkdir -p build/legacy
git archive 3194bfc5bb035a63d5a5e1480b6a51fc2ec245d7 | tar -x -C build/legacy
(cd build/legacy && ./gradlew jar)
gh release download v2.28.1 --repo halo-dev/halo -p halo-2.28.1.jar --dir build
scripts/test-halo.sh build/halo-2.28.1.jar \
  build/legacy/build/libs/plugin-mail-template-1.1.5.jar \
  build/libs/plugin-mail-template-2.0.0.jar
```

脚本核验 Halo JAR 的 SHA-256，启动使用临时 H2 数据库的本机 Halo 和独立的 Mailpit 容器。它通过旧插件写入四条模板，升级后逐条比对，在 Chromium 中操作工作台，并检查四类认证邮件的收件人、正文和通知资源。测试结束后自动清理临时实例。

推送到 `main` 或提交 PR 时，CI 执行构建和上述回归，保存 JAR、校验文件、测试报告与截图。推送与 `gradle.properties` 一致的 `v<版本>` 标签时，CD 复用 CI，校验通过后将同一份 JAR 和 SHA-256 文件发布到 GitHub Releases。

许可协议为 [GPL-3.0](LICENSE)。
