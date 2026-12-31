# AGENTS.md

## 交流

全程中文交流；文档注释优先中文（代码、关键词、专业术语除外）。

## 构建

- 必须 JDK 25：`export JAVA_HOME=$HOME/.jdks/graalvm-jdk-25`
- 用 `./mvnw`（无全局 mvn），**必须带数据库 profile**：`-Ph2` / `-Pmysql8` / `-Ppostgresql`
- 测试：`./mvnw -Ph2 test`；单测试 `./mvnw -pl ping-system test -Dtest=MenuTest`
- 打包：`./mvnw -Ph2 -DskipTests package`（`ping-distribute` 会真实起应用，约 1 分钟）
- 首次构建先 `./mvnw -f ping-apt/pom.xml install -DskipTests`
- 无 lint/format/CI，验证靠 `./mvnw -Ph2 test`

## 架构约束

### 分层与依赖

- 三层：基础层 `ping-common` `ping-web` `ping-jpa` `ping-ui` ← 业务层（`ping-parent` 聚合）← 聚合层 `ping-distribute`
- 依赖单向；同层模块间禁止依赖；业务模块互不依赖，不得依赖聚合层独占产物

### 打包

- 散：业务模块独立可执行 jar；聚：`ping-distribute` 大单体，兼作 GraalVM `-Pnative` 发布
- `mainClass` 由 `ping-apt` 生成的 `<Module>Launcher` 提供，`repackage` 自动发现；业务模块 pom **不写 `<mainClass>`**
- 开关 `ping.standalone`：根 pom `false`、`ping-parent` `true`、`ping-distribute` `false`
- 业务模块 `src/main` 不得自带 `main`

### 构建期产物

- 统一落 `META-INF/ping/`，运行时只读该固定路径（精确文件名或模块前缀，禁 `**` 目录级通配扫描）
- OpenAPI 打包期按模块生成 `META-INF/ping/openapi-<module>.json`，运行时作为 UI 组件编译输入；处理器选项由根 pom 统一注入

### GraalVM

- `src/main/java` 禁 `Class.forName(String)`、`setAccessible`、`Proxy.newProxyInstance`（例外：同模块已注册 `RuntimeHintsRegistrar`）
- 可选依赖走 `optional` + `@ConditionalOnClass` 直接类型引用，不用反射绕编译器
- 不支持 GraalVM 的 jar 不进 native 依赖树；native 只由 `ping-distribute -Pnative` 执行
- 用编译期生成替代运行时动态

### 配置与前端

- 配置只用 properties，禁 yaml
- 前端走抽象组件，否决微前端；需要前端的模块依赖 `ping-ui`，只交 `META-INF/ping/ui/compose.json` 声明
- schema 以 `ping-ui` 为准；API 关联用 `openapi://` 稳定标识，不用中文 `@Operation(summary)`
- 静态资源进各自 jar `META-INF/resources/<module>/`，薄壳 `<module>/index.html`；散访 `/<module>/index.html`，聚访 `/index.html`，共用同一渲染器
- 动态加载粒度是组件而非子应用；权限落菜单层 + API 层，静态资源保持放行

## 编码约定

- 禁止在代码、配置文件中随意添加注释（不写解释性说明、编号引用、开发过程备注）
- 包名 `cn.procsl.ping.boot.<module>`；路径每个 mapping 写全 `/v1/...`；分页 `offset`/`limit` one-indexed；JSON SNAKE_CASE
- JSON 主栈 Jackson 3（`tools.jackson.databind.*`），注入 ObjectMapper 必须用 `tools.jackson`
- 组合优于继承；职责单一；开闭原则；异常精炼、消息明确；组件无状态、直接 new 用完即弃；命名清晰一致

## 编译期生成

- `ping-apt` 为 `@Entity` 生成 `<pkg>.repository.XxxRepository` 和 `Xxx_`，别手写同名 Repository
- 资源过滤定界符是 `@...@`（不是 `${}`）

## 设置架构

- 设置模块位于独立基础模块 `ping-setting` 下的 `cn.procsl.ping.boot.setting` 包，保持通用，不引用 `ai.core` / `ai.domain` / `ai.api`；类与表不带 AI 前缀
- 设置定义与值全部存数据库，不使用 Spring Boot 配置属性定义设置项；实体主键统一使用 `Long id`
- 不同命名空间通过内部 `namespace` 字段隔离；`Settings` 实例由 `SettingsFactory.open(namespace)` 创建并绑定命名空间，实例方法不再接收命名空间标识；命名空间标识校验 `^[a-z][a-z0-9_-]*$`
- 作用域名称自定义，顺序由初始化代码写入 `setting_scope`；REST 路径为 `/v1/ai/settings/{namespace}/...`，作用域作为参数，不写死作用域名
- 设置 key 统一校验 `^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)*$`；每个设置项必须有非空 `description` 与 `value_type`（string/integer/long/decimal/boolean/json）
- 作用域与设置项定义的注册/写入必须幂等；设置值写入必须幂等，未实际变化时不更新 `updated_at`、不触发回调
- Java / HTTP / WebSocket 都收敛到绑定的 `Settings` 实例；适配器只做协议转换，禁止绕过入口直接访问 Repository
- 设置修改回调仅保留机制与测试，不实现具体业务回调；回调在事务提交后同步触发，异常不影响写入；禁止用回调做缓存失效或 Bean 刷新
- 设置读取不做模块内缓存；运行时在回合边界解析不可变快照；缓存 key 必须包含影响它的设置值，禁止清理缓存、禁止 `@RefreshScope`
- 开发阶段不做设置历史格式兼容；所有设置项（含会话 Agent/模型/推理强度、工具确认、权限规则）统一由设置引擎存储，权限策略与匹配语义保持现有实现
