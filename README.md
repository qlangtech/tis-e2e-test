# TIS E2E 测试（Playwright）

用 com.microsoft.playwright（Java）模拟 Chrome 真实操作 TIS UI，跑 TIS 数据集成端到端同步流程。
覆盖目标：**源端/目标端全部端类型覆盖 + 代表性组合裁剪**（数据集成支持 21 个端类型，
N*M 组合按代表性策略挑选，但每个有 reader 实现的端类型至少作为一条启用管道的源端、
每个有 writer 实现的端类型至少作为一条启用管道的目标端——集合覆盖硬校验兜底）。

本工程为独立工程（原属 tis-solr 仓库与 tis-e2e-test-frontend 独立目录，2026-11-28 迁入），
需求文档：本目录 `2026-11-16-e2e-test.md`。

## 核心设计

```
发现式采集（零硬编码清单）──> 矩阵起草（AI 辅助 + 确定性种子）──> 覆盖校验（确定性门禁）
        │                            │                              │
  SchemaCollectorMain          MatrixGenMain               CoverageCheckMain
  枚举 TIS 权威注册表           LLM 增选代表组合              endType 集合覆盖断言
  （新装 tpi 自动纳入）         人工审核后 enabled=true       未覆盖 exit 1（CI 可用）
                                     │
                                     v
                          CaseGenMain（--pair / --all-enabled）
                          按 pair 喂 schema 子集生成 case.json
                          主路径 LLM / 降级 builtin 模板 / incomplete 骨架
                                     │  落盘复用（省 token，生成与运行解耦）
                                     v
                          E2eRunnerMain（--pair / --all）
                          确定性回放 case.json —— 运行期零 LLM
```

AI 辅助边界：LLM（tis-plugin 的 `LLMProvider` 多态插件体系，走自有 OpenAI 兼容端点，
脱离 claude code 独立运行）只介入**离线生成阶段**（矩阵起草增选 + case 字段值生成）；
运行执行与失败记录（只记现象不分析原因，按需求文档约定）均为确定性代码。

## 工程结构

```
tis-e2e-test-parent（本目录 /opt/misc/tis-e2e-test-executor）
├── pom.xml                  # 父 pom（聚合 tis-e2e-test-executor 模块）
├── matrix/                  # 矩阵 manifest（全链路的配置中心）
│   ├── endpoints.json       # 端点注册表：endType → impl / availability / verify / fixture.baselines（基线 case 清单）
│   ├── pairs.json           # 代表性组合：enabled / draftedBy(seed|llm|human) / rationale
│   └── llm.json.example     # LLM 接入配置示例（复制为 llm.json 生效；缺失=降级模式）
├── tis-e2e-test-executor/            # Java 子工程：Playwright runner
│   ├── pom.xml
│   ├── src/main/java/com/qlangtech/tis/e2e/
│   │   ├── RootPaths                    # 工程根定位（cwd / 模块目录两种入口）
│   │   ├── schema/SchemaCollectorMain   # M2 Schema 采集（发现式，输出按 role 分目录）
│   │   ├── schema/TisRuntimeBootstrap   # TIS 运行时引导（全量 tpi 动态 stub 加载）
│   │   ├── matrix/MatrixGenMain         # M2.5 矩阵起草（种子 + LLM 增选 + 人工条目优先合并）
│   │   ├── matrix/CoverageChecker       # 集合覆盖校验（库）
│   │   ├── matrix/CoverageCheckMain     # 覆盖门禁入口（未覆盖 exit 1）
│   │   ├── casegen/LlmFactory           # LLMProvider 实例工厂（identity / params 两模式）
│   │   ├── casegen/CaseGenMain          # M3 Case 生成（LLM 主路径 / builtin 降级）
│   │   ├── casegen/CaseTemplates        # builtin 模板注册表（caseTemplate 声明分发 + fixture.baselines 数据化）
│   │   ├── runner/                      # E2eRunnerMain / CaseRunner / RunEventWriter
│   │   ├── page/                        # PlaywrightManager / DataxAddPage / FormFiller / BuildHistoryPage
│   │   ├── verify/                      # JdbcComparator（双端点）/ RowNormalizer
│   │   └── model/CaseFile               # case.json 反序列化（v2 meta / v1 兼容回退）
│   └── src/main/resources/preconditions/<endType>/  # 各方言 fixture（DDL + INSERT）
├── tis-e2e-test-frontend/   # Angular 17 + ng-zorro 报表前端 + Node tail server
├── schema/all-endtypes/     # schema 产物：readers/ writers/ dss/ fss/ commons/ + _index.json + _bundle.json
├── cases/<pairId>/          # case 产物（case.json / prompt.md / index.json）
└── results/                 # 运行产物（events.jsonl + screenshots/），报表 UI 数据源
```

