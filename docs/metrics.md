# TIS E2E 测试指标统计

本文档记录 TIS E2E 测试的关键指标，用于评估测试覆盖率、执行性能、AI 辅助效果。

**更新时间**：2024-12-03

---

## 1. Schema 采集覆盖率

### 采集命令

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
```

### 结果统计

| 指标 | 数值 | 备注 |
|------|------|------|
| 总端类型数 | 21 | 从 TIS 权威注册表枚举 |
| 有 reader 实现的端类型 | 11 | 必须作为至少一条管道的源端 |
| 有 writer 实现的端类型 | 18 | 必须作为至少一条管道的目标端 |
| 有数据源工厂的端类型 | 15 | DataSourceFactory 实现 |
| 有文件系统工厂的端类型 | 3 | FileSystemFactory 实现（HDFS/OSS/S3 等） |
| Schema 采集成功数 | 49 | readers/ + writers/ + dss/ + fss/ + commons/ |
| Schema 采集失败数 | 1 | DataXHiveReader（linker 字段 schema 生成报错） |
| 采集成功率 | 98% | 49/50 |

### 失败清单

| 实现类 | Role | 失败原因 | 状态 |
|--------|------|----------|------|
| `DataXHiveReader` | reader | linker 字段 schema 生成报错 | 待修复（tis-plugin 仓库问题） |

### 端类型分布

**按 reader 实现分布**：

| 端类型 | reader 实现类 | 采集状态 |
|--------|--------------|---------|
| mysql | DataxMySQLReader | ✅ 成功 |
| postgres | DataXPostgresqlReader | ✅ 成功 |
| oracle | DataXOracleReader | ✅ 成功 |
| sqlserver | DataXSqlserverReader | ✅ 成功 |
| mongodb | DataXMongodbReader | ✅ 成功 |
| kafka | DataXKafkaReader | ✅ 成功 |
| doris | DataXDorisReader | ✅ 成功 |
| dameng | DataXDaMengReader | ✅ 成功 |
| kingbase | DataXKingBaseReader | ✅ 成功 |
| hdfs | DataXDFSReader | ✅ 成功 |
| maria | DataXMariaReader | ✅ 成功 |

**按 writer 实现分布**（部分）：

| 端类型 | writer 实现类 | 采集状态 |
|--------|--------------|---------|
| mysql | DataxMySQLWriter | ✅ 成功 |
| postgres | DataXPostgresqlWriter | ✅ 成功 |
| clickhouse | DataXClickhouseWriter | ✅ 成功 |
| elasticsearch | DataXElasticsearchWriter | ✅ 成功 |
| doris | DataXDorisWriter | ✅ 成功 |
| starrocks | DataXStarRocksWriter | ✅ 成功 |
| kafka | DataXKafkaWriter | ✅ 成功 |
| odps | DataXOdpsWriter | ✅ 成功 |
| ... | ... | ... |

---

## 2. Case 生成统计

### 生成命令

```bash
java -cp "tis-e2e-test-executor/target/classes:$CP" \
  com.qlangtech.tis.e2e.casegen.CaseGenMain --all-enabled
```

### 结果统计（当前）

| 指标 | 数值 | 备注 |
|------|------|------|
| 启用的 pair 数 | 1 | 仅 mysql2mysql（其余端类型等环境） |
| 生成的 case 总数 | 3 | mysql2mysql-basic-01, full-types-02, splitpk-03 |
| 按 generatedBy 分类 | | |
| - builtin-template | 3 | 全部来自参数化模板（mysql 专用） |
| - llm:<provider> | 0 | matrix/llm.json 未配置 |
| - builtin-fallback:incomplete | 0 | 无此场景 |

### generatedBy 详细分布

| case ID | generatedBy | 说明 |
|---------|-------------|------|
| mysql2mysql-basic-01 | builtin-template:mysql-basic | 单表全量同步 |
| mysql2mysql-full-types-02 | builtin-template:mysql-full-types | 覆盖全部 MySQL 数据类型 |
| mysql2mysql-splitpk-03 | builtin-template:mysql-splitpk | 分库分表场景 |

### LLM 配置后预期变化

**条件**：配置 `matrix/llm.json` + 启用更多 pair（如 mysql2postgres）

**预期**：
- 新端类型组合无 builtin 模板 → 触发 LLM 生成
- 对比指标：
  - LLM 生成 token 消耗（单 case 平均）
  - LLM 生成成功率（生成 / 请求次数）
  - LLM 生成 case 的首次运行通过率（vs builtin 模板）

---

## 3. 执行性能

### 测试环境

- **硬件**：本机开发环境
- **TIS 后端**：localhost:8080（IDEA StartAssembleWeb）
- **TIS 前端**：localhost:4200（tis-console npm serve）
- **MySQL**：192.168.28.200:3306（网络延迟 ~5ms）
- **Playwright**：Chromium（首次自动下载）

### 执行命令

```bash
time java --add-opens java.base/java.lang=ALL-UNNAMED \
     --add-opens java.base/java.net=ALL-UNNAMED \
     --add-opens java.base/java.nio=ALL-UNNAMED \
     --add-opens java.base/sun.nio.ch=ALL-UNNAMED \
     -cp "tis-e2e-test-executor/target/classes:$CP" \
     com.qlangtech.tis.e2e.runner.E2eRunnerMain \
     --base-url=http://localhost:4200 \
     --pair=mysql2mysql \
     --out-root=results \
     --run-id=$(date +%Y%m%d_%H%M%S)
