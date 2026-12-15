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

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 集合覆盖校验（确定性代码，不是 LLM——AI 起草的组合只能增选，覆盖缺口由这里兜住）。
 *
 * <p>覆盖前提的精确表达：
 * <ul>
 *   <li>每个存在具体 reader impl 的端类型，至少是 ≥1 条 enabled pair 的源端；</li>
 *   <li>每个存在具体 writer impl 的端类型，至少是 ≥1 条 enabled pair 的目标端。</li>
 * </ul>
 *
 * <p>数据源：{@code schema/all-endtypes/_index.json}（SchemaCollectorMain 产出）
 * + {@code matrix/pairs.json}。
 *
 * @author e2e
 */
public class CoverageChecker {

    public static class Report {
        public final Set<String> uncoveredSources = new TreeSet<>();
        public final Set<String> uncoveredTargets = new TreeSet<>();
        /** endType -> 覆盖它的 pair id（源端视角 / 目标端视角） */
        public final Map<String, List<String>> sourcePipelines = new LinkedHashMap<>();
        public final Map<String, List<String>> targetPipelines = new LinkedHashMap<>();
        public int enabledPairs;

        public boolean fullyCovered() {
            return uncoveredSources.isEmpty() && uncoveredTargets.isEmpty();
        }

        public String render() {
            StringBuilder sb = new StringBuilder();
            sb.append("==== coverage report (enabled pairs: ").append(enabledPairs).append(") ====\n");
            sb.append(String.format("%-16s %-10s %s%n", "endType", "as source", "as target"));
            Set<String> all = new TreeSet<>();
            all.addAll(sourcePipelines.keySet());
            all.addAll(targetPipelines.keySet());
            all.addAll(uncoveredSources);
            all.addAll(uncoveredTargets);
            for (String et : all) {
                String src = uncoveredSources.contains(et) ? "UNCOVERED"
                        : (sourcePipelines.containsKey(et) ? "ok" : "-");
                String dst = uncoveredTargets.contains(et) ? "UNCOVERED"
                        : (targetPipelines.containsKey(et) ? "ok" : "-");
                sb.append(String.format("%-16s %-10s %s%n", et, src, dst));
            }
            if (!uncoveredSources.isEmpty()) {
                sb.append("uncovered sources: ").append(String.join(", ", uncoveredSources)).append('\n');
            }
            if (!uncoveredTargets.isEmpty()) {
                sb.append("uncovered targets: ").append(String.join(", ", uncoveredTargets)).append('\n');
            }
            if (fullyCovered()) {
                sb.append("ALL end types covered.\n");
            }
            return sb.toString();
        }
    }

    /** 全量覆盖校验：索引中出现过的 reader/writer 端类型是否都被 enabled pair 覆盖 */
    public static Report fullCheck(JSONObject index, JSONArray pairs) {
        Report report = new Report();

        for (int i = 0; i < pairs.size(); i++) {
            JSONObject p = pairs.getJSONObject(i);
            if (!p.getBooleanValue("enabled")) {
                continue;
            }
            report.enabledPairs++;
            report.sourcePipelines.computeIfAbsent(p.getString("source"), k -> new ArrayList<>())
                    .add(p.getString("id"));
            report.targetPipelines.computeIfAbsent(p.getString("target"), k -> new ArrayList<>())
                    .add(p.getString("id"));
        }

        Set<String> readerEndTypes = endTypesOfRole(index, "reader");
        Set<String> writerEndTypes = endTypesOfRole(index, "writer");
        report.uncoveredSources.addAll(readerEndTypes);
        report.uncoveredSources.removeAll(report.sourcePipelines.keySet());
        report.uncoveredTargets.addAll(writerEndTypes);
        report.uncoveredTargets.removeAll(report.targetPipelines.keySet());
        return report;
    }

    /**
     * 单 pair 硬校验（CaseGen 生成前调，fail-fast）：
     * source 端类型在索引里必须有 reader impl，target 必须有 writer impl。
     */
    public static void checkPair(JSONObject pair, JSONObject index) {
        String id = pair.getString("id");
        String src = pair.getString("source");
        String dst = pair.getString("target");
        if (!hasImpl(index, "reader", src)) {
            throw new IllegalStateException("pair [" + id + "]: source endType [" + src
                    + "] has no reader impl in schema index (re-run SchemaCollectorMain?)");
        }
        if (!hasImpl(index, "writer", dst)) {
            throw new IllegalStateException("pair [" + id + "]: target endType [" + dst
                    + "] has no writer impl in schema index (re-run SchemaCollectorMain?)");
        }
    }

    public static Set<String> endTypesOfRole(JSONObject index, String role) {
        Set<String> result = new LinkedHashSet<>();
        JSONArray impls = index.getJSONArray("impls");
        if (impls == null) {
            return result;
        }
        for (int i = 0; i < impls.size(); i++) {
            JSONObject r = impls.getJSONObject(i);
            if (role.equals(r.getString("role")) && r.getString("endType") != null) {
                result.add(r.getString("endType"));
            }
        }
        return result;
    }

    private static boolean hasImpl(JSONObject index, String role, String endType) {
        JSONArray impls = index.getJSONArray("impls");
        if (impls == null || endType == null) {
            return false;
        }
        for (int i = 0; i < impls.size(); i++) {
            JSONObject r = impls.getJSONObject(i);
            if (role.equals(r.getString("role")) && endType.equals(r.getString("endType"))) {
                return true;
            }
        }
        return false;
    }
}
