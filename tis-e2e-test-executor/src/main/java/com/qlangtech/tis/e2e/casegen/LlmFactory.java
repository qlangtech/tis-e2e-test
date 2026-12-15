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
import com.alibaba.fastjson.JSONObject;
import com.qlangtech.tis.TIS;
import com.qlangtech.tis.aiagent.core.IAgentContext;
import com.qlangtech.tis.aiagent.llm.LLMProvider;
import com.qlangtech.tis.aiagent.llm.UserPrompt;
import com.qlangtech.tis.extension.Descriptor;
import com.qlangtech.tis.e2e.schema.TisRuntimeBootstrap;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.util.Collections;
import java.util.Optional;

/**
 * LLMProvider 实例工厂：M2.5 矩阵起草与 M3 case 生成的唯一 AI 接入点。
 *
 * <p>工具脱离 claude code 环境独立运行——AI 能力直接复用 tis-plugin 的
 * {@link LLMProvider} 多态插件体系（OpenAI 兼容端点、Anthropic 等，
 * 与 workshop AI 生成同一家族），走自有端点，与开发环境无关。
 *
 * <p>配置文件 {@code matrix/llm.json}（不存在 = 降级模式，调用方走确定性/模板路径）：
 * <pre>
 * { "mode": "identity",                      // 复用 TIS 内已配置的 provider 实例（推荐）
 *   "identity": "workshop-ai" }
 * // 或
 * { "mode": "params",                        // 编程式构造
 *   "impl": "com.qlangtech.tis.plugin.llm.OpenAIProvider",
 *   "params": { "baseUrl": "https://...", "maxTokens": 8192,
 *               "model": { "impl": "com.qlangtech.tis.plugin.llm.impl.openai.OpenAIModelLuna",
 *                          "params": {} } },
 *   "apiKeyRef": "E2E_LLM_API_KEY" }         // key 从环境变量注入，不落盘
 * </pre>
 *
 * <p>两种 mode 都需要 TIS 运行时（descriptor / plugin store），故首次用到时惰性
 * {@link TisRuntimeBootstrap#bootstrap()}；llm.json 缺失时完全不启动运行时。
 *
 * @author e2e
 */
public class LlmFactory {

    private static final int CHAT_MAX_RETRY = 1;

    /** llm.json 解析产物：可对话的 provider + 产物标注用标签 */
    public static final class Llm {
        private final LLMProvider provider;
        private final String tag;

        private Llm(LLMProvider provider, String tag) {
            this.provider = provider;
            this.tag = tag;
        }

        /** 产物溯源标注（case.json meta.generatedBy） */
        public String tag() {
            return tag;
        }

        /**
         * 对话一次并解析 JSON 响应；失败重试 1 次，仍失败抛异常（调用方降级）。
         */
        public JSONObject chatJson(String systemPrompt, String userPrompt) {
            IllegalStateException last = null;
            for (int attempt = 0; attempt <= CHAT_MAX_RETRY; attempt++) {
                try {
                    LLMProvider.LLMResponse resp = provider.chat(IAgentContext.createNull(),
                            new UserPrompt("e2e-test", userPrompt),
                            Collections.singletonList(systemPrompt));
                    if (resp.isSuccess() && resp.getContent() != null) {
                        return parseJson(resp.getContent());
                    }
                    last = new IllegalStateException("llm chat fail: "
                            + (resp.isSuccess() ? "empty content" : resp.getErrorMessage()));
                } catch (Exception e) {
                    last = new IllegalStateException("llm chat fail: " + e.getMessage(), e);
                }
            }
            throw last;
        }
    }

    /**
     * @return llm.json 不存在 / 解析失败 / provider 构造失败 → empty（调用方降级 + WARN）
     */
    public static Optional<Llm> create(java.nio.file.Path llmJson) {
        if (!java.nio.file.Files.exists(llmJson)) {
            return Optional.empty();
        }
        try {
            JSONObject cfg = JSON.parseObject(
                    org.apache.commons.io.FileUtils.readFileToString(llmJson.toFile(), "utf-8"));
            TisRuntimeBootstrap.bootstrap();

            LLMProvider provider;
            String mode = cfg.getString("mode");
            if ("identity".equals(mode)) {
                provider = LLMProvider.load(TisRuntimeBootstrap.pluginContext(), cfg.getString("identity"));
            } else if ("params".equals(mode)) {
                provider = constructByParams(cfg);
            } else {
                throw new IllegalArgumentException("unknown llm.json mode: " + mode);
            }
            String tag = "llm:" + provider.getProviderName();
            return Optional.of(new Llm(provider, tag));
        } catch (Exception e) {
            System.err.println("WARN LLM factory init fail (degrade to non-llm path): "
                    + llmJson + " -> " + e.getMessage());
            return Optional.empty();
        }
    }

