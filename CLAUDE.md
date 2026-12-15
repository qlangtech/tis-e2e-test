# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## 工程定位

TIS 数据集成的端到端测试工程（独立工程，非 git 仓库）：Java 17 + com.microsoft.playwright 模拟 Chrome 操作 TIS UI，跑源端→目标端数据同步全流程。权威文档：`README.md`（设计/运行手册）、`2026-11-16-e2e-test.md`（需求文档）。工程文档均为中文，沿用中文。

## 构建与运行

```bash
# 编译（必须指定本地仓库路径；首次依赖解析不要加 -o）
cd /opt/misc/tis-e2e-test-executor
mvn compile -o -Dmaven.repo.local=$HOME/j2ee_solution/mvn_repository

# 生成 classpath 缓存（首次 / 依赖变更后）
mvn -pl tis-e2e-test-executor dependency:build-classpath -Dmdep.outputFile=/tmp/e2e_cp.txt \
    -o -Dmaven.repo.local=$HOME/j2ee_solution/mvn_repository
```

**运行 Main 类的统一方式（不要用 exec:java）**：JDK17 反射需要 add-opens 参数，exec:java 不继承，所以统一走 `java -cp`。完整命令模板见 README「运行」节，模式为：

```bash
CP=$(cat /tmp/e2e_cp.txt)
java --add-opens java.base/java.lang=ALL-UNNAMED \
     --add-opens java.base/java.net=ALL-UNNAMED \
     --add-opens java.base/java.nio=ALL-UNNAMED \
     --add-opens java.base/sun.nio.ch=ALL-UNNAMED \
     [-Ddata.dir=/opt/data/tis -Dplugin_dir_root=/opt/data/tis/libs/plugins] \
     -cp "tis-e2e-test-executor/target/classes:$CP" \
     com.qlangtech.tis.e2e.<pkg>.<MainClass> [args]
```

四个入口（按流水线顺序）：`schema.SchemaCollectorMain` → `matrix.MatrixGenMain` / `matrix.CoverageCheckMain`（未覆盖 exit 1）→ `casegen.CaseGenMain --all-enabled | --pair=<id>` → `runner.E2eRunnerMain --all | --pair=<id> | --case=<id> | --dry-run`。采集器/CaseGen 需要 `-Ddata.dir` 等参数（要加载 TIS 运行时）；runner 不需要。

报表前端（`tis-e2e-test-frontend/`）：`node server/index.js`（3100 端口，tail `results/*/events.jsonl` 推 WebSocket）+ `npx ng serve --port 4300`（Angular 17 + ng-zorro）。前端自身构建用 `npm run build`。

## 架构

流水线与产物目录严格对应，**产物落盘、阶段解耦**：

```
matrix/（配置中心）  ←  MatrixGenMain 起草，人工 curation（availability=true / enabled=true）
  endpoints.json     端类型注册表：endType → impl / availability / verify / fixture
  pairs.json         代表性组合（21 端类型 N*M 按 seed+LLM 裁剪），draftedBy 标注来源
  llm.json           LLM 接入（可选，缺失=降级模式）
schema/all-endtypes/ ←  SchemaCollectorMain 发现式枚举 TIS 权威注册表（新装 tpi 自动纳入），
                        readers/writers/dss/fss/ 分目录 + _index.json + _bundle.json
cases/<pairId>/      ←  CaseGenMain 按 pair 喂 schema 子集生成 case.json
                        （LLM 主路径 / builtin 模板降级 / incomplete 骨架，generatedBy 如实标注）
results/<runId>/     ←  E2eRunnerMain 确定性回放 case.json（运行期零 LLM），
                        events.jsonl + screenshots/，报表 UI 的数据源
```

