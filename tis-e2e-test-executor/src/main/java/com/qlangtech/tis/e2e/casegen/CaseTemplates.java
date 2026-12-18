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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * builtin case 模板注册表：模板选择权在数据（endpoints.json 的 {@code caseTemplate} 声明），
 * pipeline 代码零 endType 特判——新增端类型 = 注册新模板 + curation 数据声明，不改 CaseGenMain。
 *
 * <p>模板实现做<b>结构化适用性校验</b>（按端点元数据字段判断，绝不按 endType 名称分支）：
 * 端点声明不满足模板要求时抛 {@link IllegalStateException}，调用方降级 incomplete 骨架。
 *
 * <p>基线 case 清单亦为数据：源端 {@code fixture.baselines} 声明每条基线的
 * slug/table/title/ddlFile/insertFile（SQL 内容留在 preconditions/ fixture 文件，JSON 只存路径指针）。
 *
 * @author e2e
 */
public final class CaseTemplates {

    private CaseTemplates() {
    }

    /** builtin 模板 SPI：name 即 endpoints.json {@code caseTemplate} 的声明值 */
    public interface CaseTemplate {

        String name();

        List<JSONObject> generate(JSONObject pair, JSONObject src, JSONObject dst) throws Exception;
    }

    private static final Map<String, CaseTemplate> REGISTRY = new LinkedHashMap<>();

    static {
        register(new RdbmsFullSync());
    }

    private static void register(CaseTemplate t) {
        REGISTRY.put(t.name(), t);
    }

    /**
     * 按声明名查模板并生成，产物追加进 out。
     *
     * @return 命中时返回 generatedBy 标注（builtin-template:&lt;name&gt;）；
     *         miss 返回 empty（调用方 WARN + incomplete 骨架）；
     *         hit 但端点声明不满足模板要求时抛 IllegalStateException（调用方同样降级 incomplete）
     */
    public static Optional<String> dispatch(String templateName, JSONObject pair,
                                            JSONObject src, JSONObject dst,
                                            List<JSONObject> out) throws Exception {
        CaseTemplate t = templateName != null ? REGISTRY.get(templateName) : null;
        if (t == null) {
            return Optional.empty();
        }
        out.addAll(t.generate(pair, src, dst));
        return Optional.of("builtin-template:" + t.name());
    }

    /**
     * RDBMS 全量同步基线模板（注册名沿用 endpoints.json 存量声明 "mysql-full"，
     * 实现按端点元数据参数化，适用于任何 rdbms 族 pair）。
     *
     * <p>遍历源端 {@code fixture.baselines} 逐条生成 case。适用要求（结构校验）：
     * 源端须有 readerImpl + dsInstance.source + fixture.baselines，目标端须有
     * writerImpl + dsInstance.target；两端 verify.strategy=jdbc 时追加 jdbc 比对
     * assert，否则仅 ui 断言（runner 对 strategy=none 自动跳过 jdbc 比对）。
     */
    private static final class RdbmsFullSync implements CaseTemplate {

        @Override
        public String name() {
            return "mysql-full";
        }

        @Override
        public List<JSONObject> generate(JSONObject pair, JSONObject src, JSONObject dst) {
            require(src.getString("readerImpl"),
                    "source endType [" + src.getString("endType") + "] missing readerImpl");
            require(dst.getString("writerImpl"),
                    "target endType [" + dst.getString("endType") + "] missing writerImpl");
            require(CaseGenMain.dsInstanceName(src, "source"), "source endpoint missing dsInstance.source");
            require(CaseGenMain.dsInstanceName(dst, "target"), "target endpoint missing dsInstance.target");

            JSONObject fixture = src.getJSONObject("fixture");
            JSONArray baselines = fixture != null ? fixture.getJSONArray("baselines") : null;
            if (baselines == null || baselines.isEmpty()) {
                throw new IllegalStateException("source endpoint [" + src.getString("endType")
                        + "] fixture.baselines empty: this template generates one case per declared baseline");
            }

            String pairId = pair.getString("id");
            String srcDs = CaseGenMain.dsInstanceName(src, "source");
            String dstDs = CaseGenMain.dsInstanceName(dst, "target");
            String pipelinePrefix = src.getString("endType") + "_" + dst.getString("endType");
            // pipeline 名预算：runner 会在 base 后拼接 "_<runId>"（16 字符），服务端上限 40 ——
            // base 截断到 24 字符，全量名恒 ≤40，避免 step1 每轮触发长度修复
            pipelinePrefix = pipelinePrefix.length() > 24
                    ? pipelinePrefix.substring(0, 24) : pipelinePrefix;
            boolean jdbcVerify = CaseGenMain.isJdbcVerify(src) && CaseGenMain.isJdbcVerify(dst);

            List<JSONObject> cases = new ArrayList<>();
            for (int i = 0; i < baselines.size(); i++) {
                JSONObject b = baselines.getJSONObject(i);
                String slug = require(b.getString("slug"),
                        "fixture.baselines[" + i + "] missing slug");
                String table = require(b.getString("table"),
                        "fixture.baselines[" + i + "] missing table");
                cases.add(skeleton(
                        pairId + "-" + slug + "-01",
                        b.getString("title") != null ? b.getString("title") : slug + " 全量同步基线",
                        budgetPipelineName(pipelinePrefix, slug),
                        table,
                        b.getString("ddlFile"),
                        b.getString("insertFile"),
                        src, dst, srcDs, dstDs, jdbcVerify));
            }
            return cases;
        }

