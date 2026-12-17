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
import com.alibaba.fastjson.JSONObject;
import com.qlangtech.tis.e2e.model.CaseFile;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * M5：事件流写出器。events.jsonl 是可视化 UI 的唯一数据源，
 * 格式冻结（EVENT_FORMAT_VERSION），逐行 append、实时 flush。
 */
public class RunEventWriter implements AutoCloseable {

    // ---------- 事件类型常量（events.jsonl 的 event 字段，格式冻结、只增不改） ----------

    public static final String EV_RUN_STARTED = "runStarted";
    public static final String EV_CASE_STARTED = "caseStarted";
    public static final String EV_STEP_STARTED = "stepStarted";
    public static final String EV_STEP_PASSED = "stepPassed";
    public static final String EV_STEP_FAILED = "stepFailed";
    public static final String EV_CASE_FINISHED = "caseFinished";
    public static final String EV_STEP_REPAIR_ATTEMPTED = "stepRepairAttempted";
    public static final String EV_CASE_UPDATED = "caseUpdated";
    public static final String EV_TARGET_RESET = "targetReset";
    public static final String EV_DS_INSTANCE_ENSURED = "dsInstanceEnsured";
    public static final String EV_ASSERT_RESULT = "assertResult";
    public static final String EV_RUN_FINISHED = "runFinished";

    private final BufferedWriter writer;
    private final Path eventsFile;

    public RunEventWriter(Path runDir) throws IOException {
        Files.createDirectories(runDir);
        this.eventsFile = runDir.resolve("events.jsonl");
        this.writer = Files.newBufferedWriter(eventsFile, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    public Path getEventsFile() {
        return this.eventsFile;
    }

    public synchronized void emit(String eventType, JSONObject payload) {
        JSONObject e = new JSONObject(true);
        e.put("v", CaseFile.EVENT_FORMAT_VERSION);
        e.put("ts", System.currentTimeMillis());
        e.put("event", eventType);
        e.putAll(payload);
        try {
            writer.write(e.toJSONString());
            writer.newLine();
            writer.flush();
        } catch (IOException ex) {
            throw new RuntimeException("write event fail:" + eventType, ex);
        }
    }

    public void runStarted(String runId, int totalCases) {
        JSONObject p = new JSONObject(true);
        p.put("runId", runId);
        p.put("totalCases", totalCases);
        emit(EV_RUN_STARTED, p);
    }

    public void caseStarted(String caseId, String title) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("title", title);
        emit(EV_CASE_STARTED, p);
    }

    public void stepStarted(String caseId, String step) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("step", step);
        emit(EV_STEP_STARTED, p);
    }

    public void stepPassed(String caseId, String step) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("step", step);
        emit(EV_STEP_PASSED, p);
    }

    /** 失败只记现象，不做原因分析 */
    public void stepFailed(String caseId, String step, String phase, String phenomenon, String screenshot) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("step", step);
        p.put("phase", phase);
        p.put("phenomenon", phenomenon);
        if (screenshot != null) {
            p.put("screenshot", screenshot);
        }
        emit(EV_STEP_FAILED, p);
    }

    public void caseFinished(String caseId, boolean success) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("success", success);
        emit(EV_CASE_FINISHED, p);
    }

    /**
     * 运行期字段修复事件：记录事实（字段 key、红字原文、旧值/新值、第几次尝试），
     * 不做原因分析。增量事件类型，不改 EVENT_FORMAT_VERSION（报表 UI 对未知类型容忍）。
     */
    public void stepRepairAttempted(String caseId, String step, String fieldKey,
                                    String errorText, String oldValue, String newValue, int attempt) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("step", step);
        p.put("fieldKey", fieldKey);
        p.put("error", errorText);
        p.put("oldValue", oldValue);
        if (newValue != null) {
            p.put("newValue", newValue);
        }
        p.put("attempt", attempt);
        emit(EV_STEP_REPAIR_ATTEMPTED, p);
    }

    /**
     * LLM 修复验证通过后沉淀回 case.json 的事件：记录事实（回写目标、字段、新值）。
     * target: meta.pipelineName（step1.fields.name 的源头基名）/ steps.fields（其余字段）。
     */
    public void caseUpdated(String caseId, String step, String fieldKey, String target, String newValue) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("step", step);
        p.put("fieldKey", fieldKey);
        p.put("target", target);
        p.put("newValue", newValue);
        emit(EV_CASE_UPDATED, p);
    }

    /** build 前目标表清场事件：记录被 TRUNCATE 的表清单（case.json asserts 白名单） */
    public void targetReset(String caseId, java.util.List<String> tables) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("tables", String.join(",", tables));
        emit(EV_TARGET_RESET, p);
    }

    /** ds 实例自举事件：status = created（本次 UI 创建）/ exists（已存在跳过） */
    public void dsInstanceEnsured(String caseId, String name, String status) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("name", name);
        p.put("status", status);
        emit(EV_DS_INSTANCE_ENSURED, p);
    }

    /** M6：JDBC 比对结果事件（assert 阶段） */
    public void assertJdbc(String caseId, String sourceTable, String targetTable,
                           com.alibaba.fastjson.JSONObject compareJson) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("type", "jdbc");
        p.put("sourceTable", sourceTable);
        p.put("targetTable", targetTable);
        p.putAll(compareJson);
        emit(EV_ASSERT_RESULT, p);
    }

    /** M6：UI 状态断言结果事件 */
    public void assertUi(String caseId, String expect, boolean passed, String actual) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("type", "ui");
        p.put("expect", expect);
        p.put("passed", passed);
        p.put("actual", actual);
        emit(EV_ASSERT_RESULT, p);
    }

    public void runFinished(String runId, int passed, int failed) {
        JSONObject p = new JSONObject(true);
        p.put("runId", runId);
        p.put("passed", passed);
        p.put("failed", failed);
        emit(EV_RUN_FINISHED, p);
    }

    @Override
    public void close() {
        try {
            writer.close();
        } catch (IOException ignore) {

        }
    }
}