关键机制：
- **覆盖门禁**：`CoverageChecker` 断言每个有 reader 实现的端类型至少是某条 enabled 管道的源端、每个有 writer 实现的至少是目标端——新装 tpi 后必须重新采集 + 起草 + enable，否则门禁 fail。
- **LLM 边界**：LLM 只介入离线生成阶段（矩阵增选 + case 字段值），经 tis-plugin 的 `LLMProvider` 插件体系（`casegen.LlmFactory` 唯一接入点），脱离 claude code 独立运行。执行与失败记录均为确定性代码。
- **`RootPaths`** 统一定位工程根（matrix/ schema/ cases/ results/ 相对路径基准）：从工程根或模块目录启动均可识别，可用环境变量 `E2E_ROOT` 强制指定。
- **`TisRuntimeBootstrap`**：采集器全量动态加载 `/opt/data/tis/libs/plugins` 下的 tpi stub——改 schema 采集逻辑时理解它对 TIS 静态字段的手工注入方式（`LlmFactory` 也依赖这套反射注入）。
- **Runner 步骤流**：step1(基本)→step2(reader/writer 端类型卡片)→step3(reader 实例)→step4(表映射穿梭框)→step5(writer 实例)→step7(创建+build)。step2 只选卡片 label，实例选择在 step3/step5 的 dbName 字段。`step1.fields.name` 会被 runner 加 runId 后缀（pipelineName 同步改），dry-run 跳过创建与 build。

## 约定与陷阱（违反会踩坑）

1. **fastjson 链式 put 陷阱**：`new JSONObject(true).put(k,v)` 返回被覆盖旧值而非 this，链式当构造用会静默丢键。一律 `fluentPut` 或先建对象再 put。
2. **失败只记现象**：events.jsonl 的 stepFailed 只记 phenomenon + screenshot，不做原因分析（需求文档约定）。排查经验记 README「已知问题与经验」节，不写进事件。
3. **目标表是追加模式**：多次构建累积行数，JDBC 比对必须 `dedupTargetRows: true`（按 orderBy 去重）。
4. **运行中替换插件 jar 会 `ZipFile invalid LOC header`**：改 tis-plugin 插件后必须重启 assemble JVM（IDEA StartAssembleWeb）。
5. **采集器与 assemble 共持 plugin 目录文件锁**（`TIS.get()` 独占锁）：同 data.dir 并存跑采集器可能锁冲突，遇锁失败先停 assemble。
6. **case.json v2**：`meta.verify` 声明 JDBC 对比端点（源自 endpoints.json，passwordRef 指向环境变量如 `MYSQL_PWD`）；v1 无 verify 会回退固定环境并 WARN。旧 v1 case 在 `cases/_archive-v1/`。
7. **凭据不落盘**：密码一律走 passwordRef 环境变量引用。
8. **结构化输出用 TISJsonSchema.Builder**：CaseGenMain 构建 LLM prompt 时，case 结构约束用 `TISJsonSchema.Builder` 生成 JSON Schema（而非手写字符串拼接），保证类型安全、可维护、LLM 输出质量。详见 `docs/schema-builder-migration.md`。
9. **pipeline 禁止 endType 特判**：builtin 模板选择走 `CaseTemplates` 注册表（查 endpoints.json 的 `caseTemplate` 声明），基线 case 清单由源端 `fixture.baselines` 数据声明（SQL 留在 preconditions/ 文件，JSON 只存路径指针）。模板内做结构化适用性校验（缺 readerImpl/baselines 等抛异常降级 incomplete），绝不按 endType 名称分支——新增端类型 = 注册模板 + 数据声明，不改 pipeline。
10. **case 落盘前过 CaseValidator 门禁**：双份 schema——lean（`schema/all-endtypes/`，喂 LLM prompt）+ full（`schema/all-endtypes-full/`，供校验，未经 lean 过滤）。校验规则：fields key 不在 full schema → 违规（幻觉字段，省略即走平台默认）；type/enum 不符 → 违规。"合法覆盖默认值"（如 `writeMode: "Insert"`，平台默认 replace）是真实场景，被 lean 过滤字段上的类型错误只有 full schema 能拦。模板路径违规 = 工程 bug fail-loud；LLM 路径违规 → 降级 builtin。模板只输出决策字段。

## 环境前提

- TIS 后端 localhost:8080（IDEA 起 StartAssembleWeb，`-Ddata.dir=/opt/data/tis`）；TIS 前端 tis-console `npm run ng:serve-jit-arm64` → localhost:4200（须直出 `/base/dataxadd` 深链）。
- 测试数据源：mysql 可达（192.168.28.200:3306，源库 order2 / 目标库 shop）；其余 20 个端类型 availability=false 等环境。启用新端类型 = 准备实例 + endpoints.json 置 true + `src/main/resources/preconditions/<endType>/` 补方言 fixture（DDL+INSERT）。
- 首次运行 runner 自动装 chromium（或 `playwright CLI install chromium`）。
