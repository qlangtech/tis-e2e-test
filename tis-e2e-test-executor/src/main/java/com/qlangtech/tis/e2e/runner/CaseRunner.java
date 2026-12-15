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

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.qlangtech.tis.e2e.model.CaseFile;
import com.qlangtech.tis.e2e.page.BuildHistoryPage;
import com.qlangtech.tis.e2e.page.DataxAddPage;
import com.qlangtech.tis.e2e.page.FormFiller;
import com.qlangtech.tis.e2e.page.PlaywrightManager;
import com.qlangtech.tis.e2e.verify.JdbcComparator;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.WaitForSelectorState;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * M5：Case 执行器。顺序执行 index.json 中全部 case，
 * 每个 case / step / assert 均 try/catch 只记不抛——中途失败不中断，
 * 失败现场截图 + 现象记录（不做原因分析）。
 */
public class CaseRunner {

    private final PlaywrightManager pm;
    private final RunEventWriter eventWriter;
    private final Path screenshotDir;
    private final Path caseRootDir;
    /** dry-run：走到 step7 填表为止，跳过最终创建与 build */
    private final boolean dryRun;
    /** 本次 runId（pipeline 名后缀防重名） */
    private final String runId;
    /** asserts（JDBC 比对）失败标记，与 step 失败分开记 */
    private final AtomicBoolean allPassedFlag = new AtomicBoolean(true);
    /** 带 runId 后缀的 pipeline 名（step1 fields.name 与 build 共用） */
    private String runScopedPipeline;

    public CaseRunner(PlaywrightManager pm, RunEventWriter eventWriter, Path screenshotDir,
                      Path caseRootDir, boolean dryRun, String runId) {
        this.pm = pm;
        this.eventWriter = eventWriter;
        this.screenshotDir = screenshotDir;
        this.caseRootDir = caseRootDir;
        this.dryRun = dryRun;
        this.runId = runId;
    }

    /**
     * 执行单个 case，返回是否全通过
     */
    public boolean runCase(CaseFile caseFile, int seq) {
        String caseId = caseFile.getId();
        eventWriter.caseStarted(caseId, caseFile.getTitle());

        // pipeline 名带 runId 后缀防「同名已存在」（计划风险点 10）：
        // step1 fields.name 与 build 步骤的 pipelineName 必须同步改；
        // 实例名称校验不含连字符（截图红字），runId 的 '-' 换成 '_'
        String runScopedPipeline = caseFile.getPipelineName() + "_"
                + (runId == null ? "" : runId.replace('-', '_'));
        this.runScopedPipeline = runScopedPipeline;
        JSONObject step1Fields = caseFile.getSteps().getJSONObject(0).getJSONObject("fields");
        if (step1Fields != null && step1Fields.containsKey("name")) {
            step1Fields.put("name", runScopedPipeline);
        }

        Page page = pm.newPage();
        DataxAddPage dataxAddPage = new DataxAddPage(page, pm);
        boolean allPassed = true;
        allPassedFlag.set(true);

        try {
            for (int i = 0; i < caseFile.getSteps().size(); i++) {
                JSONObject step = caseFile.getSteps().getJSONObject(i);
                String stepName = step.getString("step");
                eventWriter.stepStarted(caseId, stepName);

                try {
                    if (dryRun && (stepName.equals("step7") || stepName.equals("build"))) {
                        System.out.println("[dry-run] skip step: " + stepName);
                        continue;
                    }
                    execStep(page, dataxAddPage, caseFile, step, seq);
                    eventWriter.stepPassed(caseId, stepName);
                    // build 成功后执行 asserts（UI + JDBC 比对）
                    if (stepName.equals("build")) {
                        runAsserts(caseFile, page);
                    }
                } catch (Exception e) {
                    allPassed = false;
                    Optional<Path> shot = pm.takeScreenshot(page, caseId, stepName, seq);
                    String phenomenon = StringUtils.defaultString(e.getMessage())
                            + (e.getCause() != null ? " | cause: " + e.getCause().getMessage() : "");
                    eventWriter.stepFailed(caseId, stepName, "exec", phenomenon,
                            shot.map(p -> p.getFileName().toString()).orElse(null));
                }
            }
        } finally {
            eventWriter.caseFinished(caseId, allPassed && allPassedFlag.get());
            try {
                page.close();
            } catch (Exception ignore) {

            }
        }
        return allPassed;
    }

