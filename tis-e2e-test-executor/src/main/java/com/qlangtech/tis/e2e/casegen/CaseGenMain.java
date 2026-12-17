/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express
 * or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.qlangtech.tis.e2e.casegen;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.qlangtech.tis.aiagent.llm.TISJsonSchema;
import com.qlangtech.tis.e2e.RootPaths;
import com.qlangtech.tis.e2e.matrix.CoverageChecker;
import com.qlangtech.tis.trigger.util.JsonUtil;
import org.apache.commons.io.FileUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * M3：Case 生成器（矩阵 + LLM 驱动）。
 *
 * <p>设计文档测试要求 2/5：按 schema 由模型拣选代表性 case、生成一次持久化复用。
 * 主路径 = LLMProvider 按 pair 喂 schema 子集（该 pair 的 reader+writer+ds+common，
 * 省 token）生成 case.json；降级路径 = {@link CaseTemplates} 注册表按 endpoints.json
 * {@code caseTemplate} 声明分发（基线 case 清单由源端 fixture.baselines 数据声明，
 * pipeline 零 endType 特判；未注册 / 端点声明不满足 → incomplete 骨架，标注需 LLM
 * 或人工补全）。{@code meta.generatedBy} 如实标注产物来源。
 *
 * <pre>
 * # 生成单条 pair 的 case（--pair）
 * exec:java -Dexec.mainClass=com.qlangtech.tis.e2e.casegen.CaseGenMain \
 *   -Dexec.cleanupDaemonThreads=false -Dexec.args="--pair=mysql2mysql"
 * # 生成全部 enabled pair
 * ... -Dexec.args="--all-enabled"
 * </pre>
 *
 * @author e2e
 */
public class CaseGenMain {

    static final String MATRIX_ENDPOINTS = "matrix/endpoints.json";
    static final String MATRIX_PAIRS = "matrix/pairs.json";
    static final String SCHEMA_INDEX = "schema/all-endtypes/_index.json";
    static final String SCHEMA_DIR = "schema/all-endtypes";
    static final String CASES_DIR = "cases";

    /**
     * step1 环境事实（可在 matrix/env.json 覆盖）：globalCfg 选项 label =
     * 实例 displayName；dptId 选项 label = Department.fullName，val = dptId。
     */
    static final String ENV_GLOBAL_CFG = "datax-global-config";
    static final String ENV_DPT_ID = "/2dfire/mis_centre";
    static final String ENV_RECEPT = "e2e-tester";

    public static void main(String[] args) throws Exception {
        String onlyPair = null;
        boolean allEnabled = false;
        for (String arg : args) {
            if (arg.startsWith("--pair=")) {
                onlyPair = arg.substring("--pair=".length());
            } else if (arg.equals("--all-enabled")) {
                allEnabled = true;
            }
        }
        if (onlyPair == null && !allEnabled) {
            System.out.println("usage: CaseGenMain --pair=<pairId> | --all-enabled");
            return;
        }

        JSONObject index = loadJson(RootPaths.resolve(SCHEMA_INDEX), "schema index（先跑 SchemaCollectorMain）");
        JSONArray endpoints = loadArray(RootPaths.resolve(MATRIX_ENDPOINTS), MATRIX_ENDPOINTS + "（先跑 MatrixGenMain）");
        JSONArray pairs = loadArray(RootPaths.resolve(MATRIX_PAIRS), MATRIX_PAIRS + "（先跑 MatrixGenMain）");

        List<JSONObject> selected = new ArrayList<>();
        for (int i = 0; i < pairs.size(); i++) {
            JSONObject p = pairs.getJSONObject(i);
            if (onlyPair != null) {
                if (onlyPair.equals(p.getString("id"))) {
                    if (!p.getBooleanValue("enabled")) {
                        System.out.println("WARN pair [" + onlyPair + "] enabled=false，仍按显式指定生成");
                    }
                    selected.add(p);
                }
            } else if (p.getBooleanValue("enabled")) {
                selected.add(p);
            }
        }
        if (selected.isEmpty()) {
            throw new IllegalStateException(onlyPair != null
                    ? "pair not found: " + onlyPair
                    : "no enabled pairs in " + MATRIX_PAIRS);
        }

        // 全量覆盖校验只报告不阻断（单 pair 生成合法）；CI 硬门禁是 CoverageCheckMain
        CoverageChecker.Report report = CoverageChecker.fullCheck(index, pairs);
        System.out.println(report.render());

        Optional<LlmFactory.Llm> llm = LlmFactory.create(RootPaths.resolve("matrix/llm.json"));

        for (JSONObject pair : selected) {
            CoverageChecker.checkPair(pair, index); // pair 级硬校验，fail-fast
            generateForPair(pair, index, endpoints, llm);
        }
        System.out.println("case generation done: " + selected.size() + " pair(s)");
    }

