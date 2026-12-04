# AGENTS.md
## 全程使用中文交路,文档注释优先使用中文(代码,关键词,专业词汇除外)

## 命令

- 必须 JDK 25，构建前 `export JAVA_HOME=$HOME/.jdks/graalvm-jdk-25`（默认 java 是 11）
- 用 `./mvnw`（无全局 mvn）；**必须带数据库 profile**：`-Ph2` / `-Pmysql8` / `-Ppostgresql`
  （提供 `database.type`，否则 `application-@database.type@.properties` 和 jar 名留着未解析占位符）
- 全量测试：`./mvnw -Ph2 test`
- 单测试：`./mvnw -pl ping-system test -Dtest=MenuTest`（无匹配会失败，加 `-Dsurefire.failIfNoSpecifiedTests=false`）
- 打包：`./mvnw -Ph2 -DskipTests package` —— `ping-distribute` 的 `package` 会**真实起应用**导 OpenAPI + process-aot，约 1 分钟
- 首次构建先 `./mvnw -f ping-apt/pom.xml install -DskipTests`（`ping-apt` 不在 reactor，但编译器必需）
- ping-ai 独立运行：`./mvnw -pl ping-ai -Ph2 -Dspring-boot.run.profiles=h2 -Dspring-boot.run.useTestClasspath=true spring-boot:run`
  （H2 是 test scope，必须 `useTestClasspath`；端口 10001，页面 `/ai/index.html`）
- ping-ai 前端（`ping-ai/src/main/js`，assistant-ui + Vite）：`package` 时自动 `npm run build` 三步进 jar，
  无 node 环境加 `-Dping.npm.skip=true` 跳过；手动构建 `cd ping-ai/src/main/js && npm install && npm run build`
- 无 lint/format/CI；验证就靠 `./mvnw -Ph2 test`

## 模块

- reactor：`ping-parent`（→ `ping-product` `ping-system` `ping-captcha` `ping-ai` `ping-ui`）、`ping-common`、`ping-web`、`ping-jpa`、`ping-distribute`
- 已停用（pom 中注释，不参与构建）：`ping-connect` `ping-im` `ping-batch`（`ping-editor` 已删除）
- 独立工程（只能 `-f` 构建）：`ping-apt`、`ping-tool`
- 聚合应用唯一入口：`cn.procsl.ping.app.DistributeApplication`，端口 10000（`ping-ai` 另有自己的启动类 `AgentApplication`，不进聚合）
- 自动配置类登记到 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`（`spring.factories` 是遗留，不读）
- 依赖方向（现状）：`common` ← `web`/`jpa` ← `ui`/`captcha`/`product`/`ai`；`system` 依赖 `captcha`/`ui`；`distribute` 依赖 `product`/`system`/`ui`（不含 `ping-ai`）。`ping-ai` 依赖 `web` + `jpa`（Q3，对话记忆走 JPA），无任何模块依赖它 —— 目标态见下方「架构要求」
- 包名 `cn.procsl.ping.boot.<module>`（`ping-ai` 即 `cn.procsl.ping.boot.ai`，无例外）
- `ping-ai` 已具备 LLM 对话能力（OpenAI 兼容 + WS 流式，见 `ping-ai/doc/AI Agent模块2026-11-25.md`），独立端口 10001，Spring AI **2.1.0**（2.0.0 的 ChunkMerger 丢流式 reasoning；2.1 起基线 Boot 4.2）
- `ping-ai` 前端独立 js 工程 `ping-ai/src/main/js`（assistant-ui 0.10 + React 19 + Vite + Tailwind 4，Q47/Q49，
  不走 ping-ui 抽象组件机制 Q47）；构建产物 `target/dist` 由 pom 复制到 `META-INF/resources/assets/ai/`，
  薄壳 `META-INF/resources/ai/index.html`（vite base `/assets/ai/`，散访 `/ai/index.html`）；
  源码结构 transport/（wsChannel、aiTransport、mediaUploader）+ hooks/ + components/ + app/（Q57）
- **JSON 主栈是 Jackson 3**（`tools.jackson.databind.*`，Spring Boot 4.1.1）；`com.fasterxml.jackson.*`（Jackson 2）
  只是传递依赖、**没有 Spring bean**——注入 ObjectMapper 必须用 `tools.jackson`，受检 `JsonProcessingException`
  不存在（Jackson 3 异常是非受检 `tools.jackson.core.JacksonException`）
- 路径每个 mapping 写全 `/v1/...`；分页 `offset`/`limit` one-indexed；JSON SNAKE_CASE

## 架构要求

**分层与正交**

- 三层：基础层 `ping-common` `ping-web` `ping-jpa` `ping-ui` ← 业务层（`ping-parent` 聚合）← 聚合层 `ping-distribute`
- 依赖单向，同层模块间禁止依赖；业务模块互不依赖，也不得依赖聚合层独占产物

**散/聚打包**

- 散：业务模块独立出可执行 jar；聚：`ping-distribute` 大单体，兼作 GraalVM `-Pnative` 发布
- `mainClass` 由 `ping-apt` 生成 `<Module>Launcher`，`repackage` 自动发现 → **业务模块 pom 不写 `<mainClass>`**；开关 `ping.standalone`（根 pom `false`、`ping-parent` `true`、`ping-distribute` `false`）。现状例外：`ping-ai` 手写了 `<mainClass>`（`cn.procsl.ping.boot.ai.AgentApplication`，2026-11-30 重构前的 `PingAiLauncher` 已删除）
- 业务模块 `src/main` 不得自带 `main`

**构建期产物**

- 统一落 `META-INF/ping/`，运行时只读该固定路径（精确文件名或模块前缀，禁 `**` 目录级通配扫描）
- OpenAPI 打包期按模块生成 `META-INF/ping/openapi-<module>.json`，**运行时作为 UI 组件编译输入读取**（`ping-ui` 的 `OpenApiRepository` 扫描 `openapi-*.json`，`openapi.export=true` 导出进程跳过组件编译）；处理器选项由根 pom 统一注入，模块 pom 不逐个声明

**GraalVM**

- `src/main/java` 禁 `Class.forName(String)`、`setAccessible`、`Proxy.newProxyInstance`（例外：同模块已注册 `RuntimeHintsRegistrar`）
- 可选依赖走 `optional` + `@ConditionalOnClass` 直接类型引用，不用反射绕编译器
- 不支持 GraalVM 的 jar 不进 native 依赖树；native 只由 `ping-distribute -Pnative` 执行
- 用编译期生成替代运行时动态

**配置与前端**

- **配置只用 properties，禁 yaml**
- 前端走**抽象组件**，**否决微前端**；`ping-ui` 是需要前端的模块的公共依赖，机制归 `ping-ui`，业务模块只交 `META-INF/ping/ui/compose.json` 声明（示例见 `ping-system/src/main/resources/META-INF/ping/ui/compose.json`）
- schema 以 `ping-ui` 为准；API 关联用 `openapi://` 协议稳定标识，不用 `@Operation(summary)` 中文文案
- 静态资源进各自 jar `META-INF/resources/<module>/`，薄壳 `<module>/index.html`；散访 `/<module>/index.html`，聚访 `/index.html`，**共用同一渲染器**，node 构建仅在有自定义组件时需要
- 动态加载粒度是**组件**，不是子应用；权限落菜单层 + API 层，**静态资源保持放行**（登录页要可达）