## 标准工作流

```
① SchemaCollectorMain         → schema/all-endtypes/（全端类型 schema + _index.json）
② MatrixGenMain               → matrix/endpoints.json + pairs.json 草稿（全部 enabled=false）
③ 人工 curation               → endpoints.json 置可用端类型 availability=true（label/dsInstance/
                                verify/fixture/caseTemplate）；pairs.json 审核 enable
④ CoverageCheckMain           → 覆盖报告（硬门禁，全绿才继续）
⑤ CaseGenMain --all-enabled   → cases/<pairId>/（generatedBy 如实标注 llm / builtin / incomplete）
⑥ E2eRunnerMain --all         → results/<runId>/（报表 UI 实时可视化）
```

## 环境前提

| 项 | 要求 |
|---|---|
| TIS 后端 | localhost:8080（IDEA 起 StartAssembleWeb，`-Ddata.dir=/opt/data/tis` 默认即此） |
| TIS 前端 | tis-console `npm run ng:serve-jit-arm64` → localhost:4200，e2e 期间常驻，须能直出 `/base/dataxadd` 深链路由 |
| 报表 UI | tis-e2e-test-frontend：`node server/index.js`（3100）+ `npx ng serve --port 4300`（e2e 期间常驻） |
| 测试数据源 | 按 `matrix/endpoints.json` 注册（当前仅 mysql 可达：192.168.28.200:3306 root，源库 order2、目标库 shop；其余 20 个端类型 availability=false 待环境） |
| ds 实例 | **由 runner 自举**：step3/step5 前后端 `AttrValMap.findExistPlugin` 判存在/全等（配置不一致 fail-loud），缺失经 dataxadd 页 `dbName` 字段 creator-router 弹模态 UI 创建（事件 `dsInstanceEnsured`）——release 包冷启动（cfg_repo/tis_console 为空）可用，无需人工预建 |
| 凭据 | 各端点 `passwordRef` 双语义：同名环境变量存在则用其值，否则值为字面量密码（2026-12-17 起内联真实密码，随仓库提交） |
| LLM（可选） | `matrix/llm.json`（见 llm.json.example）+ `apiKeyRef` 指向的环境变量；缺失时自动降级 |
| 浏览器 | 首次运行自动装 chromium（或 `playwright CLI install chromium`） |
| Maven 本地仓库 | `~/j2ee_solution/mvn_repository`（tis-plugin 5.1.0 等已缓存；首次依赖解析不要加 `-o`） |

## 构建

```bash
cd /opt/misc/tis-e2e-test-executor
mvn compile -o -Dmaven.repo.local=$HOME/j2ee_solution/mvn_repository
# 生成 classpath 缓存（首次）：
mvn -pl tis-e2e-test-executor dependency:build-classpath -Dmdep.outputFile=/tmp/e2e_cp.txt \
    -o -Dmaven.repo.local=$HOME/j2ee_solution/mvn_repository
```

## 运行

### 1. Schema 采集（发现式，全端类型）