    // ---------- 单 pair 生成 ----------

    private static void generateForPair(JSONObject pair, JSONObject index, JSONArray endpoints,
                                        Optional<LlmFactory.Llm> llm) throws Exception {
        String pairId = pair.getString("id");
        JSONObject src = endpointOf(endpoints, pair.getString("source"));
        JSONObject dst = endpointOf(endpoints, pair.getString("target"));
        System.out.println("\n==== generate cases for pair [" + pairId + "] "
                + src.getString("endType") + " -> " + dst.getString("endType") + " ====");

        // schema 子集：lean（喂 LLM prompt）+ full（供 CaseValidator 强校验，含被 lean 过滤字段）
        JSONObject subset = buildSubset(index, src, dst, "schemaFile");
        JSONObject fullSubset = buildSubset(index, src, dst, "schemaFullFile");
        String subsetHash = md5(JsonUtil.toString(subset, false));

        Path pairDir = RootPaths.resolve(CASES_DIR).resolve(pairId);
        Files.createDirectories(pairDir);

        // 生成 case 集：LLM 主路径 → builtin 模板降级
        List<JSONObject> cases = null;
        String generatedBy = null;
        if (llm.isPresent()) {
            try {
                List<JSONObject> llmCases = generateWithLlm(llm.get(), pair, src, dst, subset);
                // 生成产物确定性门禁：违规 → 降级 builtin（ violations 随 WARN 留痕）
                validateAll(llmCases, fullSubset, src, dst, true);
                cases = llmCases;
                generatedBy = llm.get().tag();
                System.out.println("llm generated cases: " + cases.size());
            } catch (Exception e) {
                System.err.println("WARN llm generation fail -> builtin fallback: " + e.getMessage());
                cases = null;
            }
        } else {
            cases = null;
        }
        if (cases == null) {
            TemplateResult tr = builtinTemplate(pair, src, dst);
            // 模板是我们自己的代码，违规 = 工程 bug，fail-loud 而不是静默降级
            validateAll(tr.cases, fullSubset, src, dst, false);
            cases = tr.cases;
            generatedBy = tr.generatedBy;
        }

        // 落盘 + prompt.md 归档
        JSONArray caseIndex = new JSONArray();
        for (JSONObject caseJson : cases) {
            caseJson.getJSONObject("meta").put("sourceEndType", src.getString("endType"));
            caseJson.getJSONObject("meta").put("targetEndType", dst.getString("endType"));
            if (!caseJson.getJSONObject("meta").containsKey("generatedBy")
                    || "TEMPLATE".equals(caseJson.getJSONObject("meta").getString("generatedBy"))) {
                caseJson.getJSONObject("meta").put("generatedBy", generatedBy);
            }
            caseJson.getJSONObject("meta").put("schemaBundleHash", subsetHash);

            String caseId = caseJson.getJSONObject("meta").getString("id");
            Path caseDir = pairDir.resolve(caseId);
            Files.createDirectories(caseDir);
            Path caseFile = caseDir.resolve("case.json");
            FileUtils.writeStringToFile(caseFile.toFile(), JsonUtil.toString(caseJson, true), StandardCharsets.UTF_8);
            System.out.println("case written: " + RootPaths.projectRoot().relativize(caseFile));
            caseIndex.add(caseId);
        }
        FileUtils.writeStringToFile(pairDir.resolve("index.json").toFile(),
                JsonUtil.toString(caseIndex, true), StandardCharsets.UTF_8);
        writePromptArchive(pair, src, dst, subset, pairDir.resolve("prompt.md"));
    }

