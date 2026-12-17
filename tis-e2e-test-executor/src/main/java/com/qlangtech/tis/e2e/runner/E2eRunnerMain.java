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
import com.qlangtech.tis.e2e.RootPaths;
import com.qlangtech.tis.e2e.model.CaseFile;
import com.qlangtech.tis.e2e.page.PlaywrightManager;
import org.apache.commons.io.FileUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * M5：E2E Runner 入口（确定性回放预生成 case.json；表单校验修复路径可选 LLM，见 FieldRepairAgent）。
 *
 * <pre>
 * # 跑一条 pair 的全部 case
 * java -cp "tis-e2e-test-executor/target/classes:$CP" com.qlangtech.tis.e2e.runner.E2eRunnerMain \
 *   --base-url=http://localhost:4200 --pair=mysql2mysql --out-root=results
 * # 跑 cases/ 下全部 pair；--case-root=... 显式路径仍兼容（v1 用法）；--dry-run 到 step7 为止
 * </pre>
 *
 * @author e2e
 */
public class E2eRunnerMain {

    private static final Logger LOG = LoggerFactory.getLogger(E2eRunnerMain.class);

    // ---------- CLI 参数 ----------

    public static final String ARG_BASE_URL = "--base-url=";
    public static final String ARG_CASE_ROOT = "--case-root=";
    public static final String ARG_OUT_ROOT = "--out-root=";
    public static final String ARG_CASE = "--case=";
    public static final String ARG_PAIR = "--pair=";
    public static final String ARG_ALL = "--all";
    public static final String ARG_DRY_RUN = "--dry-run";
    public static final String ARG_HEADLESS = "--headless";
    /** 关闭 build 前目标表清场（默认清场开启） */
    public static final String ARG_NO_RESET_TARGET = "--no-reset-target";

    // ---------- 目录 / 文件名约定（RootPaths 相对路径基准） ----------

    private static final String DIR_RESULTS = "results";
    private static final String DIR_CASES = "cases";
    private static final String DIR_SCREENSHOTS = "screenshots";
    private static final String FILE_INDEX_JSON = "index.json";
    private static final String FILE_CASE_JSON = "case.json";
    /** v1 默认 case 根（--case-root 未指定时） */
    private static final String DEFAULT_CASE_ROOT = DIR_CASES + "/mysql2mysql";
    private static final String RUN_ID_PATTERN = "yyyyMMdd-HHmmss";