```bash
cd /opt/misc/tis-e2e-test-executor
CP=$(cat /tmp/e2e_cp.txt)
java --add-opens java.base/java.lang=ALL-UNNAMED \
     --add-opens java.base/java.net=ALL-UNNAMED \
     --add-opens java.base/java.nio=ALL-UNNAMED \
     --add-opens java.base/sun.nio.ch=ALL-UNNAMED \
     -Ddata.dir=/opt/data/tis -Dplugin_dir_root=/opt/data/tis/libs/plugins \
     -cp "tis-e2e-test-executor/target/classes:$CP" \
     com.qlangtech.tis.e2e.schema.SchemaCollectorMain
# 输出 schema/all-endtypes/{readers,writers,dss,fss,commons}/ + _index.json + _bundle.json
# 结尾汇总表含各 role collected/failed；失败 impl 逐条列出（不静默）
```

### 2. 矩阵起草 + 覆盖校验

```bash
java -cp "tis-e2e-test-executor/target/classes:$CP" com.qlangtech.tis.e2e.matrix.MatrixGenMain
#  人工编辑 matrix/endpoints.json（availability=true + label/dsInstance/verify/fixture）
#  与 matrix/pairs.json（审核后 enabled=true）
java -cp "tis-e2e-test-executor/target/classes:$CP" com.qlangtech.tis.e2e.matrix.CoverageCheckMain
#  未覆盖端类型 exit 1；配 LLM 时 MatrixGenMain 额外产出 draftedBy=llm 的增选组合
```

### 3. Case 生成（LLM 主路径 / builtin 降级）

```bash
java -cp "tis-e2e-test-executor/target/classes:$CP" com.qlangtech.tis.e2e.casegen.CaseGenMain --all-enabled
# 或单 pair：--pair=mysql2mysql
# builtin 降级走 CaseTemplates 注册表：按 endpoints.json 的 caseTemplate 声明查表分发，
# 基线 case 清单由源端 fixture.baselines 数据声明（表名/标题/fixture 路径，SQL 留在
# preconditions/ 文件）；未注册模板或端点声明不满足 → incomplete 骨架（meta.incomplete=true，
# 等 LLM 或人工补 step3/step5 字段）。pipeline 代码零 endType 特判。
```

### 4. 跑 case（确定性回放，修复路径可选 LLM）

```bash
java --add-opens java.base/java.lang=ALL-UNNAMED \
     --add-opens java.base/java.net=ALL-UNNAMED \
     --add-opens java.base/java.nio=ALL-UNNAMED \
     --add-opens java.base/sun.nio.ch=ALL-UNNAMED \
     -cp "tis-e2e-test-executor/target/classes:$CP" \
     com.qlangtech.tis.e2e.runner.E2eRunnerMain \
     --base-url=http://localhost:4200 \
     --pair=mysql2mysql \
     --out-root=results \
     --run-id=$(date +%Y%m%d_%H%M%S)
# --all：跑 cases/ 下全部 pair；--case=<caseId> 只跑单 case；
# --case-root=<dir> 显式路径仍兼容（v1 用法）；--dry-run：到 step7 为止不创建不 build
```

**表单校验失败快速检测与修复**：step1/3/5 点「下一步」后走 `clickNextProbe` 竞态探测
（新步骤标志元素 vs `.ant-form-item-explain-error` 红字，500ms 轮询）——服务端校验失败
（如实例名超长）秒级识别，phenomenon 直接带红字原文，不再傻等 60s 超时。若 `matrix/llm.json`
存在，`FieldRepairAgent` 会把 字段 key + 红字 + 当前值 (+ full schema 约束) 交给 LLM 生成
修正值重填重试（≤2 次，事件 `stepRepairAttempted` 记录旧值/新值）；llm.json 缺失时纯快速失败。
**修复验证通过后自动沉淀回 case.json**（原子写 tmp+ATOMIC_MOVE，事件 `caseUpdated`）：
step1.fields.name 回写 `meta.pipelineName` 基名（剥运行期时间戳后缀，唯一性机制不变），
其余字段回写 `steps[].fields`——下次运行直接用正确值，不再触发同类校验错误。
修复代理惰性初始化——正常跑通的 run 全程零 LLM 调用、不加载 TIS 运行时。