    private static JSONObject buildSubset(JSONObject index, JSONObject src, JSONObject dst,
                                          String fileKey) throws IOException {
        Set<String> impls = new LinkedHashSet<>();
        addIfNotNull(impls, src.getString("readerImpl"));
        addIfNotNull(impls, dst.getString("writerImpl"));
        addIfNotNull(impls, src.getString("dsImpl"));
        addIfNotNull(impls, dst.getString("dsImpl"));

        JSONArray implIndex = index.getJSONArray("impls");
        for (int i = 0; i < implIndex.size(); i++) {
            JSONObject r = implIndex.getJSONObject(i);
            if ("common".equals(r.getString("role"))) {
                impls.add(r.getString("impl"));
            }
        }

        JSONObject subset = new JSONObject(true);
        for (String impl : impls) {
            Optional<JSONObject> record = findImplRecord(implIndex, impl);
            if (!record.isPresent()) {
                System.err.println("WARN impl not in schema index (re-run SchemaCollectorMain): " + impl);
                continue;
            }
            Path schemaFile = RootPaths.resolve(SCHEMA_DIR).resolve(record.get().getString(fileKey));
            subset.put(impl, JSON.parseObject(
                    FileUtils.readFileToString(schemaFile.toFile(), StandardCharsets.UTF_8)));
        }
        return subset;
    }

    private static Optional<JSONObject> findImplRecord(JSONArray implIndex, String impl) {
        for (int i = 0; i < implIndex.size(); i++) {
            JSONObject r = implIndex.getJSONObject(i);
            if (impl.equals(r.getString("impl"))) {
                return Optional.of(r);
            }
        }
        return Optional.empty();
    }

    // ---------- LLM 主路径 ----------
    /** transformer UDF 清单 prompt（从采集索引 transformers role 生成：displayName + impl + 字段 keys） */
    private static String transformerListPrompt() {
        try {
            JSONObject index = loadJson(RootPaths.resolve(SCHEMA_DIR + "/_index.json"), "schema index");
            StringBuilder sb = new StringBuilder();
            JSONArray impls = index.getJSONArray("impls");
            for (int i = 0; i < impls.size(); i++) {
                JSONObject r = impls.getJSONObject(i);
                if (!"transformer".equals(r.getString("role"))) {
                    continue;
                }
                JSONObject full = loadJson(RootPaths.resolve(SCHEMA_DIR).resolve(
                        r.getString("schemaFullFile")), "transformer full schema");
                JSONObject props = full.getJSONObject("jsonSchema").getJSONObject("schema")
                        .getJSONObject("properties").getJSONObject("vals").getJSONObject("properties");
                sb.append("- ").append(r.getString("displayName"))
                        .append(" (impl: ").append(r.getString("impl")).append("), 字段: ");
                sb.append(String.join(", ", props.keySet()));
                sb.append("\n");
            }
            return sb.toString();
        } catch (Exception e) {
            return "(transformer 清单加载失败，skip=true 跳过 transformer 配置)";
        }
    }