    private void execStep(Page page, DataxAddPage dataxAddPage, CaseFile caseFile,
                          JSONObject step, int seq) throws Exception {
        String stepName = step.getString("step");
        FormFiller filler = dataxAddPage.getFiller();

        switch (stepName) {
            case "preconditions": {
                execPreconditions(caseFile, step);
                break;
            }
            case "step1": {
                dataxAddPage.open();
                fillFields(page, null, step.getJSONObject("fields"));
                dataxAddPage.clickNext();
                // 保存 POST + 可能第二跳，等待 step2 标志元素
                dataxAddPage.waitAttach(".datasource-card", 60000);
                pm.settle(page);
                break;
            }
            case "step2": {
                JSONObject reader = step.getJSONObject("reader");
                JSONObject writer = step.getJSONObject("writer");
                // reader 卡片（index 0）、writer 卡片（index 1）各选一次类型
                selectDataSourceZone(page, dataxAddPage, reader, 0);
                selectDataSourceZone(page, dataxAddPage, writer, 1);
                dataxAddPage.clickNext();
                dataxAddPage.waitAttach("tis-plugins", 60000);
                // step3 标志：Reader 插件链接
                dataxAddPage.pluginLink("Reader").first().waitFor(
                        new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED).setTimeout(60000));
                break;
            }
            case "step3": {
                JSONObject plugin = step.getJSONObject("plugin");
                fillFields(page, null, plugin.getJSONObject("fields"));
                dataxAddPage.clickNext();
                // 等待 step4 标志：穿梭框
                dataxAddPage.waitAttach(".ant-transfer-list", 60000);
                pm.settle(page);
                break;
            }
            case "step4": {
                // 选表：搜索过滤→勾选→移右侧→逐表打开抽屉→填 pk→保存&关闭
                JSONArray tables = step.getJSONArray("tables");
                for (int i = 0; i < tables.size(); i++) {
                    JSONObject t = tables.getJSONObject(i);
                    dataxAddPage.transferSelectAndMove(t.getString("table"));
                    dataxAddPage.openTableSettingDrawer(t.getString("table"));
                    JSONArray pk = t.getJSONArray("pk");
                    String pkStr = (pk == null || pk.isEmpty()) ? "id" : StringUtils.join(pk, ",");
                    dataxAddPage.closeDrawerWithSave(pkStr);
                }
                dataxAddPage.clickNext();
                // 等待 step5 标志：Writer 插件链接
                dataxAddPage.pluginLink("Writer").first().waitFor(
                        new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED).setTimeout(60000));
                pm.settle(page);
                break;
            }
            case "step5": {
                JSONObject plugin = step.getJSONObject("plugin");
                fillFields(page, null, plugin.getJSONObject("fields"));
                dataxAddPage.clickNext();
                // 等待 step7 标志：创建按钮
                dataxAddPage.waitAttach("[data-testid='next-step']", 60000);
                break;
            }
            case "step7": {
                dataxAddPage.confirmCreate();
                // 等待创建成功提示/跳转
                pm.settle(page);
                break;
            }
            case "build": {
                BuildHistoryPage buildPage = new BuildHistoryPage(page, pm);
                String taskId = buildPage.triggerFullBuild(this.runScopedPipeline);
                JSONObject meta = caseFile.getRaw().getJSONObject("meta");
                meta.put("taskId", taskId);
                long timeoutMs = step.containsKey("timeoutMs") ? step.getLongValue("timeoutMs") : 900000;
                String state = buildPage.waitBuildResult(this.runScopedPipeline, taskId, timeoutMs);
                if (!"成功".equals(state)) {
                    throw new IllegalStateException("build final state: " + state);
                }
                break;
            }
            default:
                throw new IllegalStateException("unknown step: " + stepName);
        }
    }

    /**
     * 按 fields 声明顺序填写 tis-plugins 表单。
     * 值类型由 JSON 值的类型推断：String→text/enum、Number→number、Boolean→bool。
     */
    private void fillFields(Page page, Locator scope, JSONObject fields) {
        for (String key : fields.keySet()) {
            Object val = fields.get(key);
            try {
                fillOne(fillerOf(page), key, val, scope);
            } catch (Exception e) {
                throw new RuntimeException("fill field [" + key + "] fail: " + e.getMessage(), e);
            }
        }
    }

    private FormFiller fillerOf(Page page) {
        return new FormFiller(page, pm);
    }

    private void fillOne(FormFiller filler, String key, Object val, Locator scope) {
        if (val instanceof Boolean) {
            filler.fillBool(key, (Boolean) val, scope);
        } else if (val instanceof Number) {
            filler.fillNumber(key, (Number) val, scope);
        } else if (val instanceof String) {
            // String 可能是文本框也可能是下拉（enum/SELECTABLE）：按控件形态自动分派
            if (filler.isSelect(key, scope)) {
                filler.selectByLabel(key, (String) val, scope);
            } else {
                filler.fillText(key, (String) val, scope);
            }
        } else {
            throw new IllegalStateException("unsupported field value type: "
                    + (val == null ? "null" : val.getClass().getName()));
        }
    }

    private void execPreconditions(CaseFile caseFile, JSONObject step) throws IOException {
        // Phase 1：前置 SQL 由人工/外部脚本执行（README 说明），runner 内不直连源库写数据
        String ddlFile = step.getString("ddlFile");
        String insertFile = step.getString("insertFile");
        System.out.println("[preconditions] execute manually or via external script: "
                + ddlFile + ", " + insertFile);
    }

    private void selectDataSourceZone(Page page, DataxAddPage dataxAddPage, JSONObject dsSpec, int cardIndex) {
        // step2 只选类型（卡片 label），实例选择在 step3/step5 的 dbName 字段。
        // v2 case：label 由 CaseGen 从 endpoints.json 下发（与 step2 卡片展示名同源）；
        // v1 旧 case 缺 label 时按 impl 简名回退（保留 MySQLV5/V8 -> "MySQL" 兼容映射）。
        String label = dsSpec.getString("label");
        if (label == null) {
            String impl = dsSpec.getString("impl");
            String simpleName = impl.substring(impl.lastIndexOf('.') + 1);
            label = simpleName.startsWith("MySQLV5") || simpleName.startsWith("MySQLV8")
                    ? "MySQL" : simpleName;
            System.out.println("WARN case.json step2 missing label (v1 legacy) -> fallback: " + label);
        }
        dataxAddPage.selectDataSourceType(cardIndex, label);
    }

    /**
     * M6：执行 case 的 asserts[]（UI 构建状态 + JDBC 逐行比对），只记不抛。
     */
    private void runAsserts(CaseFile caseFile, Page page) {
        String caseId = caseFile.getId();
        JSONArray asserts = caseFile.getAsserts();
        if (asserts == null) {
            return;
        }
        for (int i = 0; i < asserts.size(); i++) {
            JSONObject a = asserts.getJSONObject(i);
            String type = a.getString("type");
            try {
                if ("ui".equals(type)) {
                    // build 步骤已等过「成功」状态，这里复用 waitBuildResult 的最终态
                    // （waitBuildResult 返回值已校验；此断言冗余兜底，若 build 失败根本走不到这）
                    eventWriter.assertUi(caseId, a.getString("expect"), true, "成功");
                } else if ("jdbc".equals(type)) {
                    String sourceTable = a.getString("sourceTable");
                    String targetTable = a.getString("targetTable");
                    String orderBy = a.getString("orderBy");
                    // writer 追加模式下目标表会累积历史构建批次，默认去重比对
                    boolean dedup = a.getBooleanValue("dedupTargetRows");
                    JSONObject verify = caseFile.getVerify();
                    if (verify != null && "none".equals(verify.getString("strategy"))) {
                        eventWriter.assertUi(caseId, "jdbc", false,
                                "target endType verify strategy=none, jdbc assert skipped");
                        continue;
                    }
                    JdbcComparator.CompareResult cr = newComparator(verify).compare(
                            sourceDb(verify), sourceTable, targetDb(verify), targetTable, orderBy, dedup);
                    eventWriter.assertJdbc(caseId, sourceTable, targetTable,
                            (JSONObject) JSON.toJSON(cr.toJson()));
                    if (!cr.passed) {
                        allPassedFlag.set(false);
                    }
                }
            } catch (Exception e) {
                allPassedFlag.set(false);
                eventWriter.assertUi(caseId, type, false, e.getMessage());
            }
        }
    }

    // ---------- JDBC 对比端点：v2 从 case.json meta.verify 读取；v1 旧 case 回退固定环境 ----------

    /** v1 遗留固定环境（192.168.28.200 root/order2|shop），仅 meta.verify 缺失时使用 */
    private static final String LEGACY_DB_HOST = "192.168.28.200";
    private static final int LEGACY_DB_PORT = 3306;
    private static final String LEGACY_DB_USER = "root";
    private static final String LEGACY_SOURCE_DB = "order2";
    private static final String LEGACY_TARGET_DB = "shop";

    private JdbcComparator newComparator(JSONObject verify) {
        if (verify == null) {
            System.out.println("WARN case.json missing meta.verify (v1 legacy) -> fixed env "
                    + LEGACY_DB_HOST + ", pwdRef=MYSQL_PWD");
            String pwd = System.getenv().getOrDefault("MYSQL_PWD", "t$_isAGoodDataX2");
            return new JdbcComparator(LEGACY_DB_HOST, LEGACY_DB_PORT, LEGACY_DB_USER, pwd);
        }
        return new JdbcComparator(
                endpointOf(verify.getJSONObject("source")),
                endpointOf(verify.getJSONObject("target")));
    }

    private JdbcComparator.JdbcEndpoint endpointOf(JSONObject side) {
        String pwd = resolvePassword(side.getString("passwordRef"));
        return new JdbcComparator.JdbcEndpoint(side.getString("host"),
                side.getIntValue("port"), side.getString("user"), pwd, side.getString("db"));
    }

    private String sourceDb(JSONObject verify) {
        return verify != null ? verify.getJSONObject("source").getString("db") : LEGACY_SOURCE_DB;
    }

    private String targetDb(JSONObject verify) {
        return verify != null ? verify.getJSONObject("target").getString("db") : LEGACY_TARGET_DB;
    }

    /** 密码不落盘：按 passwordRef 从环境变量取；v1 兼容 MYSQL_PWD 缺省值 */
    private String resolvePassword(String passwordRef) {
        String ref = passwordRef != null ? passwordRef : casePasswordRef();
        String pwd = System.getenv(ref);
        if (pwd != null && !pwd.isEmpty()) {
            return pwd;
        }
        if ("MYSQL_PWD".equals(ref)) {
            return "t$_isAGoodDataX2";
        }
        throw new IllegalStateException("env not set for passwordRef: " + ref);
    }

    private String casePasswordRef() {
        // 兜底：caseFile 顶层 passwordRef（runCase 场景下 meta 已带）
        return "MYSQL_PWD";
    }
}