### 5. 可视化

```bash
cd /opt/misc/tis-e2e-test-executor/tis-e2e-test-frontend
npm install                    # 首次
node server/index.js           # 3100，tail ../results/ 的 events.jsonl
npx ng serve --port 4300       # 报表 UI
# 浏览器开 http://localhost:4300 → run 列表 → run 详情（step 时间线 / 失败现象+截图 / JDBC 比对结果）
```

## Case 格式（v2，兼容读取 v1）

```json
{
  "meta": {
    "id": "mysql2mysql-basic-01", "title": "...", "family": "...", "pipelineName": "...",
    "sourceEndType": "mysql", "targetEndType": "mysql",
    "generatedBy": "llm:<provider> | builtin-template:mysql-full | builtin-fallback:incomplete",
    "schemaBundleHash": "<md5>",
    "verify": {
      "strategy": "jdbc | none",
      "source": { "host": "...", "port": 3306, "user": "root", "passwordRef": "MYSQL_PWD", "db": "order2" },
      "target": { "host": "...", "port": 3306, "user": "root", "passwordRef": "MYSQL_PWD", "db": "shop" }
    }
  },
  "preconditions": { "sourceDdl": "...", "inserts": "..." },
  "steps": [
    { "step": "step1", "fields": { "<data-testid>": {"v": ..., "type": "text|number|bool|enum|enumByLabel|checkbox[]|secret|date|subform"} } },
    { "step": "step2", "reader": { "impl": "...", "action": "useExisting", "name": "...", "label": "MySQL" },
                       "writer": { "impl": "...", "action": "useExisting", "name": "...", "label": "..." } }
  ],
  "asserts": [
    { "type": "ui", "expect": "buildProgressLiteralState=成功" },
    { "type": "jdbc", "sourceTable": "full_copy", "targetTable": "full_copy", "orderBy": "d", "dedupTargetRows": true }
  ]
}
```

v2 变化：
- `meta.verify`：JDBC 对比端点声明（源/目标可不同 host，源自 endpoints.json）；
  `strategy=none`（如 es/kafka 目标端）时 runner 跳过 jdbc assert 并记录事件；
  v1 旧 case 无 verify → 回退固定环境 192.168.28.200/order2/shop 并 WARN；
- `step2` 的 reader/writer 增加 `label`（端类型卡片展示名，与 step2 UI 卡片文案同源）；
  v1 缺 label → 按 impl 简名回退（保留 MySQLV5/V8→"MySQL" 映射）；
- `meta.generatedBy`：产物来源如实标注（llm / builtin 模板 / incomplete 骨架）。

既有约定不变：
- **目标表清场**：runner 在 build 前自动 TRUNCATE `asserts[].targetTable`（严格白名单；`--no-reset-target` 可关闭）——writeMode=Insert 等非幂等模式下目标表残留数据会主键冲突（DataX Framework-14 脏数据超限），清场后每次 run 比对的是本 run 刚导入的数据，事件 `targetReset` 记录被清的表。源端表仍由 preconditions 管理，runner 不直连写源库。
- `dedupTargetRows`: 保留兼容（目标表被清场后通常成为空操作）；历史遗留场景（关闭清场、目标表累积批次）下按 orderBy 去重后比对。
- events.jsonl 事件：`runStarted / caseStarted / stepStarted / stepPassed / stepFailed / stepRepairAttempted / caseUpdated / targetReset / assertResult / caseFinished / runFinished`，失败只记现象（phenomenon + screenshot），不做原因分析。step 失败即中断本 case（steps 严格顺序依赖，下游必然失败无意义）；Case 级不中断——单个 case 失败不影响继续跑后续 case。

## 端类型覆盖现状（2026-12-03 采集）

SchemaCollectorMain 对本机运行时（66 tpi）发现式枚举：21 个端类型，
11 个有 reader 实现、18 个有 writer 实现、15 个数据源工厂、3 个文件系统工厂；
合计 49/50 个 impl 采集成功（失败 1 个：`DataXHiveReader` 的 linker 字段 schema
生成报错，见采集器结尾失败清单）。

