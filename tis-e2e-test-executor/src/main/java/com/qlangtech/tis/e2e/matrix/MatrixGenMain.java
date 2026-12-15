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
package com.qlangtech.tis.e2e.matrix;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.qlangtech.tis.e2e.RootPaths;
import com.qlangtech.tis.e2e.casegen.LlmFactory;
import com.qlangtech.tis.trigger.util.JsonUtil;
import org.apache.commons.io.FileUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * M2.5：矩阵起草器。
 *
 * <p>「全端类型覆盖 + 代表性组合」中代表性挑选是领域判断，确定性的集合覆盖
 * 只能保证硬前提，故分层：
 * <ol>
 *   <li><b>确定性种子</b>：hub-and-spoke（以一条 availability=true 且源目标双全的
 *       端类型为 hub，双向各出一条 pair，含 hub→hub 自组合）；</li>
 *   <li><b>LLM 增选</b>（可选，matrix/llm.json 存在时）：按端类型能力语义挑选
 *       额外代表性组合并给出理由；</li>
 *   <li><b>人工审核</b>：所有起草条目默认 {@code enabled=false}，人工确认
 *       availability 与组合有效性后置 true；人工/历史条目合并时始终优先保留。</li>
 * </ol>
 * 覆盖缺口由 {@link CoverageCheckMain} 硬校验兜底。
 *
 * <pre>
 * mvn -o -Dmaven.repo.local=$HOME/j2ee_solution/mvn_repository -pl tis-e2e-test-executor \
 *   exec:java -Dexec.mainClass=com.qlangtech.tis.e2e.matrix.MatrixGenMain \
 *   -Dexec.cleanupDaemonThreads=false
 * </pre>
 *
 * @author e2e
 */
public class MatrixGenMain {

    public static void main(String[] args) throws Exception {
        Path matrixDir = RootPaths.resolve("matrix");
        Files.createDirectories(matrixDir);

        JSONObject index = loadJson(RootPaths.resolve("schema/all-endtypes/_index.json"),
                "schema index（先跑 SchemaCollectorMain）");

        Map<String, EndTypeCap> caps = buildCaps(index);
        System.out.println("end types discovered: " + caps.size());

        Optional<LlmFactory.Llm> llm = LlmFactory.create(RootPaths.resolve("matrix/llm.json"));
        if (!llm.isPresent()) {
            System.out.println("LLM not configured (matrix/llm.json absent) -> seed-only draft");
        }

        // ---- endpoints.json：起草 + 存量人工条目优先合并 ----
        JSONArray endpoints = mergeEndpoints(matrixDir.resolve("endpoints.json"), caps);
        write(endpoints, matrixDir.resolve("endpoints.json"));
        long available = endpoints.stream()
                .filter(e -> ((JSONObject) e).getBooleanValue("availability")).count();
        System.out.println("endpoints.json: " + endpoints.size() + " end types, " + available + " available");

        // ---- pairs.json：确定性种子 + LLM 增选 + 存量人工条目优先合并 ----
        JSONArray pairs = mergePairs(matrixDir.resolve("pairs.json"), caps, endpoints,
                llm.isPresent() ? llm.get() : null);
        write(pairs, matrixDir.resolve("pairs.json"));
        long enabled = pairs.stream().filter(p -> ((JSONObject) p).getBooleanValue("enabled")).count();
        System.out.println("pairs.json: " + pairs.size() + " pairs, " + enabled + " enabled");

        System.out.println("NOTE: all drafted pairs default enabled=false — 人工审核 availability 与");
        System.out.println("      组合有效性后置 true，再跑 CoverageCheckMain 校验全端类型覆盖。");
    }

    // ---------- 端类型能力视图 ----------

    static final class EndTypeCap {
        final String endType;
        String label;
        String desc;
        final List<String> readers = new ArrayList<>();
        final List<String> writers = new ArrayList<>();
        final List<String> ds = new ArrayList<>();
        final List<String> fs = new ArrayList<>();

        EndTypeCap(String endType) {
            this.endType = endType;
        }
    }

    static Map<String, EndTypeCap> buildCaps(JSONObject index) {
        Map<String, EndTypeCap> caps = new TreeMap<>();
        JSONArray impls = index.getJSONArray("impls");
        for (int i = 0; i < impls.size(); i++) {
            JSONObject r = impls.getJSONObject(i);
            String et = r.getString("endType");
            if (et == null) {
                continue; // common 等无端类型 impl 不参与矩阵
            }
            EndTypeCap cap = caps.computeIfAbsent(et, EndTypeCap::new);
            if (cap.desc == null && r.getString("endTypeDesc") != null) {
                cap.desc = r.getString("endTypeDesc");
            }
            switch (r.getString("role")) {
                case "reader":
                    cap.readers.add(r.getString("impl"));
                    break;
                case "writer":
                    cap.writers.add(r.getString("impl"));
                    break;
                case "ds":
                    cap.ds.add(r.getString("impl"));
                    break;
                case "fs":
                    cap.fs.add(r.getString("impl"));
                    break;
                default:
                    break;
            }
        }
        return caps;
    }

