# TIS E2E 测试方案设计评审

## 背景

TIS 项目规模增长，需要 E2E 测试保证品质以获得市场认可。业界常见做法是在 Codex/Claude Code 中说明需求，完全委托 agent 执行测试，但这种方式存在不可控和 token 消耗问题。

本文档评审当前 TIS E2E 测试方案的设计理念、核心优势、改进方向。

## 方案对比：当前设计 vs 纯 agent 驱动

### 纯 agent 驱动方案的问题

| 问题 | 描述 | 影响 |
|------|------|------|
| **不可重现** | 每次跑测试都要重新推理，LLM 输出有随机性 | 同一个 case 可能今天过明天挂，无法作为回归测试基线 |
| **token 黑洞** | 每次执行都要喂完整上下文（schema + 历史对话） | 21 端类型 × N case × 每天多次运行 = 天文数字成本 |
| **调试噩梦** | 失败时无法区分是被测系统 bug 还是 agent 推理偏了 | 排查效率低，无法定位根因 |
| **CI 不可用** | 依赖外部 LLM 服务，网络/配额/API 变更都会导致 CI 失败 | 无法集成到持续集成流水线 |

### 当前方案核心优势

```
LLM 辅助生成（一次性成本） ──落盘──> 确定性回放（零成本、可 CI）
       ↓                                    ↓
  省人工编写 300+ case              可重现、可调试、可回归
```

**核心理念**：不是"让 AI 跑测试"，而是"让 AI 帮我写测试、我来跑测试"。

这是**工程化 AI 辅助测试**的正确姿势。

## 设计亮点

### 1. 发现式采集 + 覆盖门禁

**价值**：自动化测试的"圣杯"——新装 tpi 后自动纳入覆盖范围，不会因为忘记更新清单而漏测。

**机制**：
- `SchemaCollectorMain` 枚举 TIS 权威注册表（21 个端类型，零硬编码清单）
- `CoverageChecker` 断言每个有 reader 实现的端类型至少是某条 enabled 管道的源端、每个有 writer 实现的至少是目标端
- 未覆盖端类型 → `exit 1`（硬门禁）

**对比**：传统手工维护清单的 E2E 最容易烂在这里。

### 2. 产物落盘、阶段解耦

| 阶段 | 产物目录 | 解耦收益 |
|------|----------|----------|
| Schema 采集 | `schema/all-endtypes/` | schema 变化不用重新生成 case |
| Case 生成 | `cases/<pairId>/` | 人工审核/修正后复用，LLM 失败可降级到 builtin 模板 |
| Case 执行 | `results/<runId>/` | 确定性回放，运行期零 LLM，可重现、可 CI |

**降级策略**：
- LLM 主路径失败 → builtin 模板（mysql 有 3 条基线模板）
- 无模板 → incomplete 骨架（等 LLM 或人工补字段）

### 3. generatedBy 如实标注

**字段值**：`llm:<provider>` | `builtin-template:<name>` | `builtin-fallback:incomplete`

**价值**：
- 可追溯每个 case 的来源
- 出问题时知道优先怀疑谁（AI 生成的 vs 人工模板）
- 长期维护时评估 LLM 生成质量

### 4. verify 端点声明（v2）

**v1 问题**：JDBC 对比端点硬编码（192.168.28.200/order2/shop）

**v2 改进**：每个 case 自声明 `meta.verify`：

```json
{
  "verify": {
    "strategy": "jdbc | none",
    "source": { "host": "...", "port": 3306, "passwordRef": "MYSQL_PWD", "db": "order2" },
    "target": { "host": "...", "port": 3306, "passwordRef": "MYSQL_PWD", "db": "shop" }
  }
}
```

**价值**：走向多环境/多租户测试的必经之路。

## 改进方向

### 短期（工程完善）

#### 1. Case 修正反馈循环

**当前**：LLM 生成 → 人工修正 → 落盘复用 ✓

**建议**：
- 收集"LLM 生成错误、人工修正"的 diff
- 定期喂回 LLM 做 few-shot 示例
- 降低未来生成的错误率

**实现**：在 `cases/<pairId>/` 下增加 `corrections.jsonl`，记录每次人工修正的 before/after。

#### 2. 失败模式分类

**当前**：只记现象不分析原因 ✓（需求约定）

**建议**：
- 后期加"失败指纹"（phenomenon 的结构化特征）
- 聚合相同根因的失败
- 示例：10 个 case 都是"step3 超时" → 可能是同一个 UI 回归

**实现**：在 `RunEventWriter` 中对 `stepFailed.phenomenon` 做哈希或关键词提取。

#### 3. 增量执行

**当前**：`--all` 跑全部、`--pair` 跑一组

**建议**：
- `--failed-last-run`：只跑上次失败的 case
- `--affected-by <endType>`：schema 变化后只跑受影响的 pair
- `--since <runId>`：与指定 run 对比差异

**实现**：在 `E2eRunnerMain` 中读取上次 run 的 `events.jsonl`，过滤 case 列表。

### 中期（扩展能力）

#### 4. 端类型环境编排

**当前问题**：20 个端类型 availability=false，等人工准备环境。

**建议**：
- 用 Testcontainers 或 docker-compose 自动拉起可容器化的端类型
- 覆盖：mysql、postgres、mongodb、clickhouse、elasticsearch、kafka 等
- 只保留云服务端类型（odps、doris）需要人工配置

**收益**：
- 快速验证"多端类型"下的覆盖门禁和矩阵生成逻辑
- 新人 onboard 时一键启动完整环境