        /** 单条基线的 case 骨架：step1~step7+build 固定流程，字段值取自端点声明与 baseline 数据 */
        private JSONObject skeleton(String caseId, String title, String pipelineName, String table,
                                    String ddlFile, String insertFile,
                                    JSONObject src, JSONObject dst, String srcDs, String dstDs,
                                    boolean jdbcVerify) {
            JSONObject c = new JSONObject(true);
            JSONObject meta = new JSONObject(true);
            meta.put("id", caseId);
            meta.put("title", title);
            meta.put("family", pipelineName);
            meta.put("pipelineName", pipelineName);
            String passwordRef = CaseGenMain.verifyOf(src, "passwordRef", null);
            if (jdbcVerify && passwordRef == null) {
                System.err.println("WARN source endpoint [" + src.getString("endType")
                        + "] verify.passwordRef not declared (jdbc verify needs it)");
            }
            meta.put("passwordRef", passwordRef);
            meta.put("generatedBy", "TEMPLATE");
            meta.put("verify", CaseGenMain.jdbcVerifyMeta(src, dst, srcDs, dstDs));
            c.put("meta", meta);

            JSONArray preconditions = new JSONArray();
            JSONObject pre = new JSONObject(true);
            pre.put("type", "sql");
            pre.put("target", "source");
            pre.put("table", table);
            pre.put("ddlFile", ddlFile);
            pre.put("insertFile", insertFile);
            preconditions.add(pre);
            c.put("preconditions", preconditions);

            JSONArray steps = new JSONArray();

            JSONObject step1 = new JSONObject(true);
            step1.put("step", "step1");
            JSONObject f1 = new JSONObject(true);
            f1.put("name", pipelineName);
            f1.put("globalCfg", CaseGenMain.ENV_GLOBAL_CFG);
            f1.put("dptId", CaseGenMain.ENV_DPT_ID);
            f1.put("recept", CaseGenMain.ENV_RECEPT);
            step1.put("fields", f1);
            steps.add(step1);

            JSONObject step2 = new JSONObject(true);
            step2.put("step", "step2");
            JSONObject reader = new JSONObject(true);
            reader.put("impl", src.getString("dsImpl"));
            reader.put("action", "useExisting");
            reader.put("name", srcDs);
            reader.put("label", src.getString("label"));
            step2.put("reader", reader);
            JSONObject writer = new JSONObject(true);
            writer.put("impl", dst.getString("dsImpl"));
            writer.put("action", "useExisting");
            writer.put("name", dstDs);
            writer.put("label", dst.getString("label"));
            step2.put("writer", writer);
            steps.add(step2);

            JSONObject step3 = new JSONObject(true);
            step3.put("step", "step3");
            JSONObject readerPlugin = new JSONObject(true);
            readerPlugin.put("impl", src.getString("readerImpl"));
            JSONObject rf = new JSONObject(true);
            // 只输出决策字段：fetchSize 等 required+default 字段由 UI 表单预填默认值（lean schema 亦不含）
            rf.put("dbName", srcDs);
            readerPlugin.put("fields", rf);
            step3.put("plugin", readerPlugin);
            steps.add(step3);

            JSONObject step4 = new JSONObject(true);
            step4.put("step", "step4");
            JSONObject t = new JSONObject(true);
            t.put("table", table);
            t.put("pk", new JSONArray(List.of("id")));
            t.put("columns", "*");
            step4.put("tables", new JSONArray(List.of(t)));
            // transformer：模板路径分配 2 个 UDF（Copy Field + SubStr，覆盖「已有列→虚拟列」
            // 与「列值截取」两类核心转换；其余 7 个由 LLM 主路径/其他 pair 分摊）
            step4.put("transformer", buildTemplateTransformer(table));
            steps.add(step4);

            JSONObject step5 = new JSONObject(true);
            step5.put("step", "step5");
            JSONObject writerPlugin = new JSONObject(true);
            writerPlugin.put("impl", dst.getString("writerImpl"));
            JSONObject wf = new JSONObject(true);
            wf.put("dbName", dstDs);
            // writeMode Option label = 枚举常量名（IWriteModeSupport.supportModes），val 才是小写 token
            wf.put("writeMode", "Insert");
            wf.put("batchSize", 1024);
            writerPlugin.put("fields", wf);
            step5.put("plugin", writerPlugin);
            steps.add(step5);

            JSONObject step7 = new JSONObject(true);
            step7.put("step", "step7");
            step7.put("action", "create");
            steps.add(step7);

            JSONObject build = new JSONObject(true);
            build.put("step", "build");
            build.put("trigger", true);
            build.put("successText", "成功");
            build.put("timeoutMs", 900000);
            steps.add(build);

            // 增量三步：仅 mysql→mysql（flink cdc 依赖源端 binlog + 目标端支持增量写）
            if (jdbcVerify) {
                JSONObject incr = new JSONObject(true);
                incr.put("step", "incr");
                JSONObject mq = new JSONObject(true);
                mq.put("impl", "com.qlangtech.tis.plugins.incr.flink.cdc.mysql.FlinkCDCMySQLSourceFactory");
                mq.put("fields", new JSONObject(true));
                JSONObject incrConfig = new JSONObject(true);
                incrConfig.put("displayName", "Flink");
                JSONObject cfgFields = new JSONObject(true);
                cfgFields.put("flinkCluster", "flink201");
                incrConfig.put("fields", cfgFields);
                incr.put("incrConfig", incrConfig);
                JSONObject sink = new JSONObject(true);
                sink.put("impl", "com.qlangtech.tis.plugin.incr.TISSinkFactory");
                sink.put("displayName", "StreamAPI");
                sink.put("fields", new JSONObject(true));
                mq.put("displayName", "Flink-CDC-MySQL");
                incr.put("mq", mq);
                incr.put("sink", sink);
                steps.add(incr);

                JSONObject incrVerify = new JSONObject(true);
                incrVerify.put("step", "incrVerify");
                incrVerify.put("changeFile", "preconditions/mysql/full_types_incr_change.sql");
                incrVerify.put("pollTimeoutMs", 180000);
                steps.add(incrVerify);

                JSONObject incrTeardown = new JSONObject(true);
                incrTeardown.put("step", "incrTeardown");
                steps.add(incrTeardown);
            }

            c.put("steps", steps);

            JSONArray asserts = new JSONArray();
            JSONObject a1 = new JSONObject(true);
            a1.put("type", "ui");
            a1.put("expect", "buildProgressLiteralState=成功");
            asserts.add(a1);
            if (jdbcVerify) {
                JSONObject a2 = new JSONObject(true);
                a2.put("type", "jdbc");
                a2.put("sourceTable", table);
                a2.put("targetTable", table);
                a2.put("orderBy", "id");
                a2.put("normalize", new JSONArray(List.of("bit", "blob", "geometry", "decimal", "datetime", "float")));
                a2.put("dedupTargetRows", true);
                asserts.add(a2);
            }
            c.put("asserts", asserts);

            // transformer 虚拟列断言（Copy Field 语义：目标虚拟列值==源字段值）
            if (jdbcVerify) {
                JSONObject a3 = new JSONObject(true);
                a3.put("targetCol", "varchar_c_copy");
                a3.put("sourceCol", "varchar_c");
                ((JSONObject) asserts.get(asserts.size() - 1)).put("virtualColumnAsserts",
                        new JSONArray(List.of(a3)));
            }

            return c;
        }