    private static List<JSONObject> generateWithLlm(LlmFactory.Llm llm, JSONObject pair,
                                                    JSONObject src, JSONObject dst, JSONObject subset) {
        // 构建 case 结构的 JSON Schema（供 LLM 结构化输出）
        TISJsonSchema caseSchema = buildCaseSchema(pair, src, dst);

        String system = "你是 TIS 数据集成平台的端到端测试架构师，严格按照给定的 JSON Schema 输出，不要输出任何其他文本。";
        String user = "为一条数据同步管道设计端到端测试 Case（Playwright 驱动真实 UI 执行）。\n\n"
                + "## 管道\n"
                + "pair: " + pair.getString("id") + "\n"
                + "源端类型: " + src.getString("endType") + "，reader 插件: " + src.getString("readerImpl") + "\n"
                + "目标端类型: " + dst.getString("endType") + "，writer 插件: " + dst.getString("writerImpl") + "\n"
                + "源端数据源实例: " + dsInstanceName(src, "source") + "（step2/step3 使用）\n"
                + "目标端数据源实例: " + dsInstanceName(dst, "target") + "（step2/step5 使用）\n"
                + "表单字段 key 与前端 data-testid 一一对应；值类型：text|number|bool|enum|enumByLabel|secret。\n"
                + "字段合法取值/默认值以 jsonSchema 为准（enum 的 label 在选项里）；"
                + "schema 未列出的字段一律使用平台默认值，不要在输出中出现。\n\n"
                + "## 输出要求\n"
                + "生成 2~3 个有代表性的 case，覆盖：正常全量基线、字段类型敏感表、并发切分（如 reader 支持 splitPk）。\n"
                + "每个 case 的 step4.transformer 分配恰好 2 个 transformer 算子（udfs 数组），"
                + "从下方 Transformer 算子清单中选择，fields 按 UDF 的 jsonSchema 生成"
                + "（from 选源端已有列，to.name 为虚拟列名，命名规范：源列名+后缀）；"
                + "不同 case 尽量分配不同的算子组合，以提升算子覆盖面。"
                + "to 字段声明为对象 {name: 虚拟列名} 即可，类型信息由平台推导。\n"
                + "严格按照下方 Case Schema 的结构输出。\n\n"
                + "## Transformer 算子清单（每个 case 选 2 个）\n"
                + transformerListPrompt() + "\n\n"
                + "## Case Schema\n```json\n"
                + JsonUtil.toString(caseSchema.root(), true)
                + "\n```\n\n"
                + "## 插件表单 Schema 子集\n```json\n"
                + JsonUtil.toString(subset, true)
                + "\n```";

        JSONObject resp = llm.chatJson(system, user);
        JSONArray arr = resp.getJSONArray("cases");
        if (arr == null || arr.isEmpty()) {
            throw new IllegalStateException("llm response missing cases array");
        }
        List<JSONObject> cases = new ArrayList<>();
        for (int i = 0; i < arr.size(); i++) {
            cases.add(arr.getJSONObject(i));
        }
        return cases;
    }

    /**
     * 逐 case 过 {@link CaseValidator} 确定性门禁。
     *
     * @param degradeOnViolation true: 违规抛 IllegalStateException（LLM 路径 → 调用方降级 builtin）
     *                           false: 模板路径，违规即工程 bug，直接 fail-loud
     */
    private static void validateAll(List<JSONObject> cases, JSONObject fullSubset,
                                    JSONObject src, JSONObject dst, boolean degradeOnViolation) {
        List<String> violations = new ArrayList<>();
        for (JSONObject c : cases) {
            violations.addAll(CaseValidator.validate(c, fullSubset, src, dst));
        }
        if (!violations.isEmpty()) {
            String msg = "case schema violations (" + violations.size() + "):\n  "
                    + String.join("\n  ", violations);
            if (degradeOnViolation) {
                throw new IllegalStateException(msg);
            }
            throw new IllegalStateException("builtin template bug — " + msg);
        }
    }

    /**
     * 构建 Case 结构的 JSON Schema（供 LLM 结构化输出约束）
     */
    private static TISJsonSchema buildCaseSchema(JSONObject pair, JSONObject src, JSONObject dst) {
        TISJsonSchema.Builder builder = TISJsonSchema.Builder.create("cases", Optional.empty());

        // 顶层：cases 数组
        builder.addProperty("cases", TISJsonSchema.FieldType.Array,
                        "生成的测试 case 列表，包含 2~3 个代表性 case")
                .setItems(buildSingleCaseSchema(pair, src, dst));

        return builder.build();
    }