当前 `matrix/pairs.json` 仅 mysql2mysql enabled（唯一可达环境），覆盖门禁据此
报告其余端类型 UNCOVERED——这是真实状态：其余端类型需先准备可达测试实例，
在 endpoints.json 置 availability=true 并补方言 fixture 后逐步启用。

## 已知问题与经验

1. **运行中替换插件 jar 会导致 `ZipFile invalid LOC header`**：修复插件后必须重启 assemble JVM（IDEA StartAssembleWeb），且重启后仍需验证 `generate_datax_cfgs` 是否恢复。本机遗留问题：IDEA 起的 assemble 中 step7 `generate_datax_cfgs` 仍报该错（疑似 IDEA 运行时链上另有一份坏 zip；API 直触发老实例不受影响），彻底解决前，build 步骤可改为 API 直触发已生成 dataxCfg 的实例。
2. **「触发构建」按钮构造期 disabled**（PluginAddBtnComponent formDisabled），须等 getAllDesc 解锁后才能点，BuildHistoryPage 已处理。
3. **触发构建 confirm 模态按钮文案是「执行」**（nzOkText），漏点会静默卡住。
4. **目标表清场机制**（2026-12-16）：writeMode=Insert + 目标表残留历史数据 = 主键冲突 → DataX Framework-14 脏数据超限 → build 失败（曾在 full_types 全类型 case 反复出现）。解法是 runner 在 build 前 TRUNCATE asserts[].targetTable（通用机制，与 writeMode 无关；`--no-reset-target` 可关闭），而非改 case 的 writeMode——Insert 遇重复数据报错本身是 e2e 要验证的真实行为。
5. **构建历史列表页不自动轮询**，等待期间周期性点刷新按钮。
6. mysql 空间类型（POINT/POLYGON 等）在 DatabaseMetaData 返回 OTHER+colSize=0，会被 JSON 修正逻辑误修成 VARCHAR(2000)，导致 server-prepared statement 下 MySQL 拒收。修复：MySQLDataSourceFactory.createColumnMetaBuilder 加 isSpatialTypeName 室卫返回 BINARY（plugins 仓 tis-ds-mysql-plugin，tpi 部署后需重启 assemble）。
7. **case2/case3 的 step3 之后表单填充超时**：M8 演练现象（full-types 的 transfer 穿梭框、splitPk 下拉等），filler 对这两类表单结构尚未覆盖，现象已落盘待定位（只记现象不分析是方案约定，此处为后续工作备注）。
8. **采集器与 TIS 运行时共持 plugin 目录锁**：`TIS.get()` 对 pluginDirRoot/tis_loading 加独占文件锁，assemble JVM 运行期间同 data.dir 起采集器可能锁冲突；采集器建议在 assemble 停机窗口跑（2026-12-03 实测可与运行中的 8080 后端并存，但遇锁失败即此因）。
9. **fastjson `new JSONObject(true).put(k,v)` 陷阱**：`put` 返回的是被覆盖的旧值（null）不是 this，链式当"构造+put"用会把键静默丢成 null（JsonUtil 默认不序列化 null 键）。本工程一律 `fluentPut` 或先建对象再 put。
10. **pipeline 实例名长度上限 40 字符**：服务端 `DefaultDataxProcessor.DescriptorImpl.MAX_NAME_LENGTH=40`（对应 tis_console_mysql.sql 的 app_name varchar(40)，超长会在落 operation_log 等表时抛 MysqlDataTruncation）。runner 给 `step1.fields.name` 拼的 runId 后缀 `_yyyyMMdd_HHmmss` 占 16 字符，基名 >24 字符时 step1 必然红字「长度不能超过40个字符」——曾致 mysql2mysql-fulltypes-01 每次必挂（25+16=41）。2026-12-16 起 clickNextProbe 秒级识别 + FieldRepairAgent（llm.json 存在时）LLM 截短重试；无 LLM 时快速失败，需人工把 case 基名改短。
