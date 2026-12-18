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
import com.alibaba.fastjson.parser.Feature;
import com.qlangtech.tis.e2e.RootPaths;
import com.qlangtech.tis.e2e.model.CaseFile;
import com.qlangtech.tis.e2e.page.BuildHistoryPage;
import com.qlangtech.tis.e2e.page.DataxAddPage;
import com.qlangtech.tis.e2e.page.FormFiller;
import com.qlangtech.tis.e2e.page.PlaywrightManager;
import com.qlangtech.tis.e2e.page.TransformerDrawerPage;
import com.qlangtech.tis.e2e.verify.JdbcComparator;
import com.qlangtech.tis.trigger.util.JsonUtil;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.WaitForSelectorState;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * M5：Case 执行器。顺序执行 index.json 中全部 case，
 * Case 级不中断：单个 case 失败（含 step 失败即中断本 case）不影响后续 case 执行；
 * step 失败现场截图 + 现象记录（不做原因分析），asserts 失败只记不抛。
 */
public class CaseRunner {

    private static final Logger LOG = LoggerFactory.getLogger(CaseRunner.class);

    // ---------- step 名（case.json steps[].step 枚举，与 CaseGenMain 的 schema 声明同源） ----------

    public static final String STEP_PRECONDITIONS = "preconditions";
    public static final String STEP1 = "step1";
    public static final String STEP2 = "step2";
    public static final String STEP3 = "step3";
    public static final String STEP4 = "step4";
    public static final String STEP5 = "step5";
    public static final String STEP7 = "step7";
    public static final String STEP_BUILD = "build";
    public static final String STEP_INCR = "incr";
    public static final String STEP_INCR_VERIFY = "incrVerify";
    public static final String STEP_INCR_TEARDOWN = "incrTeardown";

    // ---------- case.json JSON key ----------

    public static final String KEY_STEP = "step";
    public static final String KEY_FIELDS = "fields";
    public static final String KEY_PLUGIN = "plugin";
    public static final String KEY_IMPL = "impl";
    public static final String KEY_NAME = "name";
    public static final String KEY_READER = "reader";
    public static final String KEY_WRITER = "writer";
    public static final String KEY_TABLES = "tables";
    private static final String KEY_TABLE = "table";
    private static final String KEY_PK = "pk";
    public static final String KEY_META = "meta";
    private static final String KEY_LABEL = "label";
    private static final String KEY_TIMEOUT_MS = "timeoutMs";
    private static final String KEY_TYPE = "type";
    private static final String KEY_STRATEGY = "strategy";
    /**
     * jdbc 断言的目标表（清场白名单来源）
     */
    private static final String KEY_TARGET_TABLE = "targetTable";
    /**
     * ds 实例引用字段（step3/step5 plugin.fields.dbName → DataSourceFactory 实例 id）
     */
    private static final String KEY_DB_NAME = "dbName";
    /** step4.transformer 声明键 */
    public static final String KEY_TRANSFORMER = "transformer";
    /** endpoints.json 端点 endType 键 / mysql 端点标识 / verify 声明键（legacy 凭据来源） */
    private static final String KEY_ENDTYPE = "endType";
    private static final String KEY_CHANGE_FILE = "changeFile";
    private static final String KEY_POLL_TIMEOUT_MS = "pollTimeoutMs";
    /** incrVerify 轮询比对间隔 */
    private static final long INCR_POLL_INTERVAL_MS = 5000;
    /** incrVerify 轮询默认超时 */
    private static final long DFT_INCR_POLL_TIMEOUT_MS = 180_000;
    private static final String ENDTYPE_MYSQL = "mysql";
    private static final String KEY_VERIFY = "verify";
    /** step7.action / build.trigger / transformer.skip / transformer.udfs[].displayName（CaseValidator/TransformerDrawerPage 共用） */
    public static final String KEY_ACTION = "action";
    public static final String KEY_TRIGGER = "trigger";
    public static final String KEY_SKIP = "skip";
    public static final String KEY_UDFS = "udfs";
    public static final String KEY_DISPLAY_NAME = "displayName";
    // 修复回写相关
    private static final String KEY_STEPS = "steps";
    /**
     * meta 中 pipeline 基名（step1.fields.name 的运行期源头）
     */
    private static final String KEY_PIPELINE_NAME = "pipelineName";
    /**
     * caseUpdated 事件 target：回写 meta.pipelineName（step1.fields.name 的源头）
     */
    private static final String TARGET_META_PIPELINE_NAME = "meta.pipelineName";
    /**
     * caseUpdated 事件 target：回写 steps[].fields / steps[].plugin.fields
     */
    private static final String TARGET_STEPS_FIELDS = "steps.fields";

    // ---------- 环境变量 / legacy 常量 ----------

    /**
     * 密码不落盘：一律走 passwordRef 环境变量引用
     */
    public static final String ENV_MYSQL_PWD = "MYSQL_PWD";
    /**
     * v1 遗留固定环境（192.168.28.200 root/order2|shop），仅 meta.verify 缺失时使用
     */
    private static final String LEGACY_DB_HOST = "192.168.28.200";
    private static final int LEGACY_DB_PORT = 3306;
    private static final String LEGACY_DB_USER = "root";
    private static final String LEGACY_SOURCE_DB = "order2";
    private static final String LEGACY_TARGET_DB = "shop";

    /**
     * dry-run 默认 build 超时
     */
    private static final long DEFAULT_BUILD_TIMEOUT_MS = 900_000;
    /**
     * step 切换等待（新步骤标志元素 / probe 总超时）
     */
    private static final long STEP_SWITCH_TIMEOUT_MS = 60_000;
    /**
     * step5 成功判据：step7 的创建按钮（tis-steps-tools-bar 的 next-step 每步都有，不能作判据）
     */
    private static final String SEL_STEP7_CREATE_BTN = "button:has-text('" + DataxAddPage.BTN_CREATE + "')";
    /**
     * ds 实例自举的配置来源（endpoints.json + 采集 schema 根）
     */
    private static final String BOOTSTRAP_ENDPOINTS_PATH = "matrix/endpoints.json";
    private static final String SCHEMA_DIR = "schema/all-endtypes";

