# 邮件模板重写设计 · Halo 2.28.1

**2.0.0** 提供 Console 工作台、服务端草稿预览和按语言对比，支持按权限访问 HTTP 与可选的 MCP 接口。接口参数见 [OpenAPI 3.1](console-api.yaml)，真实 Halo 实例验收见第 7 节。

核对版本为 [Halo v2.28.1](https://github.com/halo-dev/halo/tree/v2.28.1/) 的 `800cb339` 和[旧插件](https://github.com/Hanserwei/plugin-mail-template/tree/3194bfc5bb035a63d5a5e1480b6a51fc2ec245d7)的 `3194bfc5`。通知类名均相对于 [Halo notification 源码目录](https://github.com/halo-dev/halo/tree/v2.28.1/application/src/main/java/run/halo/app/notification/)。开发服务器指向 2.28.1，编译用插件 BOM 和 UI 的最低兼容版本 2.28.0。

## 1. 升级边界与 Console 契约

保留插件 ID `plugin-mail-template`、ToolsRoot 下的 `/mail-template`、路由名 `MailTemplate` 和三个既有角色名。Java 根包为 `io.github.hanserwei.mailtemplate`。移除上游独立试发别名及其授权。旧客户端统一使用以下前缀，路径里的 `{reasonTypeName}` 为 URL 编码后的 `ReasonType.metadata.name`。

```text
/apis/console.api.mail-template.halo.run/v1alpha1
```

| 操作 | 权限后缀 | 成功响应 |
| --- | --- | --- |
| GET /mailtemplates | view | 200，保留 page、size、total、items。默认第 1 页，每页 20，最大 100 |
| GET /mailtemplates/{reasonTypeName} | view | 200，保留 reasonType、template、customized，并返回 ETag |
| GET /mailtemplatebundles | view | 200，下载 JSON 覆盖备份 |
| POST /mailtemplatebundles | manage | 200，返回 imported |
| GET /system-properties | view | 200，items 内保留 name、type、description |
| PUT /mailtemplates/{reasonTypeName} | manage | 200，重读后的详情。至少提交一个字段 |
| DELETE /mailtemplates/{reasonTypeName} | manage | 204，无响应体 |
| POST /mailtemplates/{reasonTypeName}/validate | manage | 200，`{"valid":true}` |
| POST /mailtemplates/{reasonTypeName}/preview | manage | 200，渲染结果与来源。见第 4 节 |
| POST /mailtemplates/{reasonTypeName}/verify-send | verify | 200，无响应体，见第 3 节 |

- UI 权限为 `plugin:mail-template:<后缀>`。沿用 `mail-template-role-view`、`mail-template-role-manage`、`mail-template-role-verify`。后两者依赖 view，彼此独立。Halo 按 [RoleTemplate](../src/main/resources/extensions/role-template.yaml) 对资源和子资源鉴权。插件不自行计算角色继承、通配符或策略匹配。
- 路由要求 view。编辑、保存、还原、导入、校验、预览需要 manage。试发草稿和已保存模板都需要 verify。授权 verify 即允许投递到指定的单个外部地址，管理员应只分配给可信用户。
- Console 文案跟随 Halo 组件语言。工作台使用宿主提供的 `@halo-dev/design-tokens` 亮色与暗色变量。Console 语言切换不改邮件选择键。
- PUT 和 validate 接受扁平 JSON 草稿，字段为 `title`、`rawBody`、`htmlBody`、`language`。省略即继承，正文允许空字符串清空。显式 null、非字符串、未知字段、空白标题或语言返回 400。validate 与 preview 允许 `{}`，PUT 拒绝 `{}`。validate 和 PUT 的模板错误返回 400，预览和试发的渲染错误返回 422。预览另接受 `variables` 和 `includeFooter`，试发另接受 `variables` 和 `recipient`。
- [OpenAPI 3.1](console-api.yaml) 保留原 operationId。WebFlux `CustomEndpoint` 注册到 `mailTemplateApis` 分组。文档中的 `x-halo-ui-permission` 标明对应的 UI 权限。HTTP 鉴权由 Halo 的资源和子资源规则执行。

## 2. 覆盖键、选中规则与数据保全

### 2.1 物理资源与逻辑键

继续使用 Halo 的 [NotificationTemplate](https://github.com/halo-dev/halo/blob/v2.28.1/api/src/main/java/run/halo/app/core/extension/notification/NotificationTemplate.java)。同一通知可能被邮件以外的渠道使用，保存会影响匹配该模板的真实通知。逻辑键是 `(spec.reasonSelector.reasonType, spec.reasonSelector.language)`。换语言相当于选择另一条记录，永不移动或覆盖原语言。

| 场景 | 约定 |
| --- | --- |
| 老记录 | 仅当名称精确等于 `template-one-<selector.reasonType>`、选择器有效且未进入删除流程才识别。取记录本身的语言，历史空值和空白映射为 `default` |
| 新记录 | `template-v2-` 后接 SHA-256 摘要前 24 字节的小写十六进制。输入是原因名 UTF-8、一个零字节、语言键 UTF-8。两段均禁止 NUL，总名称长 60 |
| 所有权 | 新建时写入 `mail-template.halo.run/managed-by=plugin-mail-template` 标签。写入前同时核对名称、完整选择器和归属，不能仅凭前缀或摘要接管。旧版无标签时仅走上面的精确兼容分支，已有其他所有者则停止 |
| 示例 | `(login-email-code, zh_CN)` 的新名称为 `template-v2-2401f114ee20e0012dd2db787e0bde1a3d2736004281a1c0`。旧名 `template-one-login-email-code` 若指定 zh_CN，只占用这个键，仍可新增 en 和 default |

命名与旧记录识别已固化到 [OverrideKey](../src/main/java/io/github/hanserwei/mailtemplate/contract/OverrideKey.java)。API 使用 Halo 的存储键，例如 `default`、`zh`、`zh_CN`、`en_US-POSIX`。新建时只接受 Halo 可产生的键。站点语言标签 `zh-CN` 经 Locale 解析对应 `zh_CN`。历史记录若原本就写成 `zh-CN`，仍按原文单独展示和导出，提示真实通知可能选不中。不能静默与 `zh_CN` 合并或改写。

### 2.2 先算 Halo 会发什么，再识别谁拥有它

1. `ReasonType` 以 `listBy` 和 `notDeleting()` 分页，按创建时间、名称倒序稳定排序。按名称查单项使用 `fetch`。模板查 [SchemeInitializer](https://github.com/halo-dev/halo/blob/v2.28.1/application/src/main/java/run/halo/app/infra/SchemeInitializer.java) 已注册的 `spec.reasonSelector.reasonType` 等值索引，使用 `listAll(NotificationTemplate.class, options, Sort.unsorted())`。列表页可对本页原因做有界的 in 查询。语言分组只发生在索引已缩小的结果内，不假定存在语言索引。删除中资源排除在可编辑候选外，写前再按名称检查占位。
2. `DefaultNotificationCenter.getLocaleFromSubscriber` 当前使用站点 basic.language，缺失时用 JVM 默认 Locale。插件通过公开的 ConfigMap API 读 `system-default` 与 `system` 的 basic，按核心合并语义处理缺省和显式 null，使用 Jackson 3 与 `SystemSetting.Basic.useSystemLocale()`。不读取浏览器语言来模拟投递。
3. `ReasonNotificationTemplateSelectorImpl` 以原始语言字符串分组，空白键归 default，每组取 `metadata.creationTimestamp` 最大的一份。它没有插件优先级，也没有按名称排序。`ReactiveExtensionClientImpl.update` 会保留原创建时间，单纯更新旧覆盖不能抢回优先级。
4. 未指定语言时严格复现 `LanguageUtils.computeLangFromLocale` 和核心的**字符串逆序**查找。候选有 default、语言、有地区时的 `语言_地区`、有变体时的 `语言_地区-变体`。常见顺序为 `zh_CN → zh → default`。对 `ar`，逆序后 default 会排在 ar 前，不能把“最具体优先”写死。脚本标识不单独产生候选。创建时间并列时沿用无排序结果的首项，并标记冲突，禁止自动改写。核心选择器没有显式删除过滤，删除收敛期间提示状态，避免承诺即时切换。
5. 显式指定语言用于编辑或模拟。先找该键，再用较宽的语言键和 default 补齐缺失的基础内容。显式 default 只找 default。响应中 `targetLanguage` 表示操作目标，`sourceLanguage` 表示内容来源。PUT 在目标键创建新副本，不回写回退来源。无参数 PUT 沿用当前生效模板的键。详情无可用模板返回 404，列表保留空行。

`customized` 继续描述所选内容是否来自本插件。新增 `availableLanguages` 和目标键的 `overrideState`，区分 none、legacy、managed、shadowed、conflict 和 recovering。当基础模板后来居上时，详情额外返回 `savedOverride` 供比较和导出，明确展示哪份在生效。任何返回值都要移除历史恢复注解和内部快照，避免把其他语言的备份嵌入响应。

列表和详情包含 `customizedLanguages`，列出该通知类型下有自定义记录的语言，便于筛选非站点语言的覆盖。单条 GET 和 PUT 还返回不带元数据的 `defaultTemplate`，只含语言、标题和两种正文。按目标语言的显式回退顺序查找，排除插件保留记录和无效记录，取首个可用语言中创建时间最新的一份。语言键 `default` 自身也可能有自定义记录，因此不能直接读取它作为 Diff 基线。列表不附带基线正文。没有基础模板时对比面板明确提示缺失。

### 2.3 升级、接管与还原

**首次升级不批量写入。** 启动按归属标签和工作标签检查已接管的覆盖和中断操作，处理 Halo 在插件启动前安装的新基础模板。未接管的旧记录不会在启动时批量改写。切换版本前备份完整资源，停止旧插件的写入及协调器。普通读取只盘点，不修改基础模板。

| 同一逻辑键的现状 | 读取与下一次显式操作 |
| --- | --- |
| 仅有有效旧覆盖 | 直接读取旧名。首次保存按原名、原版本就地更新并补上归属标签，保留未修改的正文、原标签和注解。无需生成第二份覆盖 |
| 旧覆盖在另一语言 | 保留旧资源，为新键单独创建 v2。并发创建只有一方成功，另一方重读并返回 409 |
| 仅有有效 v2 | 检查归属和键后按版本更新。创建或更新后重新读取，确认落盘内容和实际选中项 |
| 覆盖被新基础模板遮住 | 报 shadowed，保留覆盖原文，普通 PUT 返回 409。新基础模板事件触发协调器按语言保护自定义内容 |
| 同键新旧并存、归属不明、同名异键、数据残缺或时间并列 | 报 conflict，保存和还原均返回 409。保留各份原文供比对，绝不按前缀清理 |
| 旧记录删除中、迁移未完或快照待核对 | 报 recovering，409，待重读确认。不能把删除中的名字视作空闲 |

- **并发控制**。详情 ETag 纳入原因、目标键、实际来源和已保存覆盖的名字及版本。新 Console 在 PUT 和 DELETE 带 `If-Match`，过期返回 412。旧调用不带头时仍在服务端重新获取资源并用 `metadata.version` 乐观写入，版本冲突返回 409。此兼容模式不能发现旧客户端在读取与提交之间的所有过时编辑。创建冲突不切换成覆盖更新。
- **还原**。显式 `DELETE ?language=zh_CN` 只针对该键的自有覆盖，禁止删除回退来源或第三方模板。无目标覆盖幂等返回 204。旧调用未带语言时，仅有一个自有键就还原该键，多个键返回 409 并要求选择。无基础模板可回退时保留最后一份内容并报冲突。记录明确还原意图后按版本删除，等待资源消失再确认有效模板，避免重启后旧快照复活。
- **旧版未完成事务**。按原因索引检查各语言基础模板的 `mail-template.halo.run/pending-override` 及 `mail-template.halo.run/override-restore-requested`。后者表示明确还原，优先阻止复活。若只有快照且未明确还原，或数据损坏，保留原始记录并冻结相关写入，待管理员核对。普通读取不执行恢复。响应剔除内部标记和快照。
- **升级保护**。协调器在对应语言的自有记录上按版本登记 `rotation`，包含操作 ID、源名、源版本、创建时间和内容摘要。临时副本名称为该键的 v2 名加 `-r`。核对副本已持久化、实际胜出且原记录仍符合预期后，才按版本退役原记录。等该名字释放，再从副本重建原名。回读确认其生效后退役临时副本并清除标记。重启通过 `reconciling=true` 标签续办。任一时刻至少保有一份完整内容。版本、时间或内容冲突时保留现场。旧版还原标记只作用于旧名及其恢复副本。新还原标在对应语言的覆盖自身，与保存和升级保护竞争同一版本。正在交接时普通写入返回 409，客户端需重读。
- **回滚旧插件**。先停止新写入，导出多语言增量，核对旧名、快照和用户还原意图。旧插件只认识单个旧名，不能直接管理 v2。恢复升级前备份时另存增量，按键比较后再决定采用哪份内容。禁止以卸载或批量清空通知资源代替回滚。

## 3. verify-send 彻底脱离订阅生命周期

### 3.1 竞态发生在哪里

旧版 `MailTemplateServiceImpl.emitVerifyNotification` 用 `Mono.usingWhen` 包裹订阅、发布和退订。订阅者是 `UserIdentity.anonymousWithEmail(email)`，subject 也以该身份构造。成功、失败和取消都可能触发按条件退订。

| 源码 | 对试发的影响 |
| --- | --- |
| [DefaultNotificationCenter](https://github.com/halo-dev/halo/blob/v2.28.1/application/src/main/java/run/halo/app/notification/DefaultNotificationCenter.java) | subscribe 先按相同 subscriber 和 interest 删除再创建。notify 之后才解析接收者和渠道。渲染时还需要按订阅名读取退订链接，部分发送异常会被记录并吞掉 |
| [DefaultNotificationReasonEmitter](https://github.com/halo-dev/halo/blob/v2.28.1/application/src/main/java/run/halo/app/notification/DefaultNotificationReasonEmitter.java) | emit 校验并创建 Reason 就完成。此时没有任何消费或 SMTP 回执 |
| [NotificationTrigger](https://github.com/halo-dev/halo/blob/v2.28.1/application/src/main/java/run/halo/app/notification/NotificationTrigger.java) | 异步协调器读取 Reason，处理 triggered 标记，调用通知中心并清理 Reason。它可能在旧版清理订阅之后才开始工作 |
| [DefaultNotificationSender](https://github.com/halo-dev/halo/blob/v2.28.1/application/src/main/java/run/halo/app/notification/DefaultNotificationSender.java) | 再次排队，另一个 worker 执行 notifier。即使观察到 Reason 消失也不能断言邮件投递成功 |
| [EmailNotifier](https://github.com/halo-dev/halo/blob/v2.28.1/application/src/main/java/run/halo/app/notification/EmailNotifier.java) | 发件配置禁用或收件人无法解析时可能空完成。向非空正文追加页脚，再用 Spring Mail 在 boundedElastic 上投递 |
| [TransientEmailNotificationCoordinator](https://github.com/halo-dev/halo/blob/v2.28.1/application/src/main/java/run/halo/app/notification/TransientEmailNotificationCoordinator.java) | 按 (reasonType, subscriber) 在单实例内协调发布与清理。发布等待同键操作，清理遇忙跳过，保护范围不包含后续邮件投递 |
| [TransientEmailSubscriptionCleanupTask](https://github.com/halo-dev/halo/blob/v2.28.1/application/src/main/java/run/halo/app/notification/TransientEmailSubscriptionCleanupTask.java) | 仅回收四类核心一次性邮件订阅。核对快照截止时间、匿名邮箱身份、User subject、空表达式和 finalizer，并在协调区内重读，按 subject 索引检查同类型待处理 Reason，再按版本删除 |

两种独立故障都需要消除。试发可能先替换正在使用的认证订阅，也可能在触发器消费前退订而漏发。若此时另一请求刚重建同键订阅，旧请求的清理还可能删除新订阅。`RecipientResolverImpl` 还会处理通配和表达式订阅，单独换一个 subject 不能保证仅自己收件。

**四类受保护的真实通知**包括 `email-verification`、`login-email-code`、`sudo-email-code`、`reset-password-by-email`。分别核对了 EmailVerificationServiceImpl、InMemoryEmailCodeService、EmailSudoVerificationProvider、EmailPasswordRecoveryServiceImpl 的发布路径。核心协调器与夜间任务只负责各自的真实流程。插件对所有原因类型一律禁止创建、更新、查询或清理试发订阅，禁止发布 Reason、触发认证服务、写站内通知或调用其他通知渠道。无延时退订、轮询清理或失败后回退发布。

### 3.2 选定方案与可用 API

走独立的点对点邮件投递。复用 Halo API 已暴露的 Spring Mail 和 Thymeleaf 依赖，以及核心的模板选择、模型字段和 MIME 约定。试发与预览共享同一受限渲染服务。

```text
POST /mailtemplates/{reasonTypeName}/verify-send
  → Halo verify 鉴权 → 当前用户及单一收件地址 → 限流
  → 选择已保存内容或合并草稿 → 合并模拟变量 → 受限渲染
  → 检查默认邮件渠道与发件配置 → 只投递给指定收件人 → 等待 SMTP 调用返回
```

**为什么划在这一层。** `NotificationTemplateRender`、`EmailSenderHelper`、`NotifierConfigStore` 和具体的 `EmailNotifier` 属于 Halo application 模块。[插件 API](https://github.com/halo-dev/halo/tree/v2.28.1/api/src/main/java/run/halo/app/notification/) 虽公开 `ReactiveNotifier`，但 2.28.1 的 `NotificationContext.senderConfig` 仍绑定第二代 Jackson 节点。直接构造该上下文不符合本项目 JSON 约束。也不能用核心 verify-connection 端点发送自定义内容，它发送固定连通性文案。插件不依赖 application JAR，不反射调用内部实现。只用 Jackson 3 绑定自有数据。

1. **收件人**。无请求体的 POST 可选 `?language=`。也可以在 JSON 中提供单个 `recipient` 邮箱，不接收抄送、密送或发件配置。缺省地址取当前用户已验证的邮箱。投递前复核用户有效性和收件地址。只有服务器端投递适配器能读取发件配置。
2. **内容**。提供任意一个标题或正文字段就按草稿渲染，未提交字段沿用来源模板。只发送已保存内容时，显式语言必须有精确匹配。使用虚构身份、`DEMO-CODE` 和 `https://example.invalid/reset` 等样例，允许指定模拟变量，不调用认证服务。标题添加 `[模板测试]`，正文提示“仅为样例”。拒绝带换行的主题。
3. **配置适配**。限定核心 `default-email-notifier` 描述符和 `halo-email-notifier`，用公开的 ExtensionGetter 确认邮件扩展已启用。仅投递适配器按 [DefaultNotifierConfigStore](https://github.com/halo-dev/halo/blob/v2.28.1/application/src/main/java/run/halo/app/notification/DefaultNotifierConfigStore.java) 的固定存储约定，服务端读取 `notifier-setting-secret` 中 `default-email-notifier.json` 的 sender，绑定到私有配置对象。严格检查 enable、主机、端口、发件身份和加密方式。不得由调用方选择配置项，不复制到插件存储、响应、模板模型、异常或日志。核心此处没有稳定的插件 SPI，适配器需单独做 2.28.1 集成测试。格式变化、缺失或禁用时返回 503，禁止尝试其他渠道。
4. **投递**。遵循 [EmailSenderHelperImpl](https://github.com/halo-dev/halo/blob/v2.28.1/application/src/main/java/run/halo/app/notification/EmailSenderHelperImpl.java) 的发件人及显示名回退规则。以 JavaMailSenderImpl 和 MimeMessageHelper 生成 UTF-8 文本及 HTML，保持既有 SSL、STARTTLS 或明确配置的传输模式，禁止静默降级。只设单一 To。配置连接、读写超时，用 `Mono.fromCallable` 在专用有界调度器投递，WebFlux 请求线程不阻塞。成功才返回 200 空体。200 表示 SMTP 调用已成功返回，不保证进收件箱。
5. **失败与取消**。每实例每用户 10 秒最多一次，全局最多 4 个 SMTP 工作线程。邮箱缺失或未验证返回 400，无模板 404，状态不确定 409，模板或样例不可渲染 422，超限 429，SMTP 拒绝 502，配置不可用 503，超时 504。投递开始后取消或超时可能已有邮件提交，明确标为结果未知，不自动重试。在阻塞工作实际结束前不释放该发送占用的并发名额。日志限请求 ID、原因、语言、耗时和结果码。

## 4. 服务端实时预览

`POST /apis/console.api.mail-template.halo.run/v1alpha1/mailtemplates/{reasonTypeName}/preview` 使用 JSON 请求与响应，RBAC 为 `mailtemplates/preview` 的 create。示例假设站点标题为“示例站点”，当前原因只有 default 基础模板。

```http
POST /apis/console.api.mail-template.halo.run/v1alpha1/mailtemplates/login-email-code/preview
Content-Type: application/json

{
  "language": "zh_CN",
  "title": "登录确认 · [(${site.title})]",
  "htmlBody": "<p>示例验证码 <b th:text=\"${code}\"></b></p>",
  "rawBody": "示例验证码 [(${code})]"
}
```

```http
HTTP/1.1 200 OK
Content-Type: application/json
Cache-Control: no-store

{
  "targetLanguage": "zh_CN",
  "sourceLanguage": "default",
  "sourceName": "template-login-email-code",
  "sourceVersion": 17,
  "renderedTitle": "登录确认 · 示例站点",
  "renderedHtmlBody": "<p>示例验证码 <b>DEMO-CODE</b></p>",
  "renderedRawBody": "示例验证码 DEMO-CODE",
  "warnings": ["LANGUAGE_FALLBACK"]
}
```

### 4.1 渲染边界

1. 用 Jackson 3 读取对象并校验原始字段类型。按第 2 节选择基础模板，在独立副本上按字段合并。标题最多 10,000 字符，正文各最多 524,288 字符。对请求字节、渲染输出、深度、耗时和并发另设上限。全程只读，不保存模板、不读发件配置、不发送通知。
2. 根据 `ReasonType.spec.properties` 生成确定性的字符串、布尔值、数值、数组和对象样例。四个认证原因用固定的无效示例值。服务端保留 `site.{title,subtitle,logo,url}`、`subscriber.{id,displayName}`、`unsubscribeUrl`，拒绝变量覆盖。站点基本信息来自公开配置字段，外部地址按 `ExternalUrlSupplier.getRaw()` 处理。订阅者为虚构身份，链接指向 example.invalid。仅使用值对象，不向表达式提供容器、请求对象或用户实体。
3. 与 [DefaultNotificationTemplateRender](https://github.com/halo-dev/halo/blob/v2.28.1/application/src/main/java/run/halo/app/notification/DefaultNotificationTemplateRender.java) 对齐字符串模板和 JVM Locale，分别渲染 title、rawBody、htmlBody，缺省正文按空串。传入 `includeFooter: true` 可在非空 HTML 中附加模拟退订页脚。试发的测试标记由适配器单独添加。validate、preview、保存前校验、试发共用相同的候选构造和渲染规则。
4. **服务端模板执行受限**。草稿视为不可信输入。采用允许列表解析模板结构与表达式，限制为声明的属性访问、文字、条件、拼接和必要的内联语法。只为受支持的节点生成可执行模板，拒绝未识别的处理器与表达式。禁用任意方法和类型访问、Bean 访问、动态模板解析、外部片段、预处理和递归。原始 HTML 插值只接受清理后的允许字段。不能直接将草稿交给无限制的 SpringTemplateEngine，也不能只靠字符串黑名单。用核心八份模板做兼容性样本。旧模板超出子集时保留原文与导出能力，明确报告位置，禁止自动改写、执行或静默降级。
5. 同步模板处理切到有界工作线程，限制任务队列和渲染输出。响应取消只用于减少过期工作，不能作为终止 CPU 任务的唯一保证。浏览器输入防抖约 300 ms，切换原因或语言时取消旧请求，用每次请求独立的 `AbortSignal` 忽略过期响应。只在无任何授权的 sandbox iframe 中使用清理后的 srcdoc，加入禁止脚本、表单和外部网络请求的 CSP，去掉跳转、远程资源与事件处理器。标题、纯文本和错误用文本节点显示。禁止把返回的 HTML 直接写入 Console DOM。

### 4.2 错误与验收

预览错误使用 `application/problem+json`，同时返回 `Cache-Control: no-store`。参数错误 400，未登录 401，禁止访问 403，原因或基础模板缺失 404，来源冲突 409，请求或输出过大 413，渲染失败 422，限流 429，渲染超时或队列不可用 503。错误可包含字段名与从 1 开始的行列号，不回传堆栈、模板原文或内部路径。

```json
{
  "status": 422,
  "title": "模板表达式无法解析",
  "code": "TEMPLATE_EXPRESSION_INVALID",
  "field": "htmlBody",
  "line": 4,
  "column": 12
}
```

## 5. 备份与迁移

使用同一 Console 前缀下的 `GET /mailtemplatebundles` 导出自定义覆盖。将原 JSON 提交给目标实例的 `POST /mailtemplatebundles`。单个请求最多 500 条、8 MiB。导出不含发件配置、系统基础模板或内部事务注解。备份完整 Halo 实例时仍须另外保存资源元数据和未完成事务。示例文件如下。

```json
{
  "apiVersion": "mail-template.halo.run/v1",
  "items": [
    {
      "reasonTypeName": "login-email-code",
      "language": "en",
      "title": "Sign in",
      "htmlBody": "<b th:text=\"${code}\"></b>",
      "rawBody": "Code [(${code})]"
    }
  ]
}
```

导入先校验版本、重复键、目标原因和全部模板内容，再从具体语言到 default 逐项创建或更新。不会删除文件中未列出的键。单条写入采用版本检查，跨条目没有事务保证。若遇并发冲突，已经完成的写入仍保留，请重读目标站点后核对差异。旧版非规范语言可原样导出，只允许对已有该语言的旧记录原地更新。

## 6. MCP 工具

可选依赖为 [Halo MCP Server 1.x](https://github.com/halo-dev/plugin-mcp-server/blob/v1.5.0/dev/dev.md)。网关先检查密钥白名单。插件再从响应式安全上下文取得密钥所有者，通过 User 检查账号可用性，通过 RoleService 查询当前角色和继承后的权限。每项授权同时核对角色模板名和精确 UI 权限。缺少上下文、角色、权限或查询异常时拒绝执行。忽略密钥认证令牌自带的超级角色。

| 权限 | 本地工具名 |
| --- | --- |
| plugin:mail-template:view | `list_system_properties`、`list_mail_templates`、`get_mail_template` |
| plugin:mail-template:manage | `update_mail_template`、`restore_mail_template`、`validate_mail_template`、`preview_mail_template` |
| plugin:mail-template:verify | `verify_mail_template` |

工具使用相同扁平字段。单条工具通过 `reasonTypeName` 选择原因，修改和还原可传 `ifMatch`。以下示例适用于 HTTP 试发请求体。省略 `recipient` 即使用本人邮箱。省略所有内容字段即使用已保存版本。

```json
{
  "language": "default",
  "title": "登录确认 · [(${site.title})]",
  "recipient": "tester@example.invalid",
  "variables": {"code": "DEMO-123"}
}
```

## 7. 集成验收清单

| 范围 | 必须验证的行为 |
| --- | --- |
| 升级 | 空语言、旧名非 default、旧名与 v2 并存、第三方占位、晚创建的基础模板、同时间戳、删除中、旧快照中断和还原标记。升级前后比对名称、版本与标题、纯文本、HTML 原文，启动零写入 |
| 并发 | 同键并发创建、过期 ETag、同键保存与还原交错、不同语言同时写入、迁移各步骤中断重启。冲突不覆盖数据，不自动复活已还原的条目 |
| 选择 | 在 Halo 2.28.1 对照实际选择器，覆盖 zh_CN、en_US、ar、default 与变体。区分站点语言、显式目标和回退来源 |
| 试发 | 四个认证原因逐一与真实发布、延迟消费、核心清理并发。用测试 SMTP 捕获器断言只向指定地址发送一次，既有订阅、待消费 Reason 及真实认证状态保持原状。覆盖禁用、取消、超时和拒收 |
| 预览 | 八份核心模板与旧模板样例、空串清空与省略、字段类型、受限语法、渲染上限、过期响应、iframe 隔离。断言无扩展写入、无发信调用 |
| 权限 | Halo 真机检查 view、manage、verify 的独立组合和无权限直接请求。分别验证页面控件、接口 403、明暗主题和多语言文案 |

### 2.0.0 的可复现验收范围

运行 [集成测试脚本](../scripts/test-halo.sh) 时，测试进程会先核对 Halo 2.28.1 官方 JAR 的摘要。步骤和断言见 [Playwright 与 API 用例](../ui/e2e/halo.mjs)。

- 安装 1.1.5，使用旧版接口在三个语言键上创建四条覆盖，停用后原地升级。逐项比较升级前后完整通知模板资源，检查旧名、版本、时间戳和三项内容，核对全部核心模板的预览和旧内容的导出。
- 在 Chromium 中修改旧版草稿，验证不支持的插值会定位到 HTML。改用转义插值后检查服务端预览、沙箱和 Diff。验证保存沿用旧名，过期的 If-Match 返回 412。新增 en 后无语言还原返回 409，按 default 还原时保留 en，重新导入后五条记录与原导出内容一致。
- 在真实 Halo 授权链上检查无权限、view、view 加 manage、view 加 verify 四种组合。检查禁用邮件渠道、多收件人和速率限制。
- 预置四类认证订阅，分别试发登录、邮箱验证、敏感操作确认和重置密码样例。Mailpit 逐封核对收件人、测试标记和两种 MIME 正文，试发前后对比 Subscription、Reason 和 Notification 资源。实例只绑定回环地址，验收期间关闭定时订阅清理，以便精确比对。测试不发起真实用户认证，不覆盖定时清理与真实认证发布并发的情形。

JUnit 另外覆盖协调器恢复、渲染限制、HTTP 契约、MCP 权限及 SMTP 拒收、超时和取消。Vitest 覆盖工作台状态、独立授权、变量插入、过期响应和预览隔离。上表保留扩展测试场景。