        /**
         * 模板内置 transformer 声明：2 个 UDF（Copy Field + SubStr），目标端虚拟列命名固定。
         * 目标端 DDL 需含 varchar_c_copy / varchar_c_substr 列（preconditions fixture 超集）。
         */
        private static JSONObject buildTemplateTransformer(String table) {
            JSONObject transformer = new JSONObject(true);
            transformer.put("skip", false);

            JSONObject copyFields = new JSONObject(true);
            copyFields.put("from", "varchar_c");
            JSONObject copyTo = new JSONObject(true);
            copyTo.put("name", "varchar_c_copy");
            copyFields.put("to", copyTo);

            JSONObject substrFields = new JSONObject(true);
            substrFields.put("from", "varchar_c");
            substrFields.put("start", 1);
            substrFields.put("length", 5);
            JSONObject substrTo = new JSONObject(true);
            substrTo.put("name", "varchar_c_substr");
            substrFields.put("to", substrTo);

            JSONObject copyUdf = new JSONObject(true);
            copyUdf.put("impl", "com.qlangtech.tis.plugin.datax.transformer.impl.CopyValUDF");
            copyUdf.put("displayName", "Copy Field");
            copyUdf.put("fields", copyFields);

            JSONObject substrUdf = new JSONObject(true);
            substrUdf.put("impl", "com.qlangtech.tis.plugin.datax.transformer.impl.SubStrUDF");
            substrUdf.put("displayName", "SubStr");
            substrUdf.put("fields", substrFields);

            transformer.put("udfs", new JSONArray(List.of(copyUdf, substrUdf)));
            return transformer;
        }

        /**
         * pipeline 基名预算：runner 会在基名后拼接 "_<runId>"（16 字符），服务端上限 40 ——
         * 基名超预算时截断，避免 step1 每轮触发长度修复（repair 会改写 case.json 的
         * meta.pipelineName，造成生成产物与运行名漂移）。
         */
        private static String budgetPipelineName(String pipelinePrefix, String slug) {
            String base = pipelinePrefix + "_e2e_" + slug;
            return base.length() > 24 ? base.substring(0, 24) : base;
        }

        private static String require(String v, String msg) {
            if (v == null || v.isEmpty()) {
                throw new IllegalStateException(msg);
            }
            return v;
        }
    }
}
