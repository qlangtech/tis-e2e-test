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

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.List;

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
        if (caseJson == null || caseJson.getJSONObject("meta") == null
                || caseJson.getJSONObject("meta").getString("id") == null) {
            violations.add("missing meta.id");
            return violations;
        }
        String caseId = caseJson.getJSONObject("meta").getString("id");
        if (caseJson.getJSONArray("steps") == null || caseJson.getJSONArray("steps").isEmpty()) {
            violations.add(caseId + ": missing steps");
            return violations;
        }

        JSONArray steps = caseJson.getJSONArray("steps");
        for (int i = 0; i < steps.size(); i++) {
            JSONObject step = steps.getJSONObject(i);
            String stepName = step.getString("step");
            if ("step3".equals(stepName)) {
                checkPluginFields(caseId, stepName, step, src.getString("readerImpl"), fullSubset, violations);
            } else if ("step5".equals(stepName)) {
                checkPluginFields(caseId, stepName, step, dst.getString("writerImpl"), fullSubset, violations);
            }
        }
        return violations;
    }

    /**
     * step3/step5 的 plugin.impl 一致性 + fields 逐 key 的 type/enum 强校验
     */
    private static void checkPluginFields(String caseId, String stepName, JSONObject step,
                                          String declaredImpl, JSONObject fullSubset,
                                          List<String> violations) {
        JSONObject plugin = step.getJSONObject("plugin");
        if (plugin == null) {
            return;
        }
        String impl = plugin.getString("impl");
        if (declaredImpl != null && !declaredImpl.equals(impl)) {
            violations.add(caseId + " " + stepName + ".plugin.impl mismatch: case=" + impl
                    + ", endpoints declare " + declaredImpl);
            return; // impl 都错了，字段校验没有意义
        }

        JSONObject fields = plugin.getJSONObject("fields");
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