    /**
     * 构建单个 Case 的 schema
     */
    private static TISJsonSchema buildSingleCaseSchema(JSONObject pair, JSONObject src, JSONObject dst) {
        TISJsonSchema.Builder caseBuilder = TISJsonSchema.Builder.create("case", Optional.of("cases"));

        // meta 字段
        caseBuilder.addObjectProperty("meta", metaBuilder -> {
            metaBuilder.addProperty("id", TISJsonSchema.FieldType.String,
                    "case 唯一标识，格式：" + pair.getString("id") + "-<slug>-<seq>，如 mysql2mysql-basic-01");
            metaBuilder.addProperty("title", TISJsonSchema.FieldType.String, "case 描述标题");
            metaBuilder.addProperty("family", TISJsonSchema.FieldType.String,
                    "所属 pair family").setConst(pair.getString("id"));
            metaBuilder.addProperty("pipelineName", TISJsonSchema.FieldType.String,
                    "TIS 管道名称，要求全局唯一");
        });

        // preconditions 字段
        caseBuilder.addObjectProperty("preconditions", preBuilder -> {
            preBuilder.addProperty("type", TISJsonSchema.FieldType.String,
                    "前置条件类型").setConst("sql");
            preBuilder.addProperty("target", TISJsonSchema.FieldType.String,
                    "执行目标").setConst("source");
            preBuilder.addProperty("table", TISJsonSchema.FieldType.String,
                    "源端表名");
            preBuilder.addProperty("ddlFile", TISJsonSchema.FieldType.String,
                    "DDL 文件路径").setConst(fixtureFile(src, "ddlFile"));
            preBuilder.addProperty("insertFile", TISJsonSchema.FieldType.String,
                    "INSERT 文件路径").setConst(fixtureFile(src, "insertFile"));
        });

        // steps 字段
        caseBuilder.addProperty("steps", TISJsonSchema.FieldType.Array,
                        "执行步骤序列，包含 step1~step7 和 build")
                .setItems(buildStepsSchema(pair, src, dst));

        // asserts 字段
        caseBuilder.addProperty("asserts", TISJsonSchema.FieldType.Array, "断言列表")
                .setItems(buildAssertsSchema(src, dst));

        return caseBuilder.build();
    }

    /**
     * 构建 steps 的 schema（简化版，只约束关键字段）
     */
    private static TISJsonSchema buildStepsSchema(JSONObject pair, JSONObject src, JSONObject dst) {
        TISJsonSchema.Builder stepBuilder = TISJsonSchema.Builder.create("step", Optional.of("steps"));

        stepBuilder.addProperty("step", TISJsonSchema.FieldType.String, "步骤标识")
                .setValEnums("step1", "step2", "step3", "step4", "step5", "step7", "build");

        // step1: fields (name, globalCfg, dptId, recept)
        // step2: reader, writer (impl, action, name, label)
        // step3: plugin (impl, fields)
        // step4: tables, transformer
        // step5: plugin (impl, fields)
        // step7: action
        // build: trigger, successText, timeoutMs

        // 这里简化为允许 additionalProperties，让 LLM 根据 step 类型填充
        stepBuilder.enableAdditionalProps();

        return stepBuilder.build();
    }

    /**
     * 构建 asserts 的 schema
     */
    private static TISJsonSchema buildAssertsSchema(JSONObject src, JSONObject dst) {
        TISJsonSchema.Builder assertBuilder = TISJsonSchema.Builder.create("assert", Optional.of("asserts"));

        assertBuilder.addProperty("type", TISJsonSchema.FieldType.String,
                        "断言类型")
                .setValEnums("ui", "jdbc");

        // ui 断言：expect 字段
        // jdbc 断言：sourceTable, targetTable, orderBy, dedupTargetRows
        assertBuilder.enableAdditionalProps();

        return assertBuilder.build();
    }

    // ---------- builtin 降级路径 ----------

    private static final class TemplateResult {
        final List<JSONObject> cases;
        final String generatedBy;

        TemplateResult(List<JSONObject> cases, String generatedBy) {
            this.cases = cases;
            this.generatedBy = generatedBy;
        }
    }

    private static TemplateResult builtinTemplate(JSONObject pair, JSONObject src, JSONObject dst) {
        String template = src.getString("caseTemplate") != null
                ? src.getString("caseTemplate") : dst.getString("caseTemplate");
        List<JSONObject> cases = new ArrayList<>();
        try {
            Optional<String> tag = CaseTemplates.dispatch(template, pair, src, dst, cases);
            if (tag.isPresent()) {
                return new TemplateResult(cases, tag.get());
            }
            System.err.println("WARN pair [" + pair.getString("id") + "] caseTemplate [" + template
                    + "] not registered (needs LLM or human-authored template) -> incomplete skeleton");
        } catch (Exception e) {
            System.err.println("WARN template [" + template + "] not applicable for pair ["
                    + pair.getString("id") + "] -> incomplete skeleton: " + e.getMessage());
        }
        return new TemplateResult(
                List.of(incompleteSkeleton(pair, src, dst)), "builtin-fallback:incomplete");
    }