    private final PlaywrightManager pm;
    private final RunEventWriter eventWriter;
    private final Path screenshotDir;
    /**
     * 当前 case.json 路径（LLM 修复验证通过后回写沉淀用）
     */
    private final Path caseFile;
    /**
     * dry-run：走到 step7 填表为止，跳过最终创建与 build
     */
    private final boolean dryRun;
    /**
     * build 前是否 TRUNCATE asserts 目标表（--no-reset-target 关闭）
     */
    private final boolean resetTarget;
    /**
     * 本次 runId（pipeline 名后缀防重名）
     */
    private final String runId;
    /**
     * 运行期字段修复代理（llm.json 缺失 → 纯快速失败模式）
     */
    private final FieldRepairAgent repairAgent = new FieldRepairAgent();
    /**
     * asserts（JDBC 比对）失败标记，与 step 失败分开记
     */
    private final AtomicBoolean allPassedFlag = new AtomicBoolean(true);
    /**
     * 带 runId 后缀的 pipeline 名（step1 fields.name 与 build 共用）
     */
    private String runScopedPipeline;

    public CaseRunner(PlaywrightManager pm, RunEventWriter eventWriter, Path screenshotDir,
                      Path caseFile, boolean dryRun, boolean resetTarget, String runId) {
        this.pm = pm;
        this.eventWriter = eventWriter;
        this.screenshotDir = screenshotDir;
        this.caseFile = caseFile;
        this.dryRun = dryRun;
        this.resetTarget = resetTarget;
        this.runId = runId;
    }

    /**
     * 执行单个 case，返回是否全通过
     */
    public boolean runCase(CaseFile caseFile, int seq) {
        String caseId = caseFile.getId();
        LOG.info("[{}] case start: {}", seq, caseId);
        eventWriter.caseStarted(caseId, caseFile.getTitle());

        // pipeline 名带 runId 后缀防「同名已存在」（计划风险点 10）：
        // step1 fields.name 与 build 步骤的 pipelineName 必须同步改；
        // 实例名称校验不含连字符（截图红字），runId 的 '-' 换成 '_'
        String runScopedPipeline = caseFile.getPipelineName() + "_"
                + (runId == null ? "" : runId.replace('-', '_'));
        this.runScopedPipeline = runScopedPipeline;
        LOG.debug("run-scoped pipeline name: {}", runScopedPipeline);
        JSONObject step1Fields = caseFile.getSteps().getJSONObject(0).getJSONObject(KEY_FIELDS);
        if (step1Fields != null && step1Fields.containsKey(KEY_NAME)) {
            step1Fields.put(KEY_NAME, runScopedPipeline);
        }

        Page page = pm.newPage();
        DataxAddPage dataxAddPage = new DataxAddPage(page, pm);
        boolean allPassed = true;
        allPassedFlag.set(true);

        try {
            for (int i = 0; i < caseFile.getSteps().size(); i++) {
                JSONObject step = caseFile.getSteps().getJSONObject(i);
                String stepName = step.getString(KEY_STEP);
                LOG.info("[{}] {} case {} > step {}", seq, runId, caseId, stepName);
                eventWriter.stepStarted(caseId, stepName);

                try {
                    if (dryRun && (stepName.equals(STEP7) || stepName.equals(STEP_BUILD)
                            || stepName.equals(STEP_INCR) || stepName.equals(STEP_INCR_VERIFY)
                            || stepName.equals(STEP_INCR_TEARDOWN))) {
                        LOG.info("[dry-run] skip step: {}", stepName);
                        continue;
                    }
                    // step3/step5 的 dbName 字段依赖数据源实例存在——执行前自举：
                    // 后端 findExistPlugin 判存在（全等复用），缺失经当前页 creator-router 打开创建模态
                    if (STEP3.equals(stepName) || STEP5.equals(stepName)) {
                        ensureStepDsInstance(step, caseId, page);
                    }
                    execStep(page, dataxAddPage, caseFile, i, step, seq);
                    eventWriter.stepPassed(caseId, stepName);
                    LOG.info("[{}] {} case {} < step {} passed", seq, runId, caseId, stepName);
                    // build 成功后执行 asserts（UI + JDBC 比对）
                    if (stepName.equals(STEP_BUILD)) {
                        runAsserts(caseFile, page);
                    }
                } catch (Exception e) {
                    allPassed = false;
                    LOG.warn("[{}] step {} failed: {}", seq, stepName,
                            StringUtils.defaultString(e.getMessage()).split("\n")[0], e);
                    Optional<Path> shot = pm.takeScreenshot(page, caseId, stepName, seq);
                    String phenomenon = StringUtils.defaultString(e.getMessage())
                            + (e.getCause() != null ? " | cause: " + e.getCause().getMessage() : "");
                    eventWriter.stepFailed(caseId, stepName, "exec", phenomenon,
                            shot.map(p -> p.getFileName().toString()).orElse(null));
                    // steps 严格顺序依赖（step5 失败后 step7/build 必然失败）——失败即中断本 case，
                    // 避免下游连锁超时噪音；「跑完所有 Case」的 Case 级不中断约定不受影响
                    break;
                }
            }
        } finally {
            eventWriter.caseFinished(caseId, allPassed && allPassedFlag.get());
            LOG.info("[{}] case {} finished: {}", seq, caseId,
                    (allPassed && allPassedFlag.get()) ? "PASSED" : "FAILED");
            try {
                page.close();
            } catch (Exception ignore) {

            }
        }
        return allPassed;
    }

