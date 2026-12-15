# TIS E2E 测试下一步行动计划

## 当前状态

- **已完成**：
  - 核心架构设计（采集器、矩阵生成、case 生成、runner、报表 UI）
  - mysql2mysql pair 的 3 个 case 生成
  - 多轮运行验证（results/ 下有 20261128/20261203 多次记录）

- **已知问题**：
  - case2/case3 的 step3 之后表单填充超时（README 第 7 条）
  - 其余 20 个端类型 availability=false（等环境准备）

## 阶段 1：跑通 mysql2mysql（优先级 P0）

### 目标

3 个 case 全部稳定通过，或明确区分：
- ✅ 测试通过（TIS 功能正常）
- 🐛 TIS bug（已知问题，测试预期失败）
- 🔧 测试工具问题（需修复 FormFiller 等）

### 关键任务

#### 1.1 调试 case2/case3 表单填充超时

**现象**：step3 之后超时（full-types 的 transfer 穿梭框、splitPk 下拉）

**排查步骤**：
1. 读取最近一次失败的 `results/<runId>/events.jsonl`，找到 `stepFailed` 事件
2. 查看对应截图 `results/<runId>/screenshots/<caseId>_step3_failed.png`
3. 在 `FormFiller` 中增加：
   - transfer 穿梭框的选择逻辑（`nz-transfer` 组件）
   - 下拉框的等待逻辑（确保选项加载完成）
4. 本地重跑验证：
   ```bash
   java -cp "..." com.qlangtech.tis.e2e.runner.E2eRunnerMain \
     --pair=mysql2mysql --case=mysql2mysql-full-types-02 --dry-run
   ```

**验收标准**：case2/case3 能跑到 step7（创建按钮），或明确是 TIS UI 的 bug。

#### 1.2 验证 JDBC 对比逻辑

**验证点**：
- `dedupTargetRows: true` 是否正确去重（目标表追加模式下多次 build 累积行数）
- `orderBy` 字段是否正确排序
- 空间类型（POINT/POLYGON）是否正确比对（已修复 MySQLDataSourceFactory）

**操作**：
```bash
# 跑 case1（basic）两遍，第二遍应该仍然 PASS（去重逻辑生效）
java -cp "..." com.qlangtech.tis.e2e.runner.E2eRunnerMain \
  --pair=mysql2mysql --case=mysql2mysql-basic-01
# 再跑一次，检查 assertResult 事件中的 rowComparison
```

**验收标准**：`assertResult.passed=true` 且 `differences=[]`。

#### 1.3 稳定 BuildHistoryPage 轮询

**当前问题**：构建历史列表页不自动轮询（README 第 5 条）

**验证点**：
- 等待构建完成的超时时间是否合理（当前逻辑？）
- 周期性点刷新按钮的间隔是否足够

**操作**：
- 读取 `BuildHistoryPage.java`，确认轮询逻辑
- 如果当前是手动点刷新，考虑改为自动轮询（`setInterval`）
- 增加超时保护（超过 5 分钟仍未成功/失败 → 记录 timeout）

**验收标准**：case1 在 build 阶段能稳定等到"成功"状态。

### 产出

- [ ] `results/<runId>/` 下至少一次全绿 run（3 个 case 都 passed）
- [ ] 或 `docs/known-issues.md` 明确记录：哪些失败是 TIS bug、哪些是工具待修复

## 阶段 2：数据收集与指标统计（优先级 P1）

### 目标

为后续博客提供说服力数据。

### 收集内容

#### 2.1 Schema 采集覆盖率

**运行**：
```bash
java -cp "..." com.qlangtech.tis.e2e.schema.SchemaCollectorMain
```

**记录**（到 `docs/metrics.md`）：
- 总端类型数：21
- 有 reader 实现的端类型数：11
- 有 writer 实现的端类型数：18
- Schema 采集成功数 / 失败数：49/50（失败的是 DataXHiveReader）
- 失败原因汇总（如 linker 字段 schema 生成报错）

#### 2.2 Case 生成统计

**运行**：
```bash
java -cp "..." com.qlangtech.tis.e2e.casegen.CaseGenMain --all-enabled
```

**记录**（到 `docs/metrics.md`）：
- 生成 case 总数：3（当前只启用 mysql2mysql）
- 按 `generatedBy` 分类：
  - `builtin-template:mysql-*`：3 个
  - `llm:*`：0 个（因 `matrix/llm.json` 未配置）
  - `builtin-fallback:incomplete`：0 个
- LLM 配置后重新统计（对比 token 消耗）

#### 2.3 执行性能

**运行**：
```bash
time java -cp "..." com.qlangtech.tis.e2e.runner.E2eRunnerMain --pair=mysql2mysql
```

**记录**（到 `docs/metrics.md`）：
- 单个 case 平均执行时间（从 events.jsonl 的 caseStarted → caseFinished）
- 全部 3 个 case 总执行时间
- Playwright 启动开销（首次启动 vs 后续启动）

