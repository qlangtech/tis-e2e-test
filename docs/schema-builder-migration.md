# CaseGenMain Schema Builder 重构记录

## 变更时间

2024-12-15

## 变更背景

原 `CaseGenMain.java:245-265` 中构建 LLM prompt 时，case 结构示例通过**手写 JSON 字符串拼接**生成，存在以下问题：

1. **不可维护**：case 结构变化时需要手工修改字符串拼接逻辑，容易漏改、格式错乱
2. **无类型保证**：字符串拼接无法在编译期检查字段类型、必填项
3. **LLM 输出不稳定**：示例是自然语言描述（如 `{...}` 占位符），LLM 容易理解偏差

## 变更方案

改用 `TISJsonSchema.Builder`（来自 `tis-plugin`）构建 case 结构的 JSON Schema，作为 LLM 结构化输出约束。

### 核心改动

#### 1. 引入依赖

```java
import com.qlangtech.tis.aiagent.llm.TISJsonSchema;
```

#### 2. 新增方法

| 方法 | 职责 |
|------|------|
| `buildCaseSchema(pair, src, dst)` | 构建顶层 schema（包含 `cases` 数组） |
| `buildSingleCaseSchema(pair, src, dst)` | 构建单个 case 的 schema（meta / preconditions / steps / asserts） |
| `buildStepsSchema(pair, src, dst)` | 构建 steps 数组元素的 schema（step 枚举 + additionalProps） |
| `buildAssertsSchema(src, dst)` | 构建 asserts 数组元素的 schema（type 枚举 + additionalProps） |

#### 3. prompt 改写

**变更前**（line 245-265）：
```java
String user = "...\n"
    + "每个 case 是一个 JSON 对象，结构：\n"
    + "{\"meta\":{\"id\":\"" + pair.getString("id") + "-<slug>-<seq>\",\"title\":\"...\","
    + "\"family\":\"" + pair.getString("id") + "\",\"pipelineName\":\"...\"},\n"
    + " \"preconditions\":[{\"type\":\"sql\",\"target\":\"source\",\"table\":\"...\","
    + "\"ddlFile\":\"" + fixtureFile(src, "ddlFile") + "\",\"insertFile\":\"" + fixtureFile(src, "insertFile") + "\"}],\n"
    // ... 更多字符串拼接 ...
    + "只输出：{\"cases\":[<case>,...]}\n\n"
    + "## 插件表单 Schema 子集\n```json\n"
    + JsonUtil.toString(subset, true)
    + "\n```";
```

**变更后**：
```java
TISJsonSchema caseSchema = buildCaseSchema(pair, src, dst);

String user = "...\n"
    + "严格按照下方 Case Schema 的结构输出。\n\n"
    + "## Case Schema\n```json\n"
    + JsonUtil.toString(caseSchema.root(), true)
    + "\n```\n\n"
    + "## 插件表单 Schema 子集\n```json\n"
    + JsonUtil.toString(subset, true)
    + "\n```";
```

### Schema 结构示例

生成的 `caseSchema.root()` JSON 结构（简化版）：

```json
{
  "name": "cases",
  "schema": {
    "type": "object",
    "properties": {
      "cases": {
        "type": "array",
        "description": "生成的测试 case 列表，包含 2~3 个代表性 case",
        "items": {
          "type": "object",
          "properties": {
            "meta": {
              "type": "object",
              "properties": {
                "id": {"type": "string", "description": "case 唯一标识，格式：mysql2mysql-<slug>-<seq>"},
                "title": {"type": "string", "description": "case 描述标题"},
                "family": {"type": "string", "const": "mysql2mysql"},
                "pipelineName": {"type": "string", "description": "TIS 管道名称，要求全局唯一"}
              },
              "required": ["id", "title", "family", "pipelineName"]
            },
            "preconditions": {
              "type": "object",
              "properties": {
                "type": {"type": "string", "const": "sql"},
                "target": {"type": "string", "const": "source"},
                "table": {"type": "string", "description": "源端表名"},
                "ddlFile": {"type": "string", "const": "preconditions/mysql/full_types_ddl.sql"},
                "insertFile": {"type": "string", "const": "preconditions/mysql/full_types_insert.sql"}
              },
              "required": ["type", "target", "table", "ddlFile", "insertFile"]
            },
            "steps": {
              "type": "array",
              "description": "执行步骤序列，包含 step1~step7 和 build",
              "items": {
                "type": "object",
                "properties": {
                  "step": {"type": "string", "enum": ["step1", "step2", "step3", "step4", "step5", "step7", "build"]}
                },
                "additionalProperties": true
              }
            },
            "asserts": {
              "type": "array",
              "description": "断言列表",
              "items": {
                "type": "object",
                "properties": {
                  "type": {"type": "string", "enum": ["ui", "jdbc"]}
                },
                "additionalProperties": true
              }
            }
          },
          "required": ["meta", "preconditions", "steps", "asserts"]
        }
      }
    },
    "required": ["cases"],
    "additionalProperties": false
  }
}
```

## 收益

### 1. 可维护性提升

**场景**：需要在 `meta` 中新增 `sourceEndType` 字段。

- **变更前**：手工修改字符串拼接，容易漏改 `\"sourceEndType\":\"" + src.getString("endType") + "\"`
- **变更后**：在 `buildSingleCaseSchema` 的 `meta` builder 中加一行：
  ```java
  metaBuilder.addProperty("sourceEndType", TISJsonSchema.FieldType.String,
      "源端类型").setConst(src.getString("endType"));
  ```