    /**
     * 非 mysql pair 且无 LLM 时的骨架：可执行步骤照常，step3/step5 字段留空标注补全
     */
    static JSONObject incompleteSkeleton(JSONObject pair, JSONObject src, JSONObject dst) {
        String pairId = pair.getString("id");
        String srcDs = dsInstanceName(src, "source");
        String dstDs = dsInstanceName(dst, "target");

        JSONObject c = new JSONObject(true);
        JSONObject meta = new JSONObject(true);
        meta.put("id", pairId + "-incomplete-01");
        meta.put("title", pairId + " 骨架（step3/step5 字段需 LLM 或人工补全）");
        meta.put("family", pairId);
        meta.put("pipelineName", src.getString("endType") + "_" + dst.getString("endType") + "_e2e_incomplete");
        meta.put("passwordRef", verifyOf(src, "passwordRef", null));
        meta.put("generatedBy", "TEMPLATE");
        meta.put("incomplete", true);
        meta.put("verify", jdbcVerifyMeta(src, dst, srcDs, dstDs));
        c.put("meta", meta);

        JSONArray steps = new JSONArray();
        steps.add(simpleStep("step1", new JSONObject(true)
                .fluentPut("name", meta.getString("pipelineName"))
                .fluentPut("globalCfg", ENV_GLOBAL_CFG)
                .fluentPut("dptId", ENV_DPT_ID)
                .fluentPut("recept", ENV_RECEPT), "fields"));
        JSONObject step2 = new JSONObject(true);
        step2.put("step", "step2");
        step2.put("reader", new JSONObject(true)
                .fluentPut("impl", src.getString("dsImpl"))
                .fluentPut("action", "useExisting")
                .fluentPut("name", srcDs)
                .fluentPut("label", src.getString("label")));
        step2.put("writer", new JSONObject(true)
                .fluentPut("impl", dst.getString("dsImpl"))
                .fluentPut("action", "useExisting")
                .fluentPut("name", dstDs)
                .fluentPut("label", dst.getString("label")));
        steps.add(step2);
        steps.add(simpleStep("step3", new JSONObject(true)
                .fluentPut("impl", src.getString("readerImpl"))
                .fluentPut("fields", new JSONObject(true)), "plugin"));
        steps.add(simpleStep("step4", new JSONObject(true), "tables"));
        steps.add(simpleStep("step5", new JSONObject(true)
                .fluentPut("impl", dst.getString("writerImpl"))
                .fluentPut("fields", new JSONObject(true)), "plugin"));
        steps.add(simpleStep("step7", new JSONObject(true).fluentPut("action", "create"), "action"));
        steps.add(simpleStep("build", new JSONObject(true)
                .fluentPut("trigger", true).fluentPut("successText", "成功")
                .fluentPut("timeoutMs", 900000), "trigger"));
        c.put("steps", steps);

        JSONArray asserts = new JSONArray();
        asserts.add(new JSONObject(true).fluentPut("type", "ui")
                .fluentPut("expect", "buildProgressLiteralState=成功"));
        c.put("asserts", asserts);
        return c;
    }

    private static JSONObject simpleStep(String stepName, JSONObject payload, String payloadKey) {
        JSONObject s = new JSONObject(true);
        s.put("step", stepName);
        if (payload != null && !payload.isEmpty()) {
            s.put(payloadKey, payload);
        }
        return s;
    }

    // ---------- verify / fixture 元数据 ----------

    /**
     * meta.verify：源/目标两侧的 JDBC 验证端点（strategy 非 jdbc 时不产出两侧连接信息）
     */
    static JSONObject jdbcVerifyMeta(JSONObject src, JSONObject dst, String srcDb, String dstDb) {
        JSONObject verify = new JSONObject(true);
        String strategy = isJdbcVerify(src) && isJdbcVerify(dst) ? "jdbc" : "none";
        verify.put("strategy", strategy);
        if ("jdbc".equals(strategy)) {
            verify.put("source", verifyEndpoint(src, srcDb));
            verify.put("target", verifyEndpoint(dst, dstDb));
        }
        return verify;
    }