```

### 结果统计（待更新）

| 指标 | 数值 | 备注 |
|------|------|------|
| 单 case 平均执行时间 | TODO | 从 events.jsonl 的 caseStarted → caseFinished 计算 |
| 全部 3 case 总执行时间 | TODO | mysql2mysql 全量 |
| Playwright 启动开销 | TODO | 首次启动 vs 后续启动 |
| Step 耗时分布 | TODO | step1~step7 + build 各阶段平均耗时 |

**更新方式**：
```bash
# 提取 events.jsonl 中的时间戳，计算各阶段耗时
cat results/<runId>/events.jsonl | jq -r 'select(.event=="caseStarted" or .event=="caseFinished")'
```

---

## 4. 失败模式分类

### 收集方法

```bash
# 提取所有 stepFailed 事件
find results/ -name 'events.jsonl' -exec cat {} \; | \
  jq -r 'select(.event=="stepFailed") | .data.phenomenon' | \
  sort | uniq -c | sort -rn
```

### 失败模式 Top 3（待更新）

| 失败现象 | 出现次数 | 典型截图 | 根因分析 |
|---------|---------|---------|---------|
| TODO | TODO | TODO | TODO |

**更新时机**：完成阶段 1（至少 10 次运行）后统计。

---

## 5. 覆盖门禁状态

### 检查命令

```bash
java -cp "tis-e2e-test-executor/target/classes:$CP" \
  com.qlangtech.tis.e2e.matrix.CoverageCheckMain
```

### 结果统计（当前）

| 指标 | 状态 | 说明 |
|------|------|------|
| 覆盖门禁 | ⚠️ UNCOVERED | 其余 20 个端类型未启用 |
| 未覆盖的 reader 端类型 | 10 | postgres, oracle, sqlserver, mongodb, kafka, doris, dameng, kingbase, hdfs, maria |
| 未覆盖的 writer 端类型 | 17 | clickhouse, elasticsearch, doris, starrocks, kafka, odps, ... |

**目标**：启用更多端类型后，覆盖门禁变为 ✅ PASS。

---

## 6. Token 消耗对比（LLM 配置后更新）

### 假设场景

- **纯 agent 驱动**：每次运行都喂完整上下文（schema + case 描述 + 历史对话）
- **当前方案**：LLM 只介入生成阶段（一次性），运行期零 token

### 预期对比（待验证）

| 方案 | 单次运行 token 消耗 | 10 次运行总消耗 | 100 次运行总消耗 |
|------|-------------------|----------------|----------------|
| 纯 agent 驱动 | ~50k tokens | ~500k | ~5M |
| 当前方案（生成阶段） | ~10k tokens（一次性） | ~10k | ~10k |
| 当前方案（运行期） | 0 tokens | 0 | 0 |
| **节省比例** | - | **98%** | **99.8%** |

**验证方式**：
1. 配置 `matrix/llm.json`，记录 LLM API 返回的 token 统计
2. 对比"完全由 agent 生成并执行 case"的 token 消耗（需模拟或引用其他项目数据）

---

## 7. 数据更新计划

| 阶段 | 更新内容 | 时间节点 |
|------|---------|---------|
| 阶段 1 完成 | 执行性能、失败模式 Top 3 | mysql2mysql 全绿后 |
| 阶段 2 完成 | 本文档完整更新 | 数据收集完成 |
| 阶段 3 完成 | 新增端类型覆盖数据、覆盖门禁状态更新 | 启用 2+ 新端类型后 |
| LLM 配置 | Token 消耗对比 | 配置 llm.json 并生成 case 后 |

---

## 附录：数据源文件

- **Schema 采集结果**：`schema/all-endtypes/_index.json`
- **Case 生成记录**：`cases/<pairId>/index.json`（含 generatedBy）
- **执行事件流**：`results/<runId>/events.jsonl`
- **失败截图**：`results/<runId>/screenshots/`