    public static void main(String[] args) throws Exception {
        String baseUrl = PlaywrightManager.DEFAULT_BASE_URL;
        String caseRoot = DEFAULT_CASE_ROOT;
        String outRoot = DIR_RESULTS;
        boolean headless = false;
        String onlyCase = null;
        boolean dryRun = false;
        boolean noResetTarget = false;
        String pair = null;
        boolean allPairs = false;

        for (String arg : args) {
            if (arg.startsWith(ARG_BASE_URL)) {
                baseUrl = arg.substring(ARG_BASE_URL.length());
            } else if (arg.startsWith(ARG_CASE_ROOT)) {
                caseRoot = arg.substring(ARG_CASE_ROOT.length());
            } else if (arg.startsWith(ARG_OUT_ROOT)) {
                outRoot = arg.substring(ARG_OUT_ROOT.length());
            } else if (arg.equals(ARG_HEADLESS)) {
                headless = true;
            } else if (arg.startsWith(ARG_CASE)) {
                onlyCase = arg.substring(ARG_CASE.length());
            } else if (arg.startsWith(ARG_PAIR)) {
                // 矩阵驱动：cases/<pairId>/
                pair = arg.substring(ARG_PAIR.length());
            } else if (arg.equals(ARG_ALL)) {
                // 扫 cases/ 下全部含 index.json 的 pair 目录
                allPairs = true;
            } else if (arg.equals(ARG_DRY_RUN)) {
                // dry-run：走到 step7 填表为止，不点最终创建、不触发 build
                dryRun = true;
            } else if (arg.equals(ARG_NO_RESET_TARGET)) {
                // 关闭 build 前目标表 TRUNCATE 清场
                noResetTarget = true;
            }
        }

        String runId = LocalDateTime.now().format(DateTimeFormatter.ofPattern(RUN_ID_PATTERN));
        Path runDir = RootPaths.resolve(outRoot).resolve(runId);
        Files.createDirectories(runDir);
        Path screenshots = runDir.resolve(DIR_SCREENSHOTS);
        Files.createDirectories(screenshots);

        List<Path> indexFiles = resolveIndexFiles(pair, allPairs, caseRoot);
        if (indexFiles.isEmpty()) {
            throw new IllegalStateException("no case index.json found (pair=" + pair
                    + ", all=" + allPairs + ", caseRoot=" + caseRoot + ")");
        }

        try (PlaywrightManager pm = PlaywrightManager.create(baseUrl, headless, screenshots);
             RunEventWriter eventWriter = new RunEventWriter(runDir)) {

            int passed = 0, failed = 0;
            int totalCases = 0;
            for (Path indexFile : indexFiles) {
                totalCases += JSON.parseArray(
                        FileUtils.readFileToString(indexFile.toFile(), StandardCharsets.UTF_8)).size();
            }
            LOG.info("run started: runId={}, totalCases={}, base-url={}, dry-run={}",
                    runId, totalCases, baseUrl, dryRun);
            eventWriter.runStarted(runId, totalCases);

            int seq = 0;
            for (Path indexFile : indexFiles) {
                JSONArray index = JSON.parseArray(
                        FileUtils.readFileToString(indexFile.toFile(), StandardCharsets.UTF_8));
                for (int i = 0; i < index.size(); i++) {
                    String caseId = index.getString(i);
                    if (onlyCase != null && !onlyCase.equals(caseId)) {
                        continue;
                    }
                    seq++;
                    Path caseFile = indexFile.getParent().resolve(caseId).resolve(FILE_CASE_JSON);
                    CaseFile cf = CaseFile.parse(FileUtils.readFileToString(caseFile.toFile(), StandardCharsets.UTF_8));

                    boolean ok;
                    try {
                        ok = new CaseRunner(pm, eventWriter, screenshots, caseFile, dryRun,
                                !noResetTarget, runId).runCase(cf, seq);
                    } catch (Exception e) {
                        // 兜底：runCase 内部已捕获步骤异常，这里防外围炸穿
                        ok = false;
                        LOG.warn("case {} fatal (runner-level): {}", caseId,
                                StringUtils_wrapped(e).split("\n")[0]);
                        eventWriter.stepFailed(cf.getId(), "runner", "fatal",
                                StringUtils_wrapped(e), null);
                    }
                    if (ok) {
                        passed++;
                    } else {
                        failed++;
                    }
                }
            }

            eventWriter.runFinished(runId, passed, failed);
            LOG.info("run finished: runId={}, passed={}, failed={}, results dir={}",
                    runId, passed, failed, runDir.toAbsolutePath());
        }

        System.exit(0);
    }

    /** pair / all / 显式 case-root 三种语义的 index.json 定位 */
    private static List<Path> resolveIndexFiles(String pair, boolean allPairs, String caseRoot) throws IOException {
        List<Path> result = new ArrayList<>();
        if (pair != null) {
            result.add(resolveExisting(RootPaths.resolve(DIR_CASES + "/" + pair + "/" + FILE_INDEX_JSON)));
            return result;
        }
        if (allPairs) {
            Path casesDir = RootPaths.resolve(DIR_CASES);
            try (Stream<Path> dirs = Files.list(casesDir)) {
                dirs.filter(Files::isDirectory)
                        .map(d -> d.resolve(FILE_INDEX_JSON))
                        .filter(Files::exists)
                        .sorted()
                        .forEach(result::add);
            }
            return result;
        }
        // v1 兼容：--case-root 相对 cwd / 工程根都试
        Path p = Paths.get(caseRoot, FILE_INDEX_JSON);
        if (!Files.exists(p)) {
            p = RootPaths.resolve(caseRoot).resolve(FILE_INDEX_JSON);
        }
        result.add(resolveExisting(p));
        return result;
    }

    private static Path resolveExisting(Path p) throws IOException {
        if (!Files.exists(p)) {
            throw new FileNotFoundException(p.toAbsolutePath().toString()
                    + " (先跑 CaseGenMain 生成 case)");
        }
        return p;
    }

    private static String StringUtils_wrapped(Exception e) {
        String msg = e.getMessage();
        return msg != null ? msg : e.getClass().getName();
    }
}