#### 2.4 失败模式分类

**方法**：
- 收集 `results/*/events.jsonl` 中所有 `stepFailed` 事件
- 按 `phenomenon` 关键词分组（如"timeout", "selector not found", "assertion failed"）
- 统计每类失败的出现次数

**记录**（到 `docs/metrics.md`）：
- 失败模式 Top 3
- 每类失败的典型截图路径

### 产出

- [ ] `docs/metrics.md`（包含上述 4 类数据，持续更新）

## 阶段 3：启用更多端类型（优先级 P2）

### 目标

验证"多端类型"下的覆盖门禁和矩阵生成逻辑。

### 3.1 docker-compose 环境编排

**新增文件**：`/opt/misc/tis-e2e-test-executor/docker-compose.yml`

**内容**（示例）：
```yaml
version: '3.8'
services:
  postgres:
    image: postgres:14
    environment:
      POSTGRES_PASSWORD: test123
    ports:
      - "5432:5432"
  
  mongodb:
    image: mongo:6
    environment:
      MONGO_INITDB_ROOT_USERNAME: root
      MONGO_INITDB_ROOT_PASSWORD: test123
    ports:
      - "27017:27017"
  
  clickhouse:
    image: clickhouse/clickhouse-server:23
    ports:
      - "8123:8123"
      - "9000:9000"
```

**启动**：
```bash
cd /opt/misc/tis-e2e-test-executor
docker-compose up -d
```

### 3.2 更新 endpoints.json

**修改**：
```json
{
  "endType": "postgres",
  "availability": true,
  "dsImpl": "com.qlangtech.tis.plugin.ds.postgresql.PGDataSourceFactory",
  "verify": {
    "strategy": "jdbc",
    "defaultSource": {
      "host": "localhost",
      "port": 5432,
      "user": "postgres",
      "passwordRef": "POSTGRES_PWD",
      "db": "testdb"
    }
  },
  "fixture": {
    "ddl": "preconditions/postgres/basic_ddl.sql",
    "inserts": "preconditions/postgres/basic_inserts.sql"
  }
}
```

**对应新增**：
- `tis-e2e-test-executor/src/main/resources/preconditions/postgres/basic_ddl.sql`
- `tis-e2e-test-executor/src/main/resources/preconditions/postgres/basic_inserts.sql`

### 3.3 验证流程

**运行**：
```bash
# 1. 重新起草矩阵（应产出 mysql2postgres / postgres2mysql 等新 pair）
java -cp "..." com.qlangtech.tis.e2e.matrix.MatrixGenMain

# 2. 人工审核 matrix/pairs.json，启用 mysql2postgres
# 编辑：找到 {"id": "mysql2postgres", "enabled": false} → 改为 true

# 3. 覆盖校验（应通过，因为 postgres 既有 reader 也有 writer）
java -cp "..." com.qlangtech.tis.e2e.matrix.CoverageCheckMain

# 4. 生成 case（应产出 llm/builtin/incomplete 之一）
java -cp "..." com.qlangtech.tis.e2e.casegen.CaseGenMain --pair=mysql2postgres

# 5. 跑测试（dry-run 先验证表单填充）
java -cp "..." com.qlangtech.tis.e2e.runner.E2eRunnerMain \
  --pair=mysql2postgres --dry-run
```

**验收标准**：
- 覆盖门禁通过
- case 生成成功（即使是 incomplete 骨架也算成功）
- dry-run 能走到 step7

### 3.4 优先级排序

| 端类型 | 优先级 | 理由 |
|--------|--------|------|
| postgres | P2.1 | 容器化简单，有 reader+writer，代表性强 |
| mongodb | P2.2 | NoSQL 代表，验证非关系型数据源的 schema 采集 |
| clickhouse | P2.3 | 列式存储代表，常见作为 TIS 目标端 |
| elasticsearch | P2.4 | 搜索引擎代表，只有 writer（验证 strategy=none） |
| kafka | P2.5 | 消息队列代表，需要 zookeeper，环境稍复杂 |

### 产出

- [ ] `docker-compose.yml`
- [ ] 至少 2 个新端类型 availability=true（postgres + mongodb）
- [ ] 至少 1 个新 pair enabled 且 case 生成成功

## 阶段 4：撰写博客（优先级 P3）

### 时机

**最低要求**：完成阶段 1 + 阶段 2

**理想状态**：完成阶段 1 + 阶段 2 + 阶段 3

### 博客结构（草案）

#### 标题

《别让 AI 跑测试：插件化系统 E2E 测试的正确姿势》

或

《从 300 个端到端测试说起：AI 辅助测试的工程化实践》

#### 目录

1. **问题：插件化系统的 E2E 测试困境**
   - TIS 背景介绍（数据集成，21 个端类型）
   - 组合爆炸：N × M 源端目标端组合
   - 传统方案：手写 case（人力黑洞）+ 清单维护（容易漏测）