    private void execStep(Page page, DataxAddPage dataxAddPage, CaseFile caseFile,
                          int stepIndex, JSONObject step, int seq) throws Exception {
        String stepName = step.getString(KEY_STEP);

        switch (stepName) {
            case STEP_PRECONDITIONS: {
                execPreconditions(step);
                break;
            }
            case STEP1: {
                dataxAddPage.open();
                // 竞态探测：服务端校验失败红字秒级识别，可修复字段（FieldRepairAgent）重填重试
                fillThenNext(dataxAddPage, caseFile.getId(), stepIndex, stepName,
                        step.getJSONObject(KEY_FIELDS), null,
                        DataxAddPage.SEL_DATASOURCE_CARD, STEP_SWITCH_TIMEOUT_MS);
                pm.settle(page);
                break;
            }
            case STEP2: {
                JSONObject reader = step.getJSONObject(KEY_READER);
                JSONObject writer = step.getJSONObject(KEY_WRITER);
                // reader 卡片（index 0）、writer 卡片（index 1）各选一次类型
                selectDataSourceZone(dataxAddPage, reader, 0);
                selectDataSourceZone(dataxAddPage, writer, 1);
                dataxAddPage.clickNext();
                dataxAddPage.waitAttach(DataxAddPage.SEL_PLUGINS_FORM, STEP_SWITCH_TIMEOUT_MS);
                // step3 标志：Reader 插件链接
                dataxAddPage.pluginLink("Reader").first().waitFor(
                        new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED)
                                .setTimeout(STEP_SWITCH_TIMEOUT_MS));
                break;
            }
            case STEP3: {
                JSONObject plugin = step.getJSONObject(KEY_PLUGIN);
                fillThenNext(dataxAddPage, caseFile.getId(), stepIndex, stepName,
                        plugin.getJSONObject(KEY_FIELDS), plugin.getString(KEY_IMPL),
                        DataxAddPage.SEL_TRANSFER_LIST, STEP_SWITCH_TIMEOUT_MS);
                pm.settle(page);
                break;
            }
            case STEP4: {
                // 选表：搜索过滤→勾选→移右侧→逐表打开抽屉→填 pk→保存&关闭
                JSONArray tables = step.getJSONArray(KEY_TABLES);
                JSONObject transformerDecl = step.getJSONObject(KEY_TRANSFORMER);
                boolean skipTransformer = transformerDecl == null
                        || transformerDecl.getBooleanValue(KEY_SKIP);
                for (int i = 0; i < tables.size(); i++) {
                    JSONObject t = tables.getJSONObject(i);
                    String tableName = t.getString(KEY_TABLE);
                    LOG.debug("step4 table mapping: {}", tableName);
                    dataxAddPage.transferSelectAndMove(tableName);
                    dataxAddPage.openTableSettingDrawer(tableName);
                    JSONArray pk = t.getJSONArray(KEY_PK);
                    String pkStr = (pk == null || pk.isEmpty()) ? "id" : StringUtils.join(pk, ",");
                    if (skipTransformer || i < tables.size() - 1) {
                        // 跳过 transformer 或非末表：base 页「保存&关闭」直接收尾
                        dataxAddPage.closeDrawerWithSave(pkStr);
                    } else {
                        // 末表且配置了 transformer：base 页「下一步」进 transformer 配置页
                        Locator drawer = dataxAddPage.openDrawerBaseNext(pkStr);
                        TransformerDrawerPage transformerPage =
                                new TransformerDrawerPage(page, pm);
                        transformerPage.configTransformer(drawer, transformerDecl);
                    }
                }
                dataxAddPage.clickNext();
                // 等待 step5 标志：Writer 插件链接
                dataxAddPage.pluginLink("Writer").first().waitFor(
                        new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED)
                                .setTimeout(STEP_SWITCH_TIMEOUT_MS));
                pm.settle(page);
                break;
            }
            case STEP5: {
                JSONObject plugin = step.getJSONObject(KEY_PLUGIN);
                fillThenNext(dataxAddPage, caseFile.getId(), stepIndex, stepName,
                        plugin.getJSONObject(KEY_FIELDS), plugin.getString(KEY_IMPL),
                        SEL_STEP7_CREATE_BTN, STEP_SWITCH_TIMEOUT_MS);
                break;
            }
            case STEP7: {
                dataxAddPage.confirmCreate();
                // 等待创建成功提示/跳转
                pm.settle(page);
                break;
            }
            case STEP_INCR: {
                ensureIncrChannel(dataxAddPage, caseFile, step, page);
                break;
            }
            case STEP_INCR_VERIFY: {
                verifyIncrSync(dataxAddPage, caseFile, step);
                break;
            }
            case STEP_INCR_TEARDOWN: {
                deleteIncrInstance(dataxAddPage, caseFile, page);
                break;
            }
            case STEP_BUILD: {
                // 清场：TRUNCATE asserts 目标表（writeMode=Insert 等非幂等模式下，
                // 目标表残留历史数据会导致主键冲突 → DataX 脏数据超限 → build 失败）
                resetAssertTargets(caseFile);
                BuildHistoryPage buildPage = new BuildHistoryPage(page, pm);
                String taskId = buildPage.triggerFullBuild(this.runScopedPipeline);
                JSONObject meta = caseFile.getRaw().getJSONObject(KEY_META);
                meta.put("taskId", taskId);
                long timeoutMs = step.containsKey(KEY_TIMEOUT_MS)
                        ? step.getLongValue(KEY_TIMEOUT_MS) : DEFAULT_BUILD_TIMEOUT_MS;
                String state = buildPage.waitBuildResult(this.runScopedPipeline, taskId, timeoutMs);
                if (!BuildHistoryPage.BUILD_STATE_SUCCESS.equals(state)) {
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
    private void fillFields(Page page, JSONObject fields) {
        for (String key : fields.keySet()) {
            Object val = fields.get(key);
            try {
                fillOne(fillerOf(page), key, val);
            } catch (Exception e) {
                throw new RuntimeException("fill field [" + key + "] fail: " + e.getMessage(), e);
            }
        }
    }

    /**
     * 填表 → 点下一步 → 竞态探测（新步骤标志元素 vs 服务端校验红字）。
     * 红字出现：逐字段记 stepRepairAttempted 事件；可修复（LLM 可用且给出修正值）→
     * 用修正值覆盖 fields 后重填重试；不可修复 → 立即抛错（phenomenon = 红字原文拼接），
     * 不再傻等 60s 超时。
     * <p>修复后的字段在 probe 成功切步时沉淀回 case.json（{@link #persistRepairs}），
     * 下次运行不再触发同类校验错误。
     *
     * @param caseId          当前 case id（事件记录用）
     * @param stepIndex       当前 step 在 case.json steps[] 的下标（回写定位用）
     * @param pluginImpl      step3/step5 插件 impl（用于定位 full schema 字段约束），step1 传 null
     * @param successSelector 新步骤标志元素（与原 waitAttach 目标一致）
     */
    private void fillThenNext(DataxAddPage dataxAddPage, String caseId, int stepIndex, String stepName,
                              JSONObject fields, String pluginImpl,
                              String successSelector, long timeoutMs) throws Exception {
        if (fields == null) {
            throw new IllegalStateException("case.json " + stepName + ".fields missing"
                    + " (run CaseGenMain to regenerate, or fix the case declaration)");
        }
        Page page = dataxAddPage.getPage();
        List<DataxAddPage.FieldError> previousErrors = null;
        // 本次 fillThenNext 中实际应用的修复（fieldKey -> 新值），probe 成功切步时才沉淀回 case.json
        Map<String, String> appliedRepairs = new LinkedHashMap<>();
        for (int attempt = 1; attempt <= FieldRepairAgent.MAX_REPAIR_ATTEMPTS; attempt++) {
            LOG.debug("{}: fill fields {} (attempt {})", stepName, fields.keySet(), attempt);
            fillFields(page, fields);
            List<DataxAddPage.FieldError> errors =
                    dataxAddPage.clickNextProbe(successSelector, previousErrors, timeoutMs);
            if (errors.isEmpty()) {
                if (!appliedRepairs.isEmpty()) {
                    persistRepairs(caseId, stepIndex, stepName, appliedRepairs);
                }
                return; // 成功切步
            }
            previousErrors = errors;
            // 收集了红字：逐字段记事件 + 尝试修复
            String phenomenon = errors.stream()
                    .map(e -> e.fieldKey + ": " + e.message)
                    .collect(java.util.stream.Collectors.joining(" | "));
            boolean repaired = false;
            for (DataxAddPage.FieldError err : errors) {
                Optional<String> newVal = Optional.empty();
                if (repairAgent.available()) {
                    newVal = repairAgent.repairField(err.fieldKey, err.message,
                            err.currentValue, FieldRepairAgent.fieldSchemaOf(pluginImpl, err.fieldKey));
                }
                eventWriter.stepRepairAttempted(caseId, stepName, err.fieldKey, err.message,
                        err.currentValue, newVal.orElse(null), attempt);
                if (newVal.isPresent() && fields.containsKey(err.fieldKey)) {
                    fields.put(err.fieldKey, newVal.get());
                    appliedRepairs.put(err.fieldKey, newVal.get());
                    repaired = true;
                    // step1 的 name 被 repair 改写 → 同步刷新 runScopedPipeline，
                    // 否则后续 build/incr 步骤仍用超长旧名（旧管道不存在 → build 必失败）
                    if (STEP1.equals(stepName) && CaseRunner.KEY_NAME.equals(err.fieldKey)) {
                        this.runScopedPipeline = newVal.get();
                        LOG.info("runScopedPipeline refreshed by repair: {}", newVal.get());
                    }
                }
            }
            if (!repaired) {
                throw new IllegalStateException("form validation rejected: " + phenomenon);
            }
            LOG.info("{}: retry with repaired fields (attempt {})", stepName, attempt);
        }
        throw new IllegalStateException("form validation still rejected after "
                + FieldRepairAgent.MAX_REPAIR_ATTEMPTS + " repair attempts");
    }

    /**
     * 修复验证通过（probe 成功切步）后，把修正值沉淀回 case.json——下次运行直接用正确值，
     * 不再触发同类校验错误。回写目标按「字段是否被 runner 运行期改写」分流：
     * <ul>
     *   <li>step1.fields.name：运行期被 {@code meta.pipelineName + _<runId>} 覆盖（runCase 开头），
     *       改写 fields.name 无济于事——回写源头 {@code meta.pipelineName}（剥掉时间戳后缀的基名），
     *       运行期唯一性后缀机制保持不变；</li>
     *   <li>其余字段：回写 {@code steps[stepIndex].fields.<key>}（step1 其他字段）
     *       或 {@code steps[stepIndex].plugin.fields.<key>}（step3/step5）。</li>
     * </ul>
     * 回写失败只 WARN 不抛——本次 run 已通过，下次运行自然再触发修复（幂等）。
     */
    private void persistRepairs(String caseId, int stepIndex, String stepName, Map<String, String> repairs) {
        try {
            JSONObject root = (JSONObject) JSON.parseObject(
                    FileUtils.readFileToString(caseFile.toFile(), StandardCharsets.UTF_8),
                    Feature.OrderedField);
            boolean dirty = false;
            // step1.fields.name 是否为运行期改写字段：判定用 stepIndex==0 + key==name（引用常量）
            boolean step1NameField = stepIndex == 0 && stepName.equals(STEP1);
            for (Map.Entry<String, String> e : repairs.entrySet()) {
                String fieldKey = e.getKey();
                String newValue = e.getValue();
                if (step1NameField && KEY_NAME.equals(fieldKey)) {
                    // 回写 meta.pipelineName：剥运行期后缀（_<runId.replace('-','_')>）
                    String runSuffix = "_" + (runId == null ? "" : runId.replace('-', '_'));
                    String baseName = newValue.endsWith(runSuffix)
                            ? newValue.substring(0, newValue.length() - runSuffix.length())
                            : newValue;
                    JSONObject meta = root.getJSONObject(KEY_META);
                    String old = meta.getString(KEY_PIPELINE_NAME);
                    if (Objects.equals(old, baseName)) {
                        continue; // 幂等：值无变化不写盘
                    }
                    meta.put(KEY_PIPELINE_NAME, baseName);
                    dirty = true;
                    eventWriter.caseUpdated(caseId, stepName, fieldKey,
                            TARGET_META_PIPELINE_NAME, baseName);
                    LOG.info("repair persisted: {}.meta.pipelineName = {} (was {})", caseId, baseName, old);
                } else {
                    // 其余字段回写 steps[stepIndex] 的 fields（step3/5 在 plugin.fields 下）
                    JSONObject step = root.getJSONArray(KEY_STEPS).getJSONObject(stepIndex);
                    JSONObject target = step.getJSONObject(KEY_FIELDS);
                    if (target == null || !target.containsKey(fieldKey)) {
                        target = step.getJSONObject(KEY_PLUGIN).getJSONObject(KEY_FIELDS);
                    }
                    if (target == null || !target.containsKey(fieldKey)) {
                        LOG.warn("repair persist skipped: {}.{}[{}] not found in case.json",
                                caseId, stepName, fieldKey);
                        continue;
                    }
                    String old = target.getString(fieldKey);
                    if (Objects.equals(old, newValue)) {
                        continue;
                    }
                    target.put(fieldKey, newValue);
                    dirty = true;
                    eventWriter.caseUpdated(caseId, stepName, fieldKey, TARGET_STEPS_FIELDS, newValue);
                    LOG.info("repair persisted: {}.{}.{} = {} (was {})", caseId, stepName, fieldKey, newValue, old);
                }
            }
            if (!dirty) {
                return;
            }
            // 原子落盘：tmp + ATOMIC_MOVE（约定：case.json 是唯一事实源，避免半写状态）
            Path tmp = caseFile.resolveSibling(caseFile.getFileName() + ".tmp");
            FileUtils.writeStringToFile(tmp.toFile(),
                    JsonUtil.toString(root, true), StandardCharsets.UTF_8);
            Files.move(tmp, caseFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            LOG.warn("repair persist fail (next run will re-trigger repair, idempotent): {}",
                    e.getMessage().split("\n")[0]);
        }
    }

    private FormFiller fillerOf(Page page) {
        return new FormFiller(page, pm);
    }

    /**
     * 委托 FormFiller.fillOne（按值类型+控件形态分派的公共引擎，与 DsManagerPage 共用）
     */
    private void fillOne(FormFiller filler, String key, Object val) {
        filler.fillOne(val, key, null);
    }

    private void execPreconditions(JSONObject step) {
        // Phase 1：前置 SQL 由人工/外部脚本执行（README 说明），runner 内不直连源库写数据
        String ddlFile = step.getString("ddlFile");
        String insertFile = step.getString("insertFile");
        LOG.info("[preconditions] execute manually or via external script: {}, {}", ddlFile, insertFile);
    }

    // ---------- 增量同步（flink cdc：创建/部署/DML 触发/比对/删除） ----------

    /**
     * incr step：创建并部署增量通道（向导 3 步 + RUNNING）。
     * rerun 幂等：已有增量实例先删除（teardown-first）再创建。
     */
    private void ensureIncrChannel(DataxAddPage dataxAddPage, CaseFile caseFile,
                                   JSONObject step, Page page) throws Exception {
        String caseId = caseFile.getId();
        String pipeline = this.runScopedPipeline;
        com.qlangtech.tis.e2e.page.IncrBuildPage incrPage =
                new com.qlangtech.tis.e2e.page.IncrBuildPage(page, pm);
        incrPage.open(pipeline);
        if (incrPage.hasIncrChannel()) {
            LOG.info("[{}] incr channel exists -> teardown first (rerun idempotent)", caseId);
            incrPage.deleteIncrInstance();
            incrPage.open(pipeline);
        }
        incrPage.createIncrChannel(pipeline, step);
    }

    /**
     * incrVerify step：源端执行 changeFile DML（UPDATE/INSERT/DELETE）触发 binlog 增量，
     * 轮询 jdbc 比对直到目标端一致或超时。
     * 边界说明：runner 直连源库执行 DML 是需求第 7 条的必然要求（preconditions 仍人工）。
     */
    private void verifyIncrSync(DataxAddPage dataxAddPage, CaseFile caseFile,
                                JSONObject step) throws Exception {
        String caseId = caseFile.getId();
        String changeFile = step.getString(KEY_CHANGE_FILE);
        long pollTimeoutMs = step.containsKey(KEY_POLL_TIMEOUT_MS)
                ? step.getLongValue(KEY_POLL_TIMEOUT_MS) : DFT_INCR_POLL_TIMEOUT_MS;
        Path changePath = RootPaths.resolve(changeFile);
        if (!Files.exists(changePath)) {
            throw new IllegalStateException("changeFile not found: " + changePath);
        }
        String[] statements = FileUtils.readFileToString(changePath.toFile(), StandardCharsets.UTF_8)
                .split(";");
        JSONObject verify = caseFile.getVerify();
        if (verify == null) {
            throw new IllegalStateException("incrVerify requires meta.verify (source jdbc endpoint)");
        }
        JdbcComparator comparator = newComparator(verify, caseFile);
        // 源端执行 DML（UPDATE/INSERT/DELETE）
        String sourceTable = null;
        JSONArray asserts = caseFile.getAsserts();
        for (int i = 0; i < asserts.size(); i++) {
            JSONObject a = asserts.getJSONObject(i);
            if ("jdbc".equals(a.getString(KEY_TYPE))) {
                sourceTable = a.getString("sourceTable");
                break;
            }
        }
        executeSourceDml(caseFile, sourceDb(verify), statements, caseId);

        // 轮询比对直到目标端一致（flink cdc 消费 binlog 有延迟）
        String targetTable = null;
        for (int i = 0; i < asserts.size(); i++) {
            JSONObject a = asserts.getJSONObject(i);
            if ("jdbc".equals(a.getString(KEY_TYPE))) {
                targetTable = a.getString("targetTable");
                break;
            }
        }
        long deadline = System.currentTimeMillis() + pollTimeoutMs;
        JdbcComparator.CompareResult last = null;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(INCR_POLL_INTERVAL_MS);
            last = comparator.compare(sourceDb(verify), sourceTable,
                    targetDb(verify), targetTable, "id", false);
            LOG.info("[{}] incr poll compare: passed={}, diffRows={}",
                    caseId, last.passed, last.diffRows);
            if (last.passed) {
                eventWriter.assertJdbc(caseId, sourceTable, targetTable,
                        (JSONObject) JSON.toJSON(last.toJson()));
                LOG.info("[{}] incr sync verified (all DML effects reached target)", caseId);
                return;
            }
        }
        if (last != null) {
            eventWriter.assertJdbc(caseId, sourceTable, targetTable,
                    (JSONObject) JSON.toJSON(last.toJson()));
        }
        throw new IllegalStateException("incr verify poll timeout (" + pollTimeoutMs
                + "ms) — target did not converge to source: "
                + (last != null ? "diffRows=" + last.diffRows + " samples=" + last.diffSamples : "no result"));
    }

    /** 源端逐条执行 DML（changeFile 语句按分号切分） */
    private void executeSourceDml(CaseFile caseFile, String sourceDb, String[] statements, String caseId) throws Exception {
        JSONObject verify = caseFile.getVerify();
        JSONObject src = verify.getJSONObject("source");
        String pwd = resolvePassword(src.getString("passwordRef"));
        try (java.sql.Connection conn = java.sql.DriverManager.getConnection(
                String.format(JdbcComparator.MYSQL_URL_FMT, src.getString("host"),
                        src.getIntValue("port"), sourceDb),
                src.getString("user"), pwd)) {
            conn.setAutoCommit(true);
            int executed = 0;
            for (String stmt : statements) {
                String sql = stmt.trim();
                if (sql.isEmpty() || sql.startsWith("--") || sql.startsWith("#")) {
                    continue;
                }
                // 去掉语句内的注释行
                StringBuilder clean = new StringBuilder();
                for (String line : sql.split("\n")) {
                    String t = line.trim();
                    if (!t.startsWith("--") && !t.startsWith("#")) {
                        clean.append(line).append("\n");
                    }
                }
                sql = clean.toString().trim();
                if (sql.isEmpty()) {
                    continue;
                }
                try (java.sql.Statement st = conn.createStatement()) {
                    st.executeUpdate(sql);
                    executed++;
                }
                LOG.debug("[{}] source dml executed: {}", caseId,
                        StringUtils.abbreviate(sql, 80));
            }
            LOG.info("[{}] source DML executed: {} statement(s)", caseId, executed);
        }
    }

    /** incrTeardown step：删除增量实例，释放 flink slot（需求文档 27 节要求） */
    private void deleteIncrInstance(DataxAddPage dataxAddPage, CaseFile caseFile, Page page) {
        String pipeline = this.runScopedPipeline;
        com.qlangtech.tis.e2e.page.IncrBuildPage incrPage =
                new com.qlangtech.tis.e2e.page.IncrBuildPage(page, pm);
        incrPage.open(pipeline);
        if (!incrPage.hasIncrChannel()) {
            LOG.info("[{}] no incr channel to delete, skip teardown", caseFile.getId());
            return;
        }
        incrPage.deleteIncrInstance();
    }

    // ---------- ds 实例自举（后端判存在 + UI 创建，release 包冷启动可用） ----------

    /**
     * step3/step5 的 dbName 引用实例自举（执行该 step 前、当前页为 dataxadd 对应步骤：
     * 后端 findExistPlugin 全等判定存在性；缺失经当前页 dbName 字段的 creator-router
     * 打开创建模态——不跳 /offline/ds 页面；无 creator-router 时 bootstrap 内部回退）。
     */
    private void ensureStepDsInstance(JSONObject step, String caseId, Page page) {
        JSONObject plugin = step.getJSONObject(KEY_PLUGIN);
        JSONObject fields = plugin != null ? plugin.getJSONObject(KEY_FIELDS) : null;
        String dbName = fields != null ? fields.getString(KEY_DB_NAME) : null;
        if (dbName == null) {
            return;
        }
        LOG.info("[{}] ensure ds instance for {}: {}", caseId, step.getString(KEY_STEP), dbName);
        DsInstanceBootstrapper bootstrapper = new DsInstanceBootstrapper(pm, eventWriter,
                RootPaths.resolve(BOOTSTRAP_ENDPOINTS_PATH), RootPaths.resolve(SCHEMA_DIR));
        bootstrapper.ensure(caseId, KEY_DB_NAME, Collections.singleton(dbName), page);
    }

    private void selectDataSourceZone(DataxAddPage dataxAddPage, JSONObject dsSpec, int cardIndex) {
        // step2 只选类型（卡片 label），实例选择在 step3/step5 的 dbName 字段。
        // v2 case：label 由 CaseGen 从 endpoints.json 下发（与 step2 卡片展示名同源）；
        // v1 旧 case 缺 label 时按 impl 简名回退（保留 MySQLV5/V8 -> "MySQL" 兼容映射）。
        String label = dsSpec.getString(KEY_LABEL);
        if (label == null) {
            String impl = dsSpec.getString(KEY_IMPL);
            String simpleName = impl.substring(impl.lastIndexOf('.') + 1);
            label = simpleName.startsWith("MySQLV5") || simpleName.startsWith("MySQLV8")
                    ? "MySQL" : simpleName;
            LOG.warn("case.json step2 missing label (v1 legacy) -> fallback: {}", label);
        }
        dataxAddPage.selectDataSourceType(cardIndex, label);
    }

    /**
     * /**
     * build 前清场：TRUNCATE asserts[].targetTable（严格白名单，仅 jdbc 断言声明的目标表）。
     * 通用机制——writeMode=Insert 等非幂等模式下目标表残留历史数据会主键冲突
     * （DataX Framework-14 脏数据超限），清场后每次 run 从干净状态开始，比对语义也更干净。
     * verify 缺失（v1 legacy）或 strategy=none 时无可信目标端点，跳过并 WARN/INFO。
     * TRUNCATE 失败 fail-loud：清不了场后续 build 必然主键冲突，早失败带明确原因。
     */
    private void resetAssertTargets(CaseFile caseFile) throws Exception {
        String caseId = caseFile.getId();
        if (!resetTarget) {
            LOG.info("[{}] target reset disabled (--no-reset-target), skip", caseId);
            return;
        }
        JSONObject verify = caseFile.getVerify();
        if (verify == null) {
            LOG.warn("[{}] meta.verify missing (v1 legacy) -> no trusted target endpoint, skip target reset", caseId);
            return;
        }
        if ("none".equals(verify.getString(KEY_STRATEGY))) {
            LOG.info("[{}] verify strategy=none, skip target reset", caseId);
            return;
        }
        JSONArray asserts = caseFile.getAsserts();
        if (asserts == null) {
            return;
        }
        // 严格白名单：仅 jdbc 断言声明的 targetTable（去重保序）
        Set<String> tables = new LinkedHashSet<>();
        for (int i = 0; i < asserts.size(); i++) {
            JSONObject a = asserts.getJSONObject(i);
            if ("jdbc".equals(a.getString(KEY_TYPE)) && a.getString(KEY_TARGET_TABLE) != null) {
                tables.add(a.getString(KEY_TARGET_TABLE));
            }
        }
        if (tables.isEmpty()) {
            return;
        }
        LOG.info("[{}] target reset: TRUNCATE {} on {}:{}",
                caseId, tables, verify.getJSONObject("target").getString("host"),
                verify.getJSONObject("target").getString("db"));
        newComparator(verify, caseFile).resetTables(new ArrayList<>(tables));
        eventWriter.targetReset(caseId, new ArrayList<>(tables));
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
            String type = a.getString(KEY_TYPE);
            try {
                if ("ui".equals(type)) {
                    // build 步骤已等过「成功」状态，这里复用 waitBuildResult 的最终态
                    // （waitBuildResult 返回值已校验；此断言冗余兜底，若 build 失败根本走不到这）
                    eventWriter.assertUi(caseId, a.getString("expect"), true,
                            BuildHistoryPage.BUILD_STATE_SUCCESS);
                } else if ("jdbc".equals(type)) {
                    String sourceTable = a.getString("sourceTable");
                    String targetTable = a.getString("targetTable");
                    String orderBy = a.getString("orderBy");
                    // writer 追加模式下目标表会累积历史构建批次，默认去重比对
                    boolean dedup = a.getBooleanValue("dedupTargetRows");
                    // transformer 虚拟列断言（equalsSourceCol / equalsValue 两种形态）
                    List<JdbcComparator.VirtualAssert> virtualAsserts = parseVirtualAsserts(a);
                    JSONObject verify = caseFile.getVerify();
                    if (verify != null && "none".equals(verify.getString(KEY_STRATEGY))) {
                        eventWriter.assertUi(caseId, "jdbc", false,
                                "target endType verify strategy=none, jdbc assert skipped");
                        continue;
                    }
                    JdbcComparator.CompareResult cr = newComparator(verify, caseFile).compare(
                            sourceDb(verify), sourceTable, targetDb(verify), targetTable, orderBy, dedup,
                            virtualAsserts);
                    LOG.info("[{}] jdbc compare: sourceTable={}, targetTable={}, passed={}",
                            caseId, sourceTable, targetTable, cr.passed);
                    eventWriter.assertJdbc(caseId, sourceTable, targetTable,
                            (JSONObject) JSON.toJSON(cr.toJson()));
                    if (!cr.passed) {
                        allPassedFlag.set(false);
                    }
                }
            } catch (Exception e) {
                allPassedFlag.set(false);
                LOG.warn("[{}] assert {} failed: {}", caseId, type,
                        StringUtils.defaultString(e.getMessage()).split("\n")[0]);
                eventWriter.assertUi(caseId, type, false, e.getMessage());
            }
        }
    }

    // ---------- JDBC 对比端点：三轨解析（实例模式 / 显式覆盖 / v1 legacy） ----------

    /** 解析 asserts[].jdbc.virtualColumnAsserts → VirtualAssert 列表（两种形态：equalsSourceCol / equals） */
    private List<JdbcComparator.VirtualAssert> parseVirtualAsserts(JSONObject jdbcAssert) {
        JSONArray vasserts = jdbcAssert.getJSONArray("virtualColumnAsserts");
        if (vasserts == null || vasserts.isEmpty()) {
            return null;
        }
        List<JdbcComparator.VirtualAssert> result = new ArrayList<>();
        for (int i = 0; i < vasserts.size(); i++) {
            JSONObject va = vasserts.getJSONObject(i);
            String targetCol = va.getString("targetCol");
            String sourceCol = va.getString("sourceCol");
            String expect = va.getString("expect");
            if (sourceCol != null) {
                result.add(JdbcComparator.VirtualAssert.equalsSourceCol(targetCol, sourceCol));
            } else if (expect != null) {
                result.add(JdbcComparator.VirtualAssert.equalsValue(targetCol, expect));
            } else {
                throw new IllegalStateException("virtualColumnAsserts[" + i + "] requires sourceCol or expect");
            }
        }
        return result;
    }


    /**
     * 端点解析优先级：
     * <ol>
     *   <li><b>显式覆盖</b>：meta.verify.side 声明了 host/port/user → 直接使用（兼容旧 case）；</li>
     *   <li><b>实例模式（默认）</b>：side 无 host → 从 case steps 的 dbName 引用解析
     *       DataSourceFactory 实例（连接信息含方言 jdbcUrl 全部取自实例）——此时实例必已由
     *       UI 自举创建（runCase 前置），首次触发惰性 bootstrap TIS 运行时；</li>
     *   <li>verify 整体缺失 → v1 legacy 固定环境。</li>
     * </ol>
     */
    private JdbcComparator newComparator(JSONObject verify, CaseFile caseFile) {
        if (verify == null) {
            LOG.warn("case.json missing meta.verify (v1 legacy) -> fixed env {}, pwd from endpoints.json",
                    LEGACY_DB_HOST);
            return new JdbcComparator(LEGACY_DB_HOST, LEGACY_DB_PORT, LEGACY_DB_USER,
                    resolvePassword(endpointsPasswordRef()));
        }
        JSONObject src = verify.getJSONObject("source");
        JSONObject dst = verify.getJSONObject("target");
        if (src.getString("host") == null || dst.getString("host") == null) {
            // 实例模式：凭据/连接全部来自 TIS ds 实例（UI 自举已保证存在）
            com.qlangtech.tis.e2e.schema.TisRuntimeBootstrap.bootstrap();
            JdbcComparator.JdbcEndpoint srcEp = endpointFromInstance(caseFile, STEP3);
            JdbcComparator.JdbcEndpoint dstEp = endpointFromInstance(caseFile, STEP5);
            LOG.info("verify endpoints resolved from ds instances: source={} ({}) target={} ({})",
                    srcEp.db, srcEp.host, dstEp.db, dstEp.host);
            return new JdbcComparator(srcEp, dstEp);
        }
        return new JdbcComparator(endpointOf(src), endpointOf(dst));
    }

    /**
     * 从 case 指定 step 的 dbName 引用解析数据源实例端点（实例必已自举存在）
     */
    private JdbcComparator.JdbcEndpoint endpointFromInstance(CaseFile caseFile, String stepName) {
        String dbName = dbNameOf(caseFile, stepName);
        if (dbName == null) {
            throw new IllegalStateException("verify instance mode requires " + stepName
                    + ".plugin.fields.dbName in case.json");
        }
        com.qlangtech.tis.plugin.ds.DataSourceFactory ds =
                com.qlangtech.tis.plugin.ds.DataSourceFactory.load(dbName);
        return JdbcComparator.JdbcEndpoint.fromDataSourceFactory(ds);
    }

    /**
     * 定位 case.json 中指定 step 的 plugin.fields.dbName
     */
    private String dbNameOf(CaseFile caseFile, String stepName) {
        JSONArray steps = caseFile.getSteps();
        for (int i = 0; i < steps.size(); i++) {
            JSONObject step = steps.getJSONObject(i);
            if (stepName.equals(step.getString(KEY_STEP))) {
                JSONObject fields = step.getJSONObject(KEY_PLUGIN).getJSONObject(KEY_FIELDS);
                return fields != null ? fields.getString(KEY_DB_NAME) : null;
            }
        }
        return null;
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

    /**
     * passwordRef 双语义解析（2026-12-17 约定 7 修订：测试仓凭据内联，用户决策）：
     * <ol>
     *   <li>同名环境变量存在且非空 → 用环境变量值（显式覆盖优先，历史用法兼容）；</li>
     *   <li>否则 → passwordRef 值本身即字面量密码（内联，随仓库提交）。</li>
     * </ol>
     */
    private String resolvePassword(String passwordRef) {
        String ref = passwordRef != null ? passwordRef : casePasswordRef();
        String envPwd = System.getenv(ref);
        if (envPwd != null && !envPwd.isEmpty()) {
            return envPwd;
        }
        return ref;
    }

    /** 从 endpoints.json 的 mysql 端点 verify 声明读取 passwordRef 值（legacy 路径凭据来源） */
    private String endpointsPasswordRef() {
        try {
            com.alibaba.fastjson.JSONArray endpoints = JSON.parseArray(FileUtils.readFileToString(
                    RootPaths.resolve(BOOTSTRAP_ENDPOINTS_PATH).toFile(), StandardCharsets.UTF_8));
            for (int i = 0; i < endpoints.size(); i++) {
                JSONObject ep = endpoints.getJSONObject(i);
                if (ENDTYPE_MYSQL.equals(ep.getString(KEY_ENDTYPE))) {
                    return ep.getJSONObject(KEY_VERIFY).getString("passwordRef");
                }
            }
        } catch (Exception e) {
            LOG.warn("load endpoints.json for legacy password fail: {}", e.getMessage());
        }
        return ENV_MYSQL_PWD;
    }

    private String casePasswordRef() {
        // 兜底：caseFile 顶层 passwordRef（runCase 场景下 meta 已带）
        return ENV_MYSQL_PWD;
    }
}