    /** mode=params：按 descriptor 编程式构造 provider 实例（含嵌套 describable 递归） */
    private static LLMProvider constructByParams(JSONObject cfg) throws Exception {
        String impl = cfg.getString("impl");
        Descriptor descriptor = TIS.get().getDescriptor(impl);
        if (descriptor == null) {
            throw new IllegalStateException("provider descriptor not found: " + impl);
        }
        Object instance = descriptor.clazz.getDeclaredConstructor().newInstance();
        applyParams(instance, cfg.getJSONObject("params"), cfg.getString("apiKeyRef"));
        if (!(instance instanceof LLMProvider)) {
            throw new IllegalStateException(impl + " is not a LLMProvider");
        }
        return (LLMProvider) instance;
    }

    /** 反射铺字段：标量直设；含 "impl" 的 JSONObject 递归构造嵌套 describable */
    private static void applyParams(Object instance, JSONObject params, String apiKeyRef) throws Exception {
        if (params == null) {
            return;
        }
        Class<?> clazz = instance.getClass();
        for (String key : params.keySet()) {
            Field field = clazz.getField(key);
            if (Modifier.isFinal(field.getModifiers())) {
                continue;
            }
            Object val = params.get(key);
            if (val instanceof JSONObject && ((JSONObject) val).containsKey("impl")) {
                // 嵌套 describable（如 OpenAIProvider.model: OpenAIModel 多态）
                JSONObject nested = (JSONObject) val;
                Descriptor nestedDesc = TIS.get().getDescriptor(nested.getString("impl"));
                if (nestedDesc == null) {
                    throw new IllegalStateException("nested descriptor not found: " + nested.getString("impl"));
                }
                Object nestedInstance = nestedDesc.clazz.getDeclaredConstructor().newInstance();
                applyParams(nestedInstance, nested.getJSONObject("params"), apiKeyRef);
                field.set(instance, nestedInstance);
                continue;
            }
            if ("apiKey".equals(key)) {
                String apiKey = apiKeyRef != null ? System.getenv(apiKeyRef) : null;
                if (apiKey == null || apiKey.isEmpty()) {
                    throw new IllegalStateException("apiKeyRef env not set: "
                            + apiKeyRef + " (key never persisted to disk)");
                }
                field.set(instance, apiKey);
                continue;
            }
            field.set(instance, convert(field.getType(), val));
        }
    }

    private static Object convert(Class<?> type, Object val) {
        if (val == null) {
            return null;
        }
        if (type == String.class) {
            return String.valueOf(val);
        }
        if (type == Integer.class || type == int.class) {
            return (val instanceof Number) ? ((Number) val).intValue() : Integer.parseInt(String.valueOf(val));
        }
        if (type == Long.class || type == long.class) {
            return (val instanceof Number) ? ((Number) val).longValue() : Long.parseLong(String.valueOf(val));
        }
        if (type == Boolean.class || type == boolean.class) {
            return (val instanceof Boolean) ? val : Boolean.parseBoolean(String.valueOf(val));
        }
        if (type == Double.class || type == double.class) {
            return (val instanceof Number) ? ((Number) val).doubleValue() : Double.parseDouble(String.valueOf(val));
        }
        if (type == Duration.class) {
            return Duration.parse(String.valueOf(val));
        }
        throw new IllegalStateException("unsupported param type: " + type.getName());
    }

    /**
     * 解析 LLM 响应为 JSON：委托 tis-plugin 的
     * {@link LLMProvider#parseJsonObjectFromLLMResponse}（去 markdown 围栏 + trim）。
     * plugin 版不含前导文本容错，此处补一层兜底：LLM 偶发在 JSON 前输出说明文字
     * （如 "以下是结果："），截取首个 { 之后重试；仍失败则原样抛出。
     */
    private static JSONObject parseJson(String content) {
        try {
            return LLMProvider.parseJsonObjectFromLLMResponse(content);
        } catch (Exception e) {
            int brace = content.indexOf('{');
            if (brace > 0) {
                return JSON.parseObject(content.substring(brace).trim());
            }
            throw e;
        }
    }
}