**实现路径**：
1. 在工程根增加 `docker-compose.yml`
2. `endpoints.json` 增加 `dockerImage` 字段（可选）
3. `E2eRunnerMain` 启动前检查 docker 容器状态，未启动则提示

#### 5. UI 变化自愈

**当前问题**：data-testid 变化导致 FormFiller 失败。

**建议**：
- 失败时截图 + DOM 快照喂 LLM
- 让它推理"哪个元素最可能是目标字段"
- 生成修正后的选择器，人工审核后更新 case

**实现**：
- `FormFiller` 失败时调用 `page.content()` 获取 HTML
- 喂 LLM prompt：`"原选择器 [data-testid='xxx'] 失败，DOM 结构如下：..., 推理新选择器"`
- 输出到 `cases/<pairId>/selector-fixes.json`，人工审核后合并到 case.json

### 长期（生态集成）

#### 6. TIS 插件开发者工作流集成

**目标**：新 tpi 提交 PR 时自动触发完整测试流。

**流程**：
```
PR 提交 → 采集 schema → 起草 pair → 生成 case → 跑测试 → PR comment 展示覆盖报告
```

**收益**：
- 倒逼插件开发者提供高质量的 schema 和示例配置
- 插件 bug 在合并前发现

**实现**：
- GitHub Actions workflow
- 在 PR comment 中展示：新增端类型、覆盖变化、失败 case 链接

#### 7. 故障定位辅助

**当前**：events.jsonl + screenshot 人工排查。

**建议**：
- 失败时自动收集 TIS 后端日志片段、浏览器 console、network 请求
- 喂 LLM 做"根因假设"（不自动修复，只给人类排查方向）

**示例输出**：
```
失败现象：step3 表单填充超时
后端日志：ERROR ... NullPointerException at MySQLDataSourceFactory.validate
Console：Uncaught TypeError: Cannot read property 'name' of undefined
推理：后端验证失败导致前端等待 getAllDesc 超时，检查 MySQLDataSourceFactory 的 validate 方法
```

**实现**：
- `CaseRunner` 失败时调用 `/api/logs?since=<caseStartTime>&level=ERROR`
- 调用 `page.evaluate(() => console.logs)`
- 拼接 prompt 喂 LLM，输出到 `results/<runId>/diagnosis/<caseId>.md`

## 适用边界

### 当前方案最适合

- **系统 schema 复杂、组合爆炸**（21 端类型确实是这种场景）
- **需要长期回归测试**（CI 每日跑、发版前跑）
- **UI 相对稳定**（data-testid 不频繁变化）

### 纯 agent 方案更适合

- **一次性探索测试**（新功能冒烟、临时验证）
- **需求频繁变化**（case 写完就过期）
- **团队没有测试工程师**（全靠产品经理用自然语言描述测试意图）

**结论**：TIS 属于前者，当前方案定位准确。

## 下一步行动

### 阶段 1：跑通 mysql2mysql（当前进行中）

**目标**：
- 3 个 case（basic-01, full-types-02, splitpk-03）全部跑绿
- 或明确哪些是已知 TIS bug、哪些是测试工具问题

**关键任务**：
- 解决 case2/case3 的 step3 表单填充超时问题
- 验证 JDBC 对比逻辑（dedupTargetRows）
- 稳定 BuildHistoryPage 的轮询等待逻辑

### 阶段 2：数据收集与指标统计

**目标**：为博客提供说服力数据。

**收集内容**：
- Schema 采集覆盖率（成功/失败 impl 数量）
- LLM vs builtin 生成的 case 比例
- 单次运行时间、token 消耗
- 每类失败的典型截图和现象

**产物**：`docs/metrics.md`（持续更新）

### 阶段 3：启用更多端类型

**目标**：验证"多端类型"下的覆盖门禁和矩阵生成逻辑。

**优先级**（按容器化难度排序）：
1. postgres（Testcontainers 一行代码）
2. mongodb（同上）
3. clickhouse（docker-compose）
4. elasticsearch（同上）
5. kafka（需要 zookeeper，稍复杂）

**验证点**：
- 覆盖门禁是否正确报告 UNCOVERED
- MatrixGenMain 生成的 pair 是否合理
- CaseGenMain 在无 builtin 模板时的降级行为

### 阶段 4：撰写博客

**时机**：至少完成阶段 1 + 阶段 2，最好完成阶段 3。

**博客结构**（草案）：
1. **问题**：插件化系统的 E2E 测试困境（组合爆炸 + 维护成本）
2. **误区**：为什么"纯 agent 驱动"不是答案（不可重现 + token 黑洞）
3. **方案**：AI 辅助生成 + 确定性回放的分层设计
4. **实战**：TIS 21 端类型的覆盖数据、踩坑经验
5. **开源**：框架抽取与推广（独立仓库）

**传播价值**：
- 不只是推广 TIS，而是解决通用问题
- 目标读者：所有做插件化系统/数据集成系统的团队

## 结论

当前方案是**工程化 AI 辅助测试的正确姿势**，核心优势在于：
- 一次性 LLM 成本换长期确定性回放
- 发现式采集 + 覆盖门禁保证不漏测
- 产物落盘、阶段解耦便于人工审核和 CI 集成

**唯一的"风险"是前期投入大**（采集器、矩阵生成器、runner、报表 UI），但这是**一次性投入换长期收益**——传统手写 300 个 case 的人力 + 后续维护成本，远超当前架构的开发成本。

这个项目值得开源成独立仓库，定位为"**插件化系统的 AI 辅助 E2E 测试框架**"。
