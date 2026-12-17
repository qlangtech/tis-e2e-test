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
package com.qlangtech.tis.e2e.runner;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.qlangtech.tis.aiagent.llm.TISJsonSchema;
import com.qlangtech.tis.e2e.RootPaths;
import com.qlangtech.tis.e2e.casegen.LlmFactory;
import com.qlangtech.tis.trigger.util.JsonUtil;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Optional;

/**
 * M5.5：运行期字段修复代理。clickNextProbe 探测到服务端表单校验红字后，
 * 把 字段 key + 红字原文 + 当前值 (+ 可用的 full schema 约束) 喂给 LLM，
 * 返回修正值供 CaseRunner 重填重试。
 *
 * <p>LLM 接入复用 {@link LlmFactory}（matrix/llm.json）；llm.json 缺失或初始化
 * 失败 → {@link #available()}=false，所有修复返回 empty，CaseRunner 走纯快速失败
 * （探测到红字秒级 stepFailed，不再傻等超时）。
 *
 * <p>与离线 CaseGen 不同，此代理在 runner 运行期调用——首次使用时才惰性
 * bootstrap TIS 运行时（正常跑通的 run 全程零 LLM 开销）。
 */
public class FieldRepairAgent {

    private static final Logger LOG = LoggerFactory.getLogger(FieldRepairAgent.class);

    /** 同一字段最多修复尝试次数（含首次探测失败后的重填） */
    public static final int MAX_REPAIR_ATTEMPTS = 2;

    // ---------- 产物路径 / key 常量 ----------

    /** LLM 接入配置（缺失 = 降级纯快速失败） */
    private static final String PATH_LLM_JSON = "matrix/llm.json";
    /** 采集产物索引（定位 full schema 文件，best-effort） */
    private static final String PATH_SCHEMA_INDEX = "schema/all-endtypes/_index.json";
    private static final String PATH_SCHEMA_DIR = "schema/all-endtypes";
    /** 修复响应 JSON 的字段 key */
    private static final String KEY_VALUE = "value";

    /** 惰性初始化（首次修复才 bootstrap TIS 运行时），正常跑通的 run 全程零 LLM 开销 */
    private Optional<LlmFactory.Llm> llm;

    public FieldRepairAgent() {
        this.llm = null;
    }

    public synchronized boolean available() {
        if (llm == null) {
            llm = LlmFactory.create(RootPaths.resolve(PATH_LLM_JSON));
            if (!llm.isPresent()) {
                LOG.info("llm.json absent or init fail -> degrade to fast-fail only");
            }
        }
        return llm.isPresent();
    }

    /**
     * 请求 LLM 给出字段修正值。
     *
     * @param fieldKey     表单字段 key（data-testid）
     * @param errorText    服务端红字原文（如「长度不能超过40个字符」）
     * @param currentValue 行内 input 当前值
     * @param fieldSchema  该字段的 JSON Schema 约束（best-effort，可为 null）
     * @return 修正值；LLM 不可用 / 调用失败 / 返回不合法 → empty
     */
    public Optional<String> repairField(String fieldKey, String errorText,
                                        String currentValue, JSONObject fieldSchema) {
        if (!available()) {
            return Optional.empty();
        }
        try {
            TISJsonSchema schema = buildRespSchema();
            String system = "你是 TIS 数据集成平台端到端测试的表单修复助手，"
                    + "严格按照给定的 JSON Schema 输出，不要输出任何其他文本。";
            String user = "TIS 表单字段提交被服务端校验拒绝，请给出修正后的字段值。\n\n"
                    + "## 字段\n"
                    + "字段 key: " + fieldKey + "\n"
                    + "当前值: " + StringUtils.defaultString(currentValue, "(空)") + "\n"
                    + "服务端校验错误: " + errorText + "\n";
            if (fieldSchema != null) {
                user += "\n## 该字段的 JSON Schema 约束\n```json\n"
                        + JsonUtil.toString(fieldSchema, true) + "\n```\n";
            }
            user += "\n## 修复规则\n"
                    + "1. 新值必须能通过上述校验错误；修正幅度尽量小，只改动必须改的部分。\n"
                    + "2. 若错误是长度超限：新值总长不超过上限（从错误文本解析数字，解析不到默认 40），"
                    + "并保留当前值尾部已有的 `_<时间戳>` 后缀（保证实例名唯一性）——超长时截短中间的主体部分。\n"
                    + "3. 不要输出解释，只输出 {\"value\": \"<修正后的值>\"}。";

            LOG.info("repair request: fieldKey={}, error={}, schema={}\n", fieldKey, errorText,
                    fieldSchema != null ? "provided" : "none");
            JSONObject resp = llm.get().chatJson(system, user);
            String value = resp.getString(KEY_VALUE);
            if (StringUtils.isEmpty(value)) {
                LOG.warn("repair response missing value for [{}]", fieldKey);
                return Optional.empty();
            }
            LOG.info("repair accepted: fieldKey={}, {} -> {}", fieldKey, currentValue, value);
            return Optional.of(value);
        } catch (Exception e) {
            LOG.warn("repair fail for [{}]: {}", fieldKey, e.getMessage().split("\n")[0]);
            return Optional.empty();
        }
    }

    /** 输出约束：单字段 {"value": string}，用 TISJsonSchema.Builder 构建（约定 8） */
    private TISJsonSchema buildRespSchema() {
        TISJsonSchema.Builder builder = TISJsonSchema.Builder.create("fieldRepair", Optional.empty());
        builder.addProperty(KEY_VALUE, TISJsonSchema.FieldType.String, "修正后的字段值");
        return builder.build();
    }

    // ---------- full schema 字段约束（best-effort） ----------

    /**
     * 按 step.plugin.impl 从 schema/all-endtypes-full/ 的 _index.json 定位 full schema 文件，
     * 提取该字段的 schema 节点。step1 的基础字段（name/globalCfg 等）不在采集范围，返回 null。
     */
    public static JSONObject fieldSchemaOf(String impl, String fieldKey) {
        try {
            JSONObject index = com.alibaba.fastjson.JSON.parseObject(
                    org.apache.commons.io.FileUtils.readFileToString(
                            RootPaths.resolve(PATH_SCHEMA_INDEX).toFile(), "utf-8"));
            JSONArray impls = index.getJSONArray("impls");
            for (int i = 0; i < impls.size(); i++) {
                JSONObject rec = impls.getJSONObject(i);
                if (impl.equals(rec.getString("impl"))) {
                    Path full = RootPaths.resolve(PATH_SCHEMA_DIR)
                            .resolve(rec.getString("schemaFullFile"));
                    JSONObject schema = com.alibaba.fastjson.JSON.parseObject(
                            org.apache.commons.io.FileUtils.readFileToString(full.toFile(), "utf-8"));
                    JSONObject props = schema.getJSONObject("jsonSchema")
                            .getJSONObject("schema").getJSONObject("properties")
                            .getJSONObject("vals").getJSONObject("properties");
                    return props.getJSONObject(fieldKey);
                }
            }
        } catch (Exception e) {
            // best-effort：找不到就无约束喂给 LLM
        }
        return null;
    }
}
