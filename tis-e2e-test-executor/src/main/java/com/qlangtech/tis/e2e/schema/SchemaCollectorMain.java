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
package com.qlangtech.tis.e2e.schema;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.qlangtech.tis.TIS;
import com.qlangtech.tis.aiagent.llm.TISJsonSchema;
import com.qlangtech.tis.aiagent.plan.DescribableImpl;
import com.qlangtech.tis.datax.impl.DataxReader;
import com.qlangtech.tis.datax.impl.DataxWriter;
import com.qlangtech.tis.extension.Descriptor;
import com.qlangtech.tis.manage.common.HttpUtils;
import com.qlangtech.tis.offline.FileSystemFactory;
import com.qlangtech.tis.plugin.IEndTypeGetter;
import com.qlangtech.tis.plugin.datax.transformer.UDFDefinition;
import com.qlangtech.tis.plugin.ds.DataSourceFactory;
import com.qlangtech.tis.trigger.util.JsonUtil;
import com.qlangtech.tis.util.DescriptorsJSONForAIPrompt;
import com.qlangtech.tis.e2e.RootPaths;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.tuple.Pair;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * M2：插件表单 Schema 采集器（全端类型覆盖版）。
 *
 * <p><b>发现式枚举</b>：不再维护手工 impl 清单（手工清单已证实必然漂移），
 * 直接用 step2 向导同源的权威注册表枚举全部具体实现：
 * <ul>
 *   <li>{@code TIS.get().getDescriptorList(DataxReader.class)} —— 全部 reader；</li>
 *   <li>{@code TIS.get().getDescriptorList(DataxWriter.class)} —— 全部 writer；</li>
 *   <li>{@code TIS.get().getDescriptorList(DataSourceFactory.class)} —— 全部数据源工厂；</li>
 *   <li>{@code TIS.get().getDescriptorList(FileSystemFactory.class)} —— DFS/Hive/S3 族
 *       （独立扩展点，不在 DataSourceFactory 之下）；</li>
 *   <li>{@link #COMMON_IMPLS} —— 不属上述扩展点的管道公共件（transformer 等）。</li>
 * </ul>
 * Sezpoz 注解扫描保证：新装 tpi 里的新插件类型自动进入注册表，本采集器零改动覆盖。
 *
 * <p>对每个 impl 调 {@link DescriptorsJSONForAIPrompt#desc}，将 JSON Schema
 * （enum/pattern/default/required）与字段描述文本按 role 落盘，另产出
 * {@code _index.json}（impl/role/endType/displayName）供矩阵起草与覆盖校验消费，
 * {@code _bundle.json}（全量合并）供 LLM prompt 归档。
 *
 * <pre>
 * mvn -o -Dmaven.repo.local=$HOME/j2ee_solution/mvn_repository -pl tis-e2e-test-executor \
 *   exec:java -Dexec.mainClass=com.qlangtech.tis.e2e.schema.SchemaCollectorMain \
 *   -Dexec.cleanupDaemonThreads=false
 * # 等价 java 命令见 README「运行」节；输出落 schema/all-endtypes/
 * </pre>
 *
 * @author e2e
 */
public class SchemaCollectorMain {

    /** 输出目录（相对工程根）：lean schema（喂 LLM prompt，required+default 字段已过滤） */
    static final String OUT_REL = "schema/all-endtypes";
    /** full schema（供 CaseValidator 强校验，未经 lean 过滤），位于输出目录的 full/ 子树 */
    static final String OUT_FULL_SUBDIR = "full";

    /**
     * 不属 reader/writer/ds/fs 扩展点的管道公共件（显式小清单，按需追加）。
     */
    static final String[] COMMON_IMPLS = {
            "com.qlangtech.tis.plugin.datax.transformer.RecordTransformerRules"
    };

    /**
     * 内部实现包名黑名单（管道内部件，不面向用户选择）。
     * 发现式枚举宁滥勿缺，组合裁剪交给矩阵 curation，这里只滤确定性内部类。
     */
    static final String[] INTERNAL_PACKAGE_PREFIXES = {
            "com.qlangtech.tis.realtime."
    };

    public static void main(String[] args) throws Exception {
        Path outDir = RootPaths.resolve(
                args.length > 0 ? args[0] : OUT_REL);

        // ---- TIS 运行时初始化（含全量 tpi stub 加载） ----
        TisRuntimeBootstrap.bootstrap();

        Files.createDirectories(outDir);

        // ---- 发现式枚举：role -> impl 清单 ----
        Map<String, List<String>> byRole = new LinkedHashMap<>();
        byRole.put("reader", concreteImpls(DataxReader.class));
        byRole.put("writer", concreteImpls(DataxWriter.class));
        byRole.put("ds", concreteImpls(DataSourceFactory.class));
        byRole.put("fs", concreteImpls(FileSystemFactory.class));
        byRole.put("transformer", concreteImpls(UDFDefinition.class));
        byRole.put("incrStream", concreteImpls(com.qlangtech.tis.plugin.incr.IncrStreamFactory.class));
        byRole.put("incrSource", concreteImpls(com.qlangtech.tis.async.message.client.consumer.impl.MQListenerFactory.class));
        byRole.put("incrSink", concreteImpls(com.qlangtech.tis.plugin.incr.TISSinkFactory.class));
        byRole.put("common", Arrays.asList(COMMON_IMPLS));

        // ---- 逐 impl 采集 ----
        JSONObject bundle = new JSONObject(true);
        JSONArray implIndex = new JSONArray();
        List<String> failures = new ArrayList<>();
        int total = 0;
        for (Map.Entry<String, List<String>> roleEntry : byRole.entrySet()) {
            String role = roleEntry.getKey();
            Path roleDir = outDir.resolve(role + "s");
            Files.createDirectories(roleDir);
            for (String implClazz : roleEntry.getValue()) {
                total++;
                try {
                    collectOne(role, roleDir, outDir.resolve(OUT_FULL_SUBDIR).resolve(role + "s"),
                            implClazz, bundle, implIndex);
                } catch (Exception e) {
                    failures.add(implClazz + " -> " + e.getMessage());
                    System.err.println("FAIL collect " + implClazz + ": " + e);
                    e.printStackTrace();
                }
            }
        }

        // ---- _index.json（矩阵起草 / 覆盖校验的数据源） ----
        JSONObject index = new JSONObject(true);
        index.put("generatedAt", LocalDateTime.now().toString());
        index.put("implCount", implIndex.size());
        index.put("impls", implIndex);
        Path indexFile = outDir.resolve("_index.json");
        FileUtils.writeStringToFile(indexFile.toFile(), JsonUtil.toString(index, true), StandardCharsets.UTF_8);

        // ---- _bundle.json（喂大模型的单文件全量合并） ----
        Path bundleFile = outDir.resolve("_bundle.json");
        FileUtils.writeStringToFile(bundleFile.toFile(), JsonUtil.toString(bundle, true), StandardCharsets.UTF_8);

        // ---- 汇总表：防红 schema 静默消失 ----
        System.out.println("\n==== schema collection summary ====");
        for (Map.Entry<String, List<String>> roleEntry : byRole.entrySet()) {
            long ok = implIndex.stream().filter(r -> roleEntry.getKey().equals(((JSONObject) r).getString("role"))).count();
            System.out.println(String.format("%-8s discovered=%-3d collected=%d",
                    roleEntry.getKey(), roleEntry.getValue().size(), ok));
        }
        System.out.println("index:  " + indexFile + " (" + implIndex.size() + "/" + total + " impls)");
        System.out.println("bundle: " + bundleFile + " (" + bundle.size() + " impls)");
        if (!failures.isEmpty()) {
            System.err.println("\nFAILED impls (" + failures.size() + "):");
            for (String f : failures) {
                System.err.println("  " + f);
            }
        }
    }

    /** 按扩展点枚举全部具体实现（过滤 abstract + 内部包名） */
    private static <T extends com.qlangtech.tis.extension.Describable<T>> List<String> concreteImpls(Class<T> extensionPoint) {
        List<String> impls = new ArrayList<>();
        for (Descriptor d : TIS.get().getDescriptorList(extensionPoint)) {
            Class<?> clazz = d.clazz;
            if (Modifier.isAbstract(clazz.getModifiers())) {
                continue;
            }
            String name = clazz.getName();
            boolean internal = Arrays.stream(INTERNAL_PACKAGE_PREFIXES).anyMatch(name::startsWith);
            if (internal) {
                System.out.println("skip internal impl: " + name);
                continue;
            }
            impls.add(name);
        }
        return impls;
    }

    private static void collectOne(String role, Path roleDir, Path fullRoleDir, String implClazz,
                                   JSONObject bundle, JSONArray implIndex) throws Exception {
        Descriptor descriptor = TIS.get().getDescriptor(implClazz);
        if (descriptor == null) {
            throw new IllegalStateException("descriptor not found");
        }

        DescribableImpl pluginImpl = new DescribableImpl(descriptor.clazz, Optional.empty());
        pluginImpl.addImpl(implClazz);

        // lean 模式：过滤 required 且有默认值的属性（fetchSize/splitPk/template 之类）——
        // e2e 走真实 UI 表单，前端会预填默认值，runner 本就不该填这些字段；产物只喂 LLM 参考，
        // 实例不经无头构建，可安全开启（MCP/AI 向导链路不可开，见 desc javadoc）
        DescriptorsJSONForAIPrompt aiPrompt = DescriptorsJSONForAIPrompt.desc(pluginImpl, true).getValue();
        DescriptorsJSONForAIPrompt.AISchemaDescriptorsMeta meta =
                (DescriptorsJSONForAIPrompt.AISchemaDescriptorsMeta) aiPrompt.getDescriptorsJSON();

        // full 模式：未经 lean 过滤，供 CaseValidator 对字段值做强 type/enum 校验——
        // "合法覆盖默认值"是真实场景（如模板钉 writeMode=Insert 而平台默认 replace），
        // 被 lean 过滤字段上的类型错误只有 full schema 才能拦截
        DescriptorsJSONForAIPrompt fullPrompt = DescriptorsJSONForAIPrompt.desc(pluginImpl, false).getValue();
        DescriptorsJSONForAIPrompt.AISchemaDescriptorsMeta fullMeta =
                (DescriptorsJSONForAIPrompt.AISchemaDescriptorsMeta) fullPrompt.getDescriptorsJSON();

        for (Map.Entry<String, Pair<TISJsonSchema, Descriptor>> entry : meta.descSchemaRegister.entrySet()) {
            String registeredImpl = entry.getKey();
            if (bundle.containsKey(registeredImpl)) {
                continue;
            }
            TISJsonSchema schema = entry.getValue().getKey();

            String jsonSchema = JsonUtil.toString(schema.root(), true);
            StringBuilder fieldsDesc = new StringBuilder();
            schema.appendFieldDescToPrompt(fieldsDesc);

            JSONObject record = new JSONObject(true);
            record.put("impl", registeredImpl);
            record.put("displayName", entry.getValue().getValue().getDisplayName());
            record.put("jsonSchema", JSON.parse(jsonSchema));
            record.put("fieldsDescText", fieldsDesc.toString());

            bundle.put(registeredImpl, record);
            writeRecord(role, roleDir, record, registeredImpl);

            // full 记录：同构 record，jsonSchema 换成未过滤版本（不进 _bundle，不进 prompt）
            Pair<TISJsonSchema, Descriptor> fullEntry = fullMeta.descSchemaRegister.get(registeredImpl);
            if (fullEntry != null) {
                JSONObject fullRecord = new JSONObject(true);
                fullRecord.put("impl", registeredImpl);
                fullRecord.put("displayName", entry.getValue().getValue().getDisplayName());
                fullRecord.put("jsonSchema", JSON.parse(JsonUtil.toString(fullEntry.getKey().root(), true)));
                fullRecord.put("fieldsDescText", "");
                writeRecord("full/" + role, fullRoleDir, fullRecord, registeredImpl);
            } else {
                System.err.println("WARN full schema missing for " + registeredImpl
                        + " (lean/full register keyset mismatch)");
            }

            // index 只登记主 impl（嵌套注册的以 impls 维度去重登记为所属 role）
            if (registeredImpl.equals(implClazz)) {
                JSONObject idx = new JSONObject(true);
                idx.put("role", role);
                idx.put("impl", registeredImpl);
                idx.put("displayName", entry.getValue().getValue().getDisplayName());
                putEndType(idx, entry.getValue().getValue());
                idx.put("schemaFile", role + "s/" + simpleName(registeredImpl) + ".json");
                idx.put("schemaFullFile", OUT_FULL_SUBDIR + "/" + role + "s/" + simpleName(registeredImpl) + ".json");
                implIndex.add(idx);
            }
        }
    }

    /** reader/writer/ds/fs 的 descriptor 均实现 IEndTypeGetter，声明所属端类型 */
    private static void putEndType(JSONObject idx, Descriptor descriptor) {
        if (descriptor instanceof IEndTypeGetter) {
            try {
                IEndTypeGetter.EndType et = ((IEndTypeGetter) descriptor).getEndType();
                if (et != null) {
                    idx.put("endType", et.getVal());
                    try {
                        idx.put("endTypeDesc", et.shortComment());
                    } catch (Exception ignore) {
                        // shortComment 个别端类型可能无资源，非关键元数据
                    }
                }
            } catch (Exception e) {
                System.err.println("WARN endType extract fail: " + descriptor.getClass().getName()
                        + " -> " + e.getMessage());
            }
        }
    }

    private static String simpleName(String implClazz) {
        return implClazz.substring(implClazz.lastIndexOf('.') + 1);
    }

    private static void writeRecord(String role, Path roleDir, JSONObject record,
                                    String implClazz) throws IOException {
        Path target = roleDir.resolve(simpleName(implClazz) + ".json");
        FileUtils.writeStringToFile(target.toFile(), JsonUtil.toString(record, true), StandardCharsets.UTF_8);
        System.out.println("collected [" + role + "]: " + implClazz + " -> " + target);
    }
}
