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
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.qlangtech.tis.e2e.casegen;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import com.qlangtech.tis.e2e.RootPaths;
import com.qlangtech.tis.e2e.runner.CaseRunner;
import org.apache.commons.io.FileUtils;

import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * case.json 落盘前的 schema 符合性校验（确定性门禁）。
 *
 * <p>对 LLM 主路径、builtin 模板、incomplete 骨架三条产物路径统一生效——
 * "AI 生成产物也要确定性校验"，生成期秒级拦截，而不是烧一轮 UI 运行期才发现。
 * 原型案例：splitpk-03 曾因模板硬编码 <code>splitPk: "id"</code>（schema 声明 boolean）
 * 烧掉一次完整运行。
 *
 * <p>校验数据源是 <b>full schema</b>（{@code schema/all-endtypes-full/}，未经 lean 过滤）：
 * lean schema 只含 LLM 决策字段，而"合法覆盖默认值"是真实场景（如模板钉
 * <code>writeMode: "Insert"</code> 而平台默认是 replace）——这类字段在 lean 里不存在，
 * 必须用 full 才能做强 type/enum 校验。区分逻辑：
 * <ul>
 *   <li>key 在 full schema → 强校验 type / enum；</li>
 *   <li>key 不在 full schema → 违规（幻觉字段或拼错，删掉它走平台默认）；</li>
 *   <li>impl 不在 full 子集（如采集失败的 impl）→ 跳过字段校验并 WARN（采集问题是环境问题，
 *       不是 case 错误，由 SchemaCollectorMain 的失败清单暴露）。</li>
 * </ul>
 *
 * @author e2e
 */
public final class CaseValidator {

    private CaseValidator() {
    }

    /**
     * @return 违规清单；空 = 通过
     */
    public static List<String> validate(JSONObject caseJson, JSONObject fullSubset,
                                        JSONObject src, JSONObject dst) {
        List<String> violations = new ArrayList<>();
        if (caseJson == null || caseJson.getJSONObject(CaseRunner.KEY_META) == null
                || caseJson.getJSONObject(CaseRunner.KEY_META).getString("id") == null) {
            violations.add("missing meta.id");
            return violations;
        }
        String caseId = caseJson.getJSONObject(CaseRunner.KEY_META).getString("id");
        if (caseJson.getJSONArray("steps") == null || caseJson.getJSONArray("steps").isEmpty()) {
            violations.add(caseId + ": missing steps");
            return violations;
        }

        JSONArray steps = caseJson.getJSONArray("steps");
        for (int i = 0; i < steps.size(); i++) {
            JSONObject step = steps.getJSONObject(i);
            String stepName = step.getString(CaseRunner.KEY_STEP);
            if (CaseRunner.STEP3.equals(stepName)) {
                checkPluginFields(caseId, stepName, step, src.getString(CaseRunner.KEY_IMPL), fullSubset, violations);
            } else if (CaseRunner.STEP5.equals(stepName)) {
                checkPluginFields(caseId, stepName, step, dst.getString(CaseRunner.KEY_IMPL), fullSubset, violations);
            } else if (CaseRunner.STEP4.equals(stepName)) {
                checkTransformer(caseId, step, violations);
            }
        }
        checkStepStructure(caseId, steps, violations);
        return violations;
    }

    /**
     * 步骤结构校验（LLM 产出防线）：每个已知 step 的必备结构必须存在，
     * 缺失即违规——否则 runner 会在执行期 NPE/fail 在无意义的环节。
     */
    // step1 必备字段键（case.json 结构约定，CaseTemplates 生成同款）
    private static final String KEY_GLOBAL_CFG = "globalCfg";
    private static final String KEY_DPT_ID = "dptId";
    private static final String KEY_RECEPT = "recept";
    /** 必备 step 序列（顺序执行） */
    private static final String[] REQUIRED_STEPS = {
            CaseRunner.STEP1, CaseRunner.STEP2, CaseRunner.STEP3,
            CaseRunner.STEP4, CaseRunner.STEP5, CaseRunner.STEP7, CaseRunner.STEP_BUILD};

