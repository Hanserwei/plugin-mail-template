# plugin-mail-template

[![CI](https://github.com/hanserwei/plugin-mail-template/actions/workflows/ci.yaml/badge.svg)](https://github.com/hanserwei/plugin-mail-template/actions/workflows/ci.yaml)
[![Halo ≥ 2.26.0](https://img.shields.io/badge/Halo-%E2%89%A5%202.26.0-0F1689)](https://github.com/halo-dev/halo)
[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)

Halo 邮件模板管理插件，可查看通知原因对应的有效模板、编辑自定义模板、还原默认模板，并校验模板或向当前用户发送验证通知。

由 [hanserwei](https://github.com/hanserwei) 独立维护，项目地址为 [hanserwei/plugin-mail-template](https://github.com/hanserwei/plugin-mail-template)。使用 **GPL-3.0** 许可证，完整条款见 [LICENSE](LICENSE)。

[下载 Release](https://github.com/hanserwei/plugin-mail-template/releases) · [安装与快速上手](#安装与升级) · [工作原理](#工作原理) · [Console API](#console-api) · [halo-cli](#halo-cli-调用) · [可选 MCP](#mcp-server-集成) · [开发与构建](#开发与构建)

## 功能概览

| 能力 | 使用方式与边界 |
| --- | --- |
| 查看与编辑 | Console 提供模板列表、标题与 HTML 正文编辑；API 还支持纯文本正文和语言，CLI 提供模板导入导出 |
| 自定义覆盖与还原 | 基于有效模板创建覆盖；还原只删除自定义覆盖，保留默认模板；生效结果遵循 Halo 的语言与创建时间规则 |
| 模拟校验 | API / CLI 可校验候选内容，不保存、不发送；保存操作也会先校验 |
| 验证发送 | 显式操作后，使用已保存的有效模板向当前用户邮箱发起通知；Halo 异步处理，需另查实际投递结果 |
| 可选 MCP | 安装 Halo MCP Server 后提供查询、更新、还原与验证发送工具，直接复用模板服务 |

## 工作原理

![邮件模板管理架构：Console 与 CLI 经 Console API、可选 MCP 直接调用模板服务，分为模板覆盖管理、模拟校验与显式验证发送，再交由 Halo 异步通知](docs/images/mail-template.svg)

[查看 PNG](docs/images/mail-template.png) · [查看 SVG](docs/images/mail-template.svg) · [Archify 源文件](docs/images/mail-template.architecture.json)

Console 与 CLI 经 Console API 调用模板服务，可选 MCP 直接复用同一服务。独立 `validate` 只用模拟数据渲染候选内容；Console 的「验证模板」按钮实际调用 `verify-send`，发送已保存的有效模板。**校验通过不等于真实事件可渲染，验证发送返回 HTTP 200 也不等于邮件已投递。**

<details>
<summary>重建图示与导出图片</summary>

图示使用 [Archify](https://github.com/tt-a1i/archify) 3.1.0 生成。源文件固定了取证时的仓库提交及源码范围；更新图示行为时，应同时核对并更新这些证据。在本仓库根目录，将 `ARCHIFY_BIN` 指向所安装版本的 `bin/archify.mjs` 后执行：

```bash
ARCHIFY_BIN=/path/to/archify/bin/archify.mjs
node "$ARCHIFY_BIN" finalize architecture \
  docs/images/mail-template.architecture.json \
  docs/images/mail-template.html \
  --repo-root . --quality showcase \
  --out-dir /tmp/mail-template-archify-review --json
```

浏览器打开生成的 `docs/images/mail-template.html`，在「导出」菜单选择「SVG · 自动」以保留自包含的双主题样式，保存为同目录的 `mail-template.svg`；切换到浅色主题后选择「PNG」，保存为 `mail-template.png`。生成的 HTML 与机器相关的 receipt、日志和截图不纳入仓库；保留源文件及两种静态图片即可重建。更改源文件后再次生成时，给 `--out-dir` 使用新的临时目录。

</details>

## 安装与升级

要求 Halo **2.26.0 或更高版本**。插件 ID 为 `plugin-mail-template`，同一站点只安装一个该 ID 的插件实例。

1. 替换前备份 Halo 数据库、工作目录、现有自定义邮件模板以及正在使用的插件 JAR，并记录当前版本。
2. 下载本仓库 Release 的 JAR，或按下文构建得到 `build/libs/` 中的插件 JAR。
3. 在 Halo 控制台插件管理中，通过本地文件安装/升级上传 JAR，按控制台提示完成替换并启用。不要同时保留两个相同 ID 的插件实例。
4. 在控制台左侧「工具 → 邮件模板管理」检查已有模板，先校验，再按需发送验证通知。

本项目通过 GitHub Release 提供安装包，不使用商店应用 ID。升级可能改变模板数据或行为，不保证可以直接降级；需要回退时，应结合升级前的备份恢复，并确认 Halo 与插件版本兼容。

## Console API

所有新接口的基础路径为：

```text
/apis/console.api.mail-template.halo.run/v1alpha1
```

请求须使用 Halo 登录会话或具备相应权限的访问令牌。`reasonTypeName` 是 `ReasonType.metadata.name`，不是显示名称，也不是 `NotificationTemplate.metadata.name`；请从列表读取，路径段需要进行 URL 编码。

| 方法与相对路径 | 用途 | 成功响应 |
| --- | --- | --- |
| `GET /mailtemplates?page=1&size=20` | 分页查询 | Halo 分页对象 `{page,size,total,items}`，每个 item 为 `{reasonType,template,customized}` |
| `GET /mailtemplates/{reasonTypeName}` | 查询有效模板 | `{reasonType,template,customized}` |
| `PUT /mailtemplates/{reasonTypeName}` | 部分更新模板 | 同查询详情 DTO |
| `DELETE /mailtemplates/{reasonTypeName}` | 删除自定义覆盖、还原默认行为 | HTTP 204，响应体为空 |
| `POST /mailtemplates/{reasonTypeName}/validate` | 校验候选内容，不发送通知 | `{ "valid": true }` |
| `POST /mailtemplates/{reasonTypeName}/verify-send` | 向当前用户发起验证通知 | HTTP 200，响应体为空 |
| `GET /system-properties` | 查询公共模板变量 | `{ "items": [{ "name", "type", "description" }] }` |

权限名称使用冒号：

| 权限 | 操作 |
| --- | --- |
| `plugin:mail-template:view` | 查看模板与系统属性 |
| `plugin:mail-template:manage` | 更新、还原与校验模板 |
| `plugin:mail-template:verify` | 发起验证通知 |

`PUT` 和 `validate` 的 JSON 请求体是平铺字段 `{title?,htmlBody?,rawBody?,language?}`，不是完整的 Halo 扩展资源，也不是 JSON Patch。仅省略的字段保持原值；显式 `null`、未知字段或非字符串值均返回 **HTTP 400**。`htmlBody` 和 `rawBody` 可传空字符串 `""` 以清空对应正文。`validate` 允许空对象 `{}`，表示只验证当前有效模板；`PUT` 拒绝空对象 `{}`，返回 **HTTP 400**。

首次自定义以当前有效默认模板为基础创建名称带 `template-one-` 前缀的覆盖模板。`DELETE` 只删除自定义覆盖，不删除默认模板。还原前请保存需要保留的内容。

有效模板遵循 Halo 的通知选择规则：读取站点语言（缺省使用 JVM Locale），每种模板语言取创建时间最新的一份，再按站点语言、区域及 `default` 回退匹配。修改 `language` 可能使覆盖模板不再匹配站点语言；保存响应会重新查询实际生效模板。若已有其他语言或正在重建的覆盖模板，更新返回 409 并保留原数据；请先导出需要保留的内容，再明确还原后编辑。真正的存储并发冲突同样返回 409，应重新读取后决定是否重试。

旧接口 `POST /apis/api.mail.template.kunkunyu.com/v1alpha1/mailtemplates/{reasonTypeName}/verify-send` 保留兼容；成功返回 **HTTP 200，响应体为空**。新增客户端应使用 Console API。

### 请求与成功响应示例

以下是用于解释契约的最小 fixture，假设站点存在通知原因 `example-reason` 和默认模板 `example-default`；这些名称不是 Halo 内置资源，实际操作须替换为列表返回的名称。资源的 `metadata.creationTimestamp`、`metadata.version` 等由 Halo 追加；示例省略它们，JSON 不代表真实站点的完整响应。自定义模板名也以实际返回值为准。

分页请求：

```http
GET /apis/console.api.mail-template.halo.run/v1alpha1/mailtemplates?page=1&size=20
Accept: application/json
```

分页响应的外层结构如下；`items` 中每个条目都使用与详情相同的 `{reasonType,template,customized}` DTO，详情结构见下一例。空页的精确成功响应示例：

```json
{
  "page": 1,
  "size": 20,
  "total": 0,
  "items": []
}
```

详情请求：

```http
GET /apis/console.api.mail-template.halo.run/v1alpha1/mailtemplates/example-reason
Accept: application/json
```

HTTP 200 成功响应：

```json
{
  "reasonType": {
    "apiVersion": "notification.halo.run/v1alpha1",
    "kind": "ReasonType",
    "metadata": { "name": "example-reason" },
    "spec": {
      "displayName": "示例通知",
      "description": "演示邮件模板接口",
      "properties": []
    }
  },
  "template": {
    "apiVersion": "notification.halo.run/v1alpha1",
    "kind": "NotificationTemplate",
    "metadata": { "name": "example-default" },
    "spec": {
      "reasonSelector": { "reasonType": "example-reason", "language": "default" },
      "template": {
        "title": "示例通知",
        "htmlBody": "<p>示例正文</p>",
        "rawBody": "示例正文"
      }
    }
  },
  "customized": false
}
```

更新请求只传需要修改的字段：

```http
PUT /apis/console.api.mail-template.halo.run/v1alpha1/mailtemplates/example-reason
Content-Type: application/json

{"title":"维护版示例通知"}
```

HTTP 200 成功响应仍为详情 DTO。例如首次创建覆盖后：

```json
{
  "reasonType": {
    "apiVersion": "notification.halo.run/v1alpha1",
    "kind": "ReasonType",
    "metadata": { "name": "example-reason" },
    "spec": {
      "displayName": "示例通知",
      "description": "演示邮件模板接口",
      "properties": []
    }
  },
  "template": {
    "apiVersion": "notification.halo.run/v1alpha1",
    "kind": "NotificationTemplate",
    "metadata": { "name": "template-one-example" },
    "spec": {
      "reasonSelector": { "reasonType": "example-reason", "language": "default" },
      "template": {
        "title": "维护版示例通知",
        "htmlBody": "<p>示例正文</p>",
        "rawBody": "示例正文"
      }
    }
  },
  "customized": true
}
```

校验候选内容的请求与 HTTP 200 响应（不保存、不发送）：

```http
POST /apis/console.api.mail-template.halo.run/v1alpha1/mailtemplates/example-reason/validate
Content-Type: application/json

{"title":"示例通知","htmlBody":"<p>示例正文</p>","rawBody":"示例正文","language":"default"}
```

```json
{"valid":true}
```

还原与验证发送分别使用以下请求。DELETE 成功返回 **HTTP 204，响应体为空**；还原后重新 GET，确认 `customized` 为 `false`、`template` 为当前默认模板。verify-send 成功返回 **HTTP 200，响应体为空**，只表示请求被接受处理，不代表邮件已投递。

```http
DELETE /apis/console.api.mail-template.halo.run/v1alpha1/mailtemplates/example-reason
```

```http
POST /apis/console.api.mail-template.halo.run/v1alpha1/mailtemplates/example-reason/verify-send
```

系统属性请求：

```http
GET /apis/console.api.mail-template.halo.run/v1alpha1/system-properties
Accept: application/json
```

HTTP 200 成功响应形状的最小示例（仅展示一个属性，实际列表以接口为准）：

```json
{
  "items": [
    { "name": "unsubscribeUrl", "type": "string", "description": "取消订阅链接" }
  ]
}
```

### 错误与模板校验限制

| HTTP 状态 | 含义与处理 |
| --- | --- |
| `400` | 请求参数或 JSON 内容无效、模板校验失败，或当前用户缺少验证发送所需的邮箱等信息；按错误信息修改后重试 |
| `403` | 当前身份缺少操作所需权限；检查角色或令牌授权 |
| `404` | 原因类型或操作所需模板不存在；重新查询列表并确认资源名 |
| `409` | 资源更新冲突；重新获取当前详情、核对变更后再提交 |

错误响应由 Halo 统一处理，客户端应检查 HTTP 状态和实际错误内容，不应依赖固定的错误文本。

模板使用 Thymeleaf。校验会基于 `ReasonType.spec.properties` 构造模拟属性，以及模拟 `subscriber`、`site`、`unsubscribeUrl`；它不会加载一次真实业务事件的完整数据。对象属性可能只有空 Map，列表可能只有示例字符串，因此依赖嵌套对象、特定元素或真实数据分支的表达式，可能在模拟数据下失败，或虽通过却在真实通知中失败。校验结果不能证明所有业务场景都可渲染。

验证发送使用当前登录用户的邮箱，需要正确配置 Halo 邮件通知渠道。通知处理是异步的，API 成功不保证 SMTP 接收或最终投递；请结合 Halo 日志、渠道配置和收件箱检查结果，避免连续重复发送。

## halo-cli 调用

安装并配置 [halo-cli](https://github.com/hanserwei/halo-cli) 后，可以使用专用命令。专用访问密钥需要相应的 `mail-templates:read`、`mail-templates:write` 或 `mail-templates:send` 操作范围，同时受所属用户的 Halo 权限约束。

```bash
halo-cli mail-template list --json
halo-cli mail-template get <reason-type-name> --json
halo-cli mail-template properties
halo-cli mail-template export <reason-type-name> --output template.json
halo-cli mail-template update <reason-type-name> --title "示例通知" --html-file notification.html
halo-cli mail-template validate <reason-type-name> --html-file notification.html
halo-cli mail-template import <reason-type-name> --file template.json
```

`<reason-type-name>` 使用列表返回的 `ReasonType.metadata.name`。导入可读取导出的完整模板，也可读取仅包含 `title`、`htmlBody`、`rawBody`、`language` 的 JSON 对象；未提供的字段保持原值。

下面两条命令分别会删除自定义覆盖和向当前用户提交验证邮件，需要显式确认：

```bash
halo-cli mail-template restore <reason-type-name> --yes
halo-cli mail-template verify <reason-type-name> --yes
```

## MCP Server 集成

安装并启用 [Halo MCP Server](https://github.com/halo-dev/plugin-mcp-server) 1.x 后，可在访问密钥设置中开放本插件提供的系统属性查询、模板列表、详情、更新、还原与验证发送工具。MCP 直接复用模板服务；更新时会执行校验，目前没有独立的候选 `validate` 工具，独立校验请使用 Console API 或 CLI。访问密钥仍须具备对应的 Halo 权限；还原会移除自定义覆盖，验证发送会产生真实通知，应在确认目标和意图后调用。

未安装 MCP Server 时，不影响邮件模板插件的其他功能。

## 开发与构建

环境：Java **21**、pnpm **10**（`ui/package.json` 指定 `pnpm@10.33.2`）。[Vite 8 本身](https://vite.dev/guide/)要求 Node.js **20.19+ 或 22.12+**，但当前 `ui/pnpm-lock.yaml` 中的 Babel 8 将完整依赖树的兼容范围收紧为 **22.18+（22.x）或 24.11+**；推荐使用与 CI 一致的最新 **Node.js 24**。Gradle 未配置下载 Node.js，本地构建需自行准备兼容的 Node.js 与 pnpm。

在仓库根目录执行完整构建和测试：

```bash
./gradlew build
```

也可只组装：

```bash
./gradlew assemble
```

插件 JAR 输出到 `build/libs/`，UI 构建产物由 Gradle 打包进插件。

验证开发修改时，可分别运行以下命令：

```bash
# 仓库根目录：Java 测试
./gradlew test

# ui 目录：类型检查及单元测试
pnpm type-check
pnpm test:unit
```

UI 的 `test:unit` 使用 Node.js 自动发现测试；没有测试文件时不代表业务行为已获得测试覆盖。