2. **误区：为什么"纯 agent 驱动"不是答案**
   - 业界做法：在 Codex/Claude Code 中委托 agent 跑测试
   - 四大问题：不可重现、token 黑洞、调试噩梦、CI 不可用
   - 数据对比（如果配置了 LLM）：
     - 纯 agent：每次运行消耗 X tokens
     - 当前方案：生成阶段 Y tokens（一次性），运行阶段 0 tokens

3. **方案：AI 辅助生成 + 确定性回放**
   - 核心理念：让 AI 帮我写测试，我来跑测试
   - 架构图：
     ```
     发现式采集 → 矩阵起草 → case 生成 → 确定性回放
           │          │          │            │
     SchemaCollector MatrixGen  CaseGen    E2eRunner
     （零硬编码）   （LLM增选） （落盘复用） （零LLM）
     ```
   - 四大设计亮点：
     - 发现式采集 + 覆盖门禁
     - 产物落盘、阶段解耦
     - generatedBy 如实标注
     - verify 端点声明

4. **实战：TIS 的覆盖数据与踩坑经验**
   - 覆盖情况：21 端类型 / 11 reader / 18 writer / 49 成功采集
   - 执行性能：单 case X 秒 / 全量 Y 秒
   - 失败模式：Top 3 + 典型截图
   - 已知问题：fastjson 陷阱、插件热替换、文件锁等（README 第 9 节）

5. **开源：框架抽取与推广**
   - 当前：TIS 专用（但架构通用）
   - 未来：抽取为独立仓库"插件化系统的 AI 辅助 E2E 测试框架"
   - 适用场景：任何插件化系统（数据集成、编辑器插件、构建工具等）
   - GitHub 地址（TODO）

6. **总结**
   - AI 在测试领域的正确定位：生成产物，而非实时推理
   - 工程化 AI 辅助测试的三要素：可重现、可审计、可 CI
   - 一次性投入换长期收益

### 产出

- [ ] `docs/blog-draft.md`（初稿）
- [ ] 配图：
  - 架构图（手绘或 draw.io）
  - 覆盖报告截图（CoverageCheckMain 输出）
  - 报表 UI 截图（localhost:4300）
  - 失败现象截图（从 results/ 中挑选典型案例）
- [ ] 发布平台：公众号 + 掘金 + 知乎 + GitHub Discussion

## 进度跟踪

| 阶段 | 预计工作量 | 当前状态 | 完成标志 |
|------|-----------|---------|---------|
| 阶段 1 | 2-3 天 | 🔄 进行中 | 3 个 case 全绿或问题明确 |
| 阶段 2 | 0.5 天 | ⏸️ 待开始 | docs/metrics.md 完成 |
| 阶段 3 | 3-5 天 | ⏸️ 待开始 | 至少 2 个新端类型启用 |
| 阶段 4 | 2-3 天 | ⏸️ 待开始 | 博客发布 |

## 注意事项

1. **环境前提**：
   - TIS 后端（localhost:8080）和前端（localhost:4200）必须常驻
   - 报表 UI（localhost:4300 + 3100）在开发期间常驻
   - MySQL 测试库（192.168.28.200）确保可达

2. **数据备份**：
   - 每次修改 `matrix/endpoints.json` 或 `pairs.json` 前先 git commit
   - `results/` 目录定期归档（保留最近 10 次 run，早期记录压缩存档）

3. **问题记录**：
   - 遇到新的"已知问题"及时更新 `README.md` 第 9 节
   - 典型失败截图同步到 `docs/failure-gallery/`（建议新增目录）

4. **LLM 配置**（可选）：
   - 如果要验证 LLM 生成能力，复制 `matrix/llm.json.example` → `llm.json`
   - 配置后重新跑 MatrixGenMain 和 CaseGenMain，对比 token 消耗

## 长期愿景

**框架独立**：将当前方案抽取为通用框架，服务于所有插件化系统的 E2E 测试需求。

**核心抽象**：
- `PluginRegistry`：替代 TisRuntimeBootstrap，支持任意插件加载机制
- `SchemaCollector`：泛化为"插件能力发现"，不限于 DataX reader/writer
- `MatrixGenerator`：泛化为"插件组合策略"，支持自定义覆盖规则
- `CaseGenerator`：支持自定义模板引擎（不限于 TIS 的 step1-step7 流程）
- `Runner`：支持 Playwright 之外的执行引擎（如 Selenium、Puppeteer）

**目标用户**：
- 数据集成系统（Airbyte、DataX、Flume 类似项目）
- IDE 插件生态（VSCode、IntelliJ IDEA 插件市场）
- 构建工具插件（Gradle、Maven 插件体系）
- 任何"核心 + 插件"架构的系统

**时间表**：
- 2026 Q2：TIS E2E 测试稳定运行（覆盖 10+ 端类型）
- 2026 Q3：框架抽取完成，独立仓库发布
- 2026 Q4：社区推广，争取 2-3 个外部项目试用