    // ---------- endpoints.json ----------

    private static JSONArray mergeEndpoints(Path existingFile, Map<String, EndTypeCap> caps) throws IOException {
        Map<String, JSONObject> existing = loadEntries(existingFile);
        JSONArray merged = new JSONArray();
        for (EndTypeCap cap : caps.values()) {
            JSONObject kept = existing.get(cap.endType);
            if (kept != null) {
                merged.add(kept); // 人工维护条目整体优先
                continue;
            }
            JSONObject draft = new JSONObject(true);
            draft.put("endType", cap.endType);
            draft.put("label", cap.endType); // 人工对齐 step2 卡片展示名（如 mysql -> "MySQL"）
            draft.put("desc", cap.desc);
            draft.put("readerImpl", cap.readers.isEmpty() ? null : cap.readers.get(0));
            draft.put("readerImpls", cap.readers);
            draft.put("writerImpl", cap.writers.isEmpty() ? null : cap.writers.get(0));
            draft.put("writerImpls", cap.writers);
            draft.put("dsImpl", cap.ds.isEmpty() ? null : cap.ds.get(0));
            draft.put("fsImpl", cap.fs.isEmpty() ? null : cap.fs.get(0));
            draft.put("availability", false);
            JSONObject verifyDraft = new JSONObject(true);
            verifyDraft.put("strategy", "none");
            draft.put("verify", verifyDraft);
            draft.put("fixture", null);
            merged.add(draft);
        }
        return merged;
    }

    // ---------- pairs.json ----------

    private static JSONArray mergePairs(Path existingFile, Map<String, EndTypeCap> caps,
                                        JSONArray endpoints, LlmFactory.Llm llm) throws IOException {
        JSONArray merged = new JSONArray();
        Map<String, JSONObject> existing = loadEntries(existingFile);
        Set<String> seenIds = new HashSet<>();
        Set<String> seenCombos = new HashSet<>();

        // 存量条目（人工/历史）原样保留
        for (Map.Entry<String, JSONObject> e : existing.entrySet()) {
            merged.add(e.getValue());
            seenIds.add(e.getKey());
            seenCombos.add(e.getValue().getString("source") + "->" + e.getValue().getString("target"));
        }

        // 确定性种子：hub-and-spoke（含 hub→hub 自组合）
        String hub = detectHub(endpoints);
        if (hub == null) {
            System.out.println("WARN: no available end type with both reader & writer -> no seed pairs;"
                    + " 先在 endpoints.json 将可用端类型 availability 置 true");
        } else {
            System.out.println("seed hub: " + hub);
            addSeed(merged, seenIds, seenCombos, hub, hub, "hub 自组合（参考 pair）");
            for (EndTypeCap cap : caps.values()) {
                if (!cap.endType.equals(hub) && !cap.writers.isEmpty()) {
                    addSeed(merged, seenIds, seenCombos, hub, cap.endType, "hub 源端 -> " + cap.endType + " 目标端");
                }
                if (!cap.endType.equals(hub) && !cap.readers.isEmpty()) {
                    addSeed(merged, seenIds, seenCombos, cap.endType, hub, cap.endType + " 源端 -> hub 目标端");
                }
            }
        }

        // LLM 增选（失败不拖垮起草主流程）
        if (llm != null) {
            try {
                int before = merged.size();
                refineWithLlm(llm, caps, merged, seenIds, seenCombos);
                System.out.println("llm refinement added: " + (merged.size() - before) + " pairs");
            } catch (Exception e) {
                System.err.println("WARN llm refinement fail (seed-only kept): " + e.getMessage());
            }
        }
        return merged;
    }

    /** hub = 第一条 availability=true 且源/目标实现双全的端类型（字典序稳定） */
    private static String detectHub(JSONArray endpoints) {
        for (int i = 0; i < endpoints.size(); i++) {
            JSONObject ep = endpoints.getJSONObject(i);
            if (ep.getBooleanValue("availability")
                    && ep.getString("readerImpl") != null
                    && ep.getString("writerImpl") != null) {
                return ep.getString("endType");
            }
        }
        return null;
    }

