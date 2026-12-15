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
        emit("runStarted", p);
    }

    public void caseStarted(String caseId, String title) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("title", title);
        emit("caseStarted", p);
    }

    public void stepStarted(String caseId, String step) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("step", step);
        emit("stepStarted", p);
    }

    public void stepPassed(String caseId, String step) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("step", step);
        emit("stepPassed", p);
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
        emit("stepFailed", p);
    }

    public void caseFinished(String caseId, boolean success) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("success", success);
        emit("caseFinished", p);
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
        emit("assertResult", p);
    }

    /** M6：UI 状态断言结果事件 */
    public void assertUi(String caseId, String expect, boolean passed, String actual) {
        JSONObject p = new JSONObject(true);
        p.put("caseId", caseId);
        p.put("type", "ui");
        p.put("expect", expect);
        p.put("passed", passed);
        p.put("actual", actual);
        emit("assertResult", p);
    }

    public void runFinished(String runId, int passed, int failed) {
        JSONObject p = new JSONObject(true);
        p.put("runId", runId);
        p.put("passed", passed);
        p.put("failed", failed);
        emit("runFinished", p);
    }

    @Override
    public void close() {
        try {
            writer.close();
        } catch (IOException ignore) {

        }
    }
}