    static boolean isJdbcVerify(JSONObject endpoint) {
        JSONObject v = endpoint.getJSONObject("verify");
        return v != null && "jdbc".equals(v.getString("strategy"));
    }

    private static JSONObject verifyEndpoint(JSONObject endpoint, String db) {
        JSONObject v = endpoint.getJSONObject("verify");
        JSONObject e = new JSONObject(true);
        e.put("host", v.getString("host"));
        e.put("port", v.getIntValue("port"));
        e.put("user", v.getString("user"));
        e.put("passwordRef", v.getString("passwordRef"));
        e.put("db", db);
        return e;
    }

    static String verifyOf(JSONObject endpoint, String key, String dft) {
        JSONObject v = endpoint.getJSONObject("verify");
        return (v != null && v.getString(key) != null) ? v.getString(key) : dft;
    }

    static String dsInstanceName(JSONObject endpoint, String role) {
        JSONObject inst = endpoint.getJSONObject("dsInstance");
        return inst != null && inst.getString(role) != null ? inst.getString(role) : null;
    }

    private static String fixtureFile(JSONObject endpoint, String key) {
        JSONObject fixture = endpoint.getJSONObject("fixture");
        return fixture != null && fixture.getString(key) != null ? fixture.getString(key) : "";
    }

    // ---------- 归档 / io ----------

    private static void writePromptArchive(JSONObject pair, JSONObject src, JSONObject dst,
                                           JSONObject subset, Path target) throws IOException {
        StringBuilder prompt = new StringBuilder();
        prompt.append("# E2E Case 生成 Prompt 存档\n\n");
        prompt.append("## 任务\n");
        prompt.append("基于以下 TIS 插件表单 schema 子集，为 ").append(pair.getString("id"))
                .append("（").append(src.getString("endType")).append(" -> ").append(dst.getString("endType"))
                .append("）全量同步流程设计端到端测试 Case。\n");
        prompt.append("Case 需覆盖：1) 正常全量同步基线；2) 字段类型敏感表；3) 并发切分（如 reader 支持 splitPk）。\n");
        prompt.append("表单字段 key 与前端 data-testid 一一对应；值类型：text|number|bool|enum|enumByLabel|secret。\n\n");
        prompt.append("## 已存在的数据源实例\n");
        prompt.append("- 源端：").append(src.getString("endType")).append(" / ")
                .append(dsInstanceName(src, "source")).append('\n');
        prompt.append("- 目标端：").append(dst.getString("endType")).append(" / ")
                .append(dsInstanceName(dst, "target")).append('\n');
        prompt.append("- 验证策略：").append(isJdbcVerify(src) && isJdbcVerify(dst) ? "jdbc" : "none").append("\n\n");
        prompt.append("## 插件表单 Schema 子集\n\n");
        prompt.append("```json\n");
        prompt.append(JsonUtil.toString(subset, true));
        prompt.append("\n```\n");
        FileUtils.writeStringToFile(target.toFile(), prompt.toString(), StandardCharsets.UTF_8);
        System.out.println("prompt archive written: " + target.getFileName());
    }

    private static JSONObject endpointOf(JSONArray endpoints, String endType) {
        for (int i = 0; i < endpoints.size(); i++) {
            JSONObject e = endpoints.getJSONObject(i);
            if (endType.equals(e.getString("endType"))) {
                return e;
            }
        }
        throw new IllegalStateException("endType not in " + MATRIX_ENDPOINTS + ": " + endType);
    }

    private static void addIfNotNull(Set<String> set, String v) {
        if (v != null) {
            set.add(v);
        }
    }

    private static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }

    private static JSONObject loadJson(Path p, String hint) throws IOException {
        if (!Files.exists(p)) {
            throw new IllegalStateException("not found: " + p + "（" + hint + "）");
        }
        return JSON.parseObject(FileUtils.readFileToString(p.toFile(), StandardCharsets.UTF_8));
    }

    private static JSONArray loadArray(Path p, String hint) throws IOException {
        if (!Files.exists(p)) {
            throw new IllegalStateException("not found: " + p + "（" + hint + "）");
        }
        return JSON.parseArray(FileUtils.readFileToString(p.toFile(), StandardCharsets.UTF_8));
    }
}