    private static void checkStepStructure(String caseId, JSONArray steps, List<String> violations) {
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < steps.size(); i++) {
            JSONObject step = steps.getJSONObject(i);
            String stepName = step.getString(CaseRunner.KEY_STEP);
            String path = caseId + " steps[" + i + "]";
            if (stepName == null) {
                violations.add(path + ": missing step name");
                continue;
            }
            seen.add(stepName);
            switch (stepName) {
                case CaseRunner.STEP1: {
                    JSONObject fields = step.getJSONObject(CaseRunner.KEY_FIELDS);
                    if (fields == null || fields.isEmpty()) {
                        violations.add(path + "." + CaseRunner.STEP1 + "."
                                + CaseRunner.KEY_FIELDS + " missing/empty (requires "
                                + CaseRunner.KEY_NAME + "/" + KEY_GLOBAL_CFG + "/" + KEY_DPT_ID + "/" + KEY_RECEPT + ")");
                        break;
                    }
                    for (String req : new String[]{CaseRunner.KEY_NAME, KEY_GLOBAL_CFG, KEY_DPT_ID, KEY_RECEPT}) {
                        if (fields.getString(req) == null) {
                            violations.add(path + "." + CaseRunner.STEP1 + "."
                                    + CaseRunner.KEY_FIELDS + "." + req + " missing");
                        }
                    }
                    break;
                }
                case CaseRunner.STEP2: {
                    JSONObject reader = step.getJSONObject(CaseRunner.KEY_READER);
                    JSONObject writer = step.getJSONObject(CaseRunner.KEY_WRITER);
                    if (reader == null || reader.getString(CaseRunner.KEY_IMPL) == null) {
                        violations.add(path + "." + CaseRunner.STEP2 + "."
                                + CaseRunner.KEY_READER + " missing/impl null");
                    }
                    if (writer == null || writer.getString(CaseRunner.KEY_IMPL) == null) {
                        violations.add(path + "." + CaseRunner.STEP2 + "."
                                + CaseRunner.KEY_WRITER + " missing/impl null");
                    }
                    break;
                }
                case CaseRunner.STEP3:
                case CaseRunner.STEP5: {
                    JSONObject plugin = step.getJSONObject(CaseRunner.KEY_PLUGIN);
                    if (plugin == null || plugin.getString(CaseRunner.KEY_IMPL) == null) {
                        violations.add(path + "." + stepName + "." + CaseRunner.KEY_PLUGIN + " missing/impl null");
                        break;
                    }
                    JSONObject fields = plugin.getJSONObject(CaseRunner.KEY_FIELDS);
                    if (fields == null || fields.isEmpty()) {
                        violations.add(path + "." + stepName + "." + CaseRunner.KEY_PLUGIN
                                + "." + CaseRunner.KEY_FIELDS + " missing/empty");
                    }
                    break;
                }
                case CaseRunner.STEP4: {
                    if (step.getJSONArray(CaseRunner.KEY_TABLES) == null
                            || step.getJSONArray(CaseRunner.KEY_TABLES).isEmpty()) {
                        violations.add(path + "." + CaseRunner.STEP4 + "."
                                + CaseRunner.KEY_TABLES + " missing/empty");
                    }
                    if (step.getJSONObject(CaseRunner.KEY_TRANSFORMER) == null) {
                        violations.add(path + "." + CaseRunner.STEP4 + "."
                                + CaseRunner.KEY_TRANSFORMER + " missing (declare "
                                + CaseRunner.KEY_SKIP + "=true or " + CaseRunner.KEY_UDFS + "[])");
                    }
                    break;
                }
                case CaseRunner.STEP7: {
                    if (step.getString(CaseRunner.KEY_ACTION) == null) {
                        violations.add(path + "." + CaseRunner.STEP7 + "."
                                + CaseRunner.KEY_ACTION + " missing");
                    }
                    break;
                }
                case CaseRunner.STEP_BUILD: {
                    if (!step.containsKey(CaseRunner.KEY_TRIGGER)) {
                        violations.add(path + "." + CaseRunner.STEP_BUILD + "."
                                + CaseRunner.KEY_TRIGGER + " missing");
                    }
                    break;
                }
                default:
                    break; // preconditions 等无结构要求
            }
        }
        // 必备 step 齐全性
        for (String req : REQUIRED_STEPS) {
            if (!seen.contains(req)) {
                violations.add(caseId + ": required step [" + req + "] missing");
            }
        }
    }

    /**
     * step4.transformer 门禁：skip=false 时 udfs[].impl 必须在采集的 transformers schema 内
     * （full/transformers/&lt;Simple&gt;.json），fields key 不在该 UDF schema → 违规（幻觉字段）。
     */
    private static void checkTransformer(String caseId, JSONObject step, List<String> violations) {
        JSONObject transformer = step.getJSONObject(CaseRunner.KEY_TRANSFORMER);
        if (transformer == null || transformer.getBooleanValue(CaseRunner.KEY_SKIP)) {
            return; // skip=true 或未声明 → 无 UDF 校验需求
        }
        JSONArray udfs = transformer.getJSONArray(CaseRunner.KEY_UDFS);
        if (udfs == null || udfs.isEmpty()) {
            violations.add(caseId + " " + CaseRunner.KEY_TRANSFORMER + "."
                    + CaseRunner.KEY_SKIP + "=false but " + CaseRunner.KEY_UDFS + " empty");
            return;
        }
        for (int i = 0; i < udfs.size(); i++) {
            JSONObject udf = udfs.getJSONObject(i);
            String impl = udf.getString(CaseRunner.KEY_IMPL);
            String displayName = udf.getString(CaseRunner.KEY_DISPLAY_NAME);
            String path = caseId + " " + CaseRunner.KEY_TRANSFORMER + "." + CaseRunner.KEY_UDFS + "[" + i + "]";
            if (impl == null || displayName == null) {
                violations.add(path + ": " + CaseRunner.KEY_IMPL + "/" + CaseRunner.KEY_DISPLAY_NAME + " required");
                continue;
            }
            JSONObject schema = loadTransformerFullSchema(impl);
            if (schema == null) {
                violations.add(path + ": impl not in collected transformers schema (re-run"
                        + " SchemaCollectorMain or impl is hallucinated): " + simpleName(impl));
                continue;
            }
            JSONObject fields = udf.getJSONObject(CaseRunner.KEY_FIELDS);
            if (fields == null || fields.isEmpty()) {
                violations.add(path + ": fields empty");
                continue;
            }
            JSONObject props;
            try {
                props = schema.getJSONObject("jsonSchema").getJSONObject("schema")
                        .getJSONObject("properties").getJSONObject("vals").getJSONObject("properties");
            } catch (Exception e) {
                System.err.println("WARN skip transformer field validation (unexpected schema shape): " + impl);
                continue;
            }
            for (String key : fields.keySet()) {
                if (props.getJSONObject(key) == null) {
                    violations.add(path + ".fields." + key + ": key not in schema of "
                            + simpleName(impl) + " (hallucinated or misnamed)");
                }
            }
        }
    }

    /** 加载 full/transformers/&lt;Simple&gt;.json（impl 简名定位） */
    private static JSONObject loadTransformerFullSchema(String impl) {
        String simpleName = impl.substring(impl.lastIndexOf('.') + 1);
        Path schemaFile = RootPaths.resolve(CaseGenMain.SCHEMA_DIR)
                .resolve("full").resolve("transformers").resolve(simpleName + ".json");
        if (!Files.exists(schemaFile)) {
            return null;
        }
        try {
            return JSON.parseObject(FileUtils.readFileToString(schemaFile.toFile(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            System.err.println("WARN load transformer schema fail: " + schemaFile + " -> " + e.getMessage());
            return null;
        }
    }

    /**
     * step3/step5 的 plugin.impl 一致性 + fields 逐 key 的 type/enum 强校验
     */
    private static void checkPluginFields(String caseId, String stepName, JSONObject step,
                                          String declaredImpl, JSONObject fullSubset,
                                          List<String> violations) {
        JSONObject plugin = step.getJSONObject(CaseRunner.KEY_PLUGIN);
        if (plugin == null) {
            return;
        }
        String impl = plugin.getString(CaseRunner.KEY_IMPL);
        if (declaredImpl != null && !declaredImpl.equals(impl)) {
            violations.add(caseId + " " + stepName + ".plugin.impl mismatch: case=" + impl
                    + ", endpoints declare " + declaredImpl);
            return; // impl 都错了，字段校验没有意义
        }

        JSONObject fields = plugin.getJSONObject(CaseRunner.KEY_FIELDS);
        if (fields == null || fields.isEmpty()) {
            return; // incomplete 骨架等空 fields 场景
        }

        JSONObject record = fullSubset.getJSONObject(impl);
        if (record == null) {
            System.err.println("WARN skip field validation (schema not collected, re-run"
                    + " SchemaCollectorMain): " + impl);
            return;
        }
        JSONObject props;
        try {
            props = record.getJSONObject("jsonSchema").getJSONObject("schema")
                    .getJSONObject("properties").getJSONObject("vals").getJSONObject("properties");
        } catch (Exception e) {
            System.err.println("WARN skip field validation (unexpected schema record shape): " + impl);
            return;
        }

        for (String key : fields.keySet()) {
            String path = caseId + " " + stepName + ".fields." + key;
            Object val = fields.get(key);
            JSONObject prop = props.getJSONObject(key);
            if (prop == null) {
                violations.add(path + ": key not in schema of " + simpleName(impl)
                        + " (hallucinated or misnamed — omit it to use the platform default)");
                continue;
            }
            if (val == null) {
                violations.add(path + ": null value (omit the field instead)");
                continue;
            }
            String type = prop.getString("type");
            if (!typeMatches(type, val)) {
                violations.add(path + ": value <" + val + "> violates schema type=" + type
                        + (prop.containsKey("default") ? " (default=" + prop.get("default") + ")" : ""));
                continue;
            }
            JSONArray enumVals = prop.getJSONArray("enum");
            if (enumVals != null && !enumVals.contains(val)) {
                violations.add(path + ": value <" + val + "> not in schema enum=" + enumVals);
            }
        }
    }

    /** JSON Schema type token 与 case.json 值的 Java 类型匹配 */
    private static boolean typeMatches(String type, Object val) {
        if (type == null) {
            return true; // 无类型声明不拦
        }
        switch (type) {
            case "string":
                return val instanceof String;
            case "boolean":
                return val instanceof Boolean;
            case "integer":
                return val instanceof Integer || val instanceof Long;
            case "number":
                return val instanceof Number;
            case "array":
                return val instanceof JSONArray;
            case "object":
                return val instanceof JSONObject;
            default:
                return true;
        }
    }

    private static String simpleName(String implClazz) {
        return implClazz.substring(implClazz.lastIndexOf('.') + 1);
    }
}