## 领域驱动设计（DDD）

**核心原则**

- **组合优于继承**：减少继承，多用组合
- **职责清晰**：每个类只负责一个明确职责
- **开闭原则**：对扩展开放，对修改关闭
- **异常精炼**：不多不少，报错明确，通过错误消息区分不同错误场景
- **无状态**：组件不依赖 Spring，直接 new 创建，用完即释放，无需一直持有
- **命名规范**：命名清晰一致，避免混乱

## 编译期生成

- `ping-apt` 为 `@Entity` 生成 `<pkg>.repository.XxxRepository` 和 `Xxx_`（`target/generated-sources/annotations`）—— **别手写同名 Repository**
- 资源过滤定界符是 `@...@`（不是 `${}`）
- `build-profile-filter.groovy`：`-P<id>` 只有在存在 `application-<id>.properties|yml` 时才进 `spring.profiles.active`
  —— 日志里大量 `【Profile 过滤警告】` 是正常的；`yml` 分支待按「架构要求」收紧为只认 properties
- `lombok.config`：链式 setter 关、日志字段固定 `log`、`@EqualsAndHashCode` 不用 getter

## 测试

- 数据源是内存 H2，无需外部服务
- **大量测试源整体被注释**（`ping-jpa` 的 6 个 `*Test.java` 全注释，`Tests run: 0` 不是失败）
- 有真实测试的：`ping-system`（7 个）、`ping-product`（2 个），另 `ping-tool` 有 1 个

## 注意

- `Dockerfile`：`openjdk:17` + `ping-distribute-1.0.0.jar`，均已过时
- `.gitmodules`：路径不存在；vendored 源码实际在 `third/`
- Liquibase 只在 `ping-ai` 启用（Q39：建表 + ai_prompt 初始数据，changelog 在 `ping-ai/src/main/resources/db/changelog/`），其余模块 schema 仍由 `ddl-auto=update` 管。**Boot 4 起必须依赖 `spring-boot-starter-liquibase`**——只写 `liquibase-core` 自动配置不注册（静默失效，建表退回 ddl-auto、seed 不进库；验证看库中有无 `DATABASECHANGELOG`）
- Boot **4.2.0 + springdoc 3.2.1**：swagger-core 3.0 起 `ModelResolver` 只接受 Jackson 3 mapper（`tools.jackson.databind.ObjectMapper`）；`RestWebAutoConfiguration.modelResolver` 改为从容器取 Boot 自动配置的 Jackson 3 mapper（properties 已配 SNAKE_CASE）。swagger 注解 artifact `swagger-annotations-jakarta` 已改名回 `swagger-annotations`（3.0.0）
- `ping-ai` 的 H2 是**文件库** `~/.lwl/db/ping_ai_db`（与媒体目录 `~/.lwl/files` 同居；同实例运行时文件被独占，无法另开 shell 直连）；可改设置（模型/默认提示词）走 `GET|PUT /v1/ai/config`，模型列表实时从供应商 `/v1/models` 加载（60s 缓存）
- `ping-ai` 有**观测面板**（气泡下 `▤ N tokens`）：usage/response 进 content JSON、原始请求进 `ai_message.request_data` 独立列（防嵌套膨胀）；WS 零新增帧。取 usage 必须先于 `getResult()==null` 判空（流末尾 usage 帧 generations 为空）。无头截图注意：headless shell（arm64）`deviceScaleFactor:2` 合成异常，用 dsf=1
- `ping-ai` 前端 UI 为 **opencode terminal-native 风格**（S9）：暖近黑 `#201d1d`、等宽优先、4px 圆角、无阴影、`›` prompt 输入行——用户明确要求"专业正统"，勿退回亮色气泡风格
- `.opencode/` 被 gitignore（skills/commands 仅本地）
- 拷问类 skill `grill-me`、`grill-with-docs` 在 `.agents/skills/`，根目录 `skills-lock.json` 跟踪，更新用 `npx skills update`