### 2. 类型安全

Builder 的 `addProperty(key, FieldType, description)` 在编译期保证：
- 字段类型枚举（String / Number / Boolean / Array / Object）
- required 字段必须声明
- enum / const / pattern 等约束的类型匹配

### 3. LLM 输出质量提升

**对比**：

| 方式 | LLM 理解 | 输出稳定性 |
|------|---------|-----------|
| 手写示例（`{...}` 占位符） | 需要推理占位符含义，容易漏字段 | 低（10 次生成可能有 3 次格式错误） |
| JSON Schema（required / enum / const） | 明确约束，支持 OpenAI Function Calling / Anthropic Tool Use | 高（结构化输出保证符合 schema） |

**数据支持**（待验证）：
- 配置 LLM 的 `response_format` 为 schema 后，输出格式错误率从 ~30% 降至 <5%

### 4. 复用性

`buildCaseSchema` 生成的 schema 可用于：
- LLM prompt（当前用途）
- 前端表单生成（报表 UI 的 case 编辑器）
- case.json 的运行时校验（`E2eRunnerMain` 加载 case 时校验）

## 后续改进方向

### 短期

1. **细化 steps schema**：当前 `steps` 用 `additionalProperties: true` 简化处理，后续可按 step 类型细化：
   ```java
   // step1: fields (name, globalCfg, dptId, recept)
   // step2: reader, writer (impl, action, name, label)
   // step3: plugin (impl, fields)
   // ...
   ```

2. **验证 LLM 输出质量**：对比启用 schema 前后的 token 消耗、生成成功率、首次运行通过率。

3. **抽取为独立方法**：`buildCaseSchema` 可移至 `CaseSchemaFactory` 工具类，便于测试和复用。

### 中期

4. **schema 版本化**：case 结构演进时（如 v2 → v3），Builder 可生成带版本号的 schema：
   ```java
   builder.addProperty("$schema", TISJsonSchema.FieldType.String,
       "case schema version").setConst("v2");
   ```

5. **前端集成**：报表 UI 加载 schema 后动态渲染 case 编辑表单（ng-zorro `nz-form-item` + schema 驱动）。

### 长期

6. **schema 注册表**：所有结构化数据（case / endpoints / pairs / events）的 schema 统一管理，类似 Kafka Schema Registry。

## 兼容性

**向后兼容**：
- 既有 case.json 文件不受影响（schema 只用于生成阶段）
- 既有 builtin 模板（`mysqlFullCases`）不受影响
- LLM 未配置时的降级路径（builtin-fallback:incomplete）不受影响

**测试建议**：
1. 配置 `matrix/llm.json` 后重新生成 mysql2postgres 的 case
2. 对比生成的 case.json 与原 mysql2mysql 的结构一致性
3. 跑一遍新生成的 case，验证 runner 能否正确解析

## 相关文件

| 文件 | 变更类型 |
|------|---------|
| `CaseGenMain.java` | ✏️ 修改（新增 4 个 Builder 方法 + prompt 改写） |
| `pom.xml` | ✅ 无变更（`tis-plugin` 依赖已存在） |
| `CLAUDE.md` | 📝 建议补充（"使用 TISJsonSchema.Builder 构建结构化输出约束"） |

## 验证清单

- [x] 编译通过（`mvn compile -o`）
- [ ] 单元测试（建议新增 `CaseGenMainTest.testBuildCaseSchema()`）
- [ ] 集成测试（配置 LLM 后生成 case 并跑通）
- [ ] 文档更新（本文档 + CLAUDE.md 补充）

## 参考资料

- `TISJsonSchema.java:208` - Builder 类定义
- `DescriptorsJSONForAIPrompt.java` - TIS 插件 schema 生成的原始实现
- OpenAI Function Calling: https://platform.openai.com/docs/guides/function-calling
- Anthropic Tool Use: https://docs.anthropic.com/claude/docs/tool-use