    private static void addSeed(JSONArray merged, Set<String> seenIds, Set<String> seenCombos,
                                String source, String target, String rationale) {
        String id = source + "2" + target;
        if (!seenIds.add(id) || !seenCombos.add(source + "->" + target)) {
            return;
        }
        JSONObject p = new JSONObject(true);
        p.put("id", id);
        p.put("source", source);
        p.put("target", target);
        p.put("enabled", false);
        p.put("draftedBy", "seed");
        p.put("rationale", rationale);
        merged.add(p);
    }

    private static void refineWithLlm(LlmFactory.Llm llm, Map<String, EndTypeCap> caps,
                                      JSONArray merged, Set<String> seenIds, Set<String> seenCombos) {
        StringBuilder endTypeList = new StringBuilder();
        for (EndTypeCap cap : caps.values()) {
            endTypeList.append("- ").append(cap.endType)
                    .append(" readers=").append(cap.readers.size())
                    .append(" writers=").append(cap.writers.size());
            if (cap.desc != null) {
                endTypeList.append(" desc=").append(cap.desc);
            }
            endTypeList.append('\n');
        }
        StringBuilder seedList = new StringBuilder();
        for (int i = 0; i < merged.size(); i++) {
            JSONObject p = merged.getJSONObject(i);
            seedList.append(p.getString("source")).append("->").append(p.getString("target")).append('\n');
        }

        String system = "你是数据集成平台的端到端测试架构师，只输出合法 JSON，不要输出任何其他文本。";
        String user = "TIS 平台支持以下源端(reader)/目标端(writer)端类型：\n"
                + endTypeList
                + "\n已有种子组合（hub-and-spoke）：\n" + seedList
                + "\n任务：挑选额外的代表性 source->target 同步组合（数量 5~10，不得与种子重复），\n"
                + "优先考虑：类型系统差异最大的 rdbms 间组合、异构数据模型（文档型/宽表/搜索/消息队列/文件），\n"
                + "以及真实生产常见的迁移链路。source 必须是列表中有 readers 的端类型，target 必须是有 writers 的端类型。\n"
                + "只输出：{\"pairs\":[{\"source\":\"...\",\"target\":\"...\",\"rationale\":\"挑选理由（一句话中文）\"}]}";

        JSONObject resp = llm.chatJson(system, user);
        JSONArray suggested = resp.getJSONArray("pairs");
        if (suggested == null) {
            throw new IllegalStateException("llm response missing pairs array");
        }
        for (int i = 0; i < suggested.size(); i++) {
            JSONObject s = suggested.getJSONObject(i);
            String source = s.getString("source");
            String target = s.getString("target");
            EndTypeCap srcCap = caps.get(source);
            EndTypeCap dstCap = caps.get(target);
            if (srcCap == null || srcCap.readers.isEmpty() || dstCap == null || dstCap.writers.isEmpty()) {
                System.err.println("WARN skip invalid llm pair: " + source + "->" + target);
                continue;
            }
            String id = source + "2" + target;
            if (!seenIds.add(id) || !seenCombos.add(source + "->" + target)) {
                continue;
            }
            JSONObject p = new JSONObject(true);
            p.put("id", id);
            p.put("source", source);
            p.put("target", target);
            p.put("enabled", false);
            p.put("draftedBy", "llm");
            p.put("rationale", s.getString("rationale"));
            merged.add(p);
        }
    }

    // ---------- io ----------

    private static Map<String, JSONObject> loadEntries(Path file) throws IOException {
        Map<String, JSONObject> entries = new LinkedHashMap<>();
        if (!Files.exists(file)) {
            return entries;
        }
        JSONArray arr = JSON.parseArray(FileUtils.readFileToString(file.toFile(), StandardCharsets.UTF_8));
        for (int i = 0; i < arr.size(); i++) {
            JSONObject e = arr.getJSONObject(i);
            entries.put(e.getString("endType") != null
                    ? e.getString("endType") : e.getString("id"), e);
        }
        return entries;
    }

    private static JSONObject loadJson(Path file, String hint) throws IOException {
        if (!Files.exists(file)) {
            throw new IllegalStateException("not found: " + file + "（" + hint + "）");
        }
        return JSON.parseObject(FileUtils.readFileToString(file.toFile(), StandardCharsets.UTF_8));
    }

    private static void write(JSONArray arr, Path target) throws IOException {
        FileUtils.writeStringToFile(target.toFile(), JsonUtil.toString(arr, true), StandardCharsets.UTF_8);
        System.out.println("written: " + target);
    }
}
