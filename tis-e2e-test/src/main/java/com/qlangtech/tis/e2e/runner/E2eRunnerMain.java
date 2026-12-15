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
 * M5：E2E Runner 入口（运行期零 LLM，确定性回放预生成 case.json）。
 *
 * <pre>
 * # 跑一条 pair 的全部 case
 * exec:java -Dexec.mainClass=com.qlangtech.tis.e2e.runner.E2eRunnerMain \
 *   -Dexec.cleanupDaemonThreads=false \
 *   -Dexec.args="--base-url=http://localhost:4200 --pair=mysql2mysql --out-root=results"
 * # 跑 cases/ 下全部 pair；--case-root=... 显式路径仍兼容（v1 用法）
 * </pre>
 *
 * @author e2e
 */
public class E2eRunnerMain {

    public static void main(String[] args) throws Exception {
        String baseUrl = PlaywrightManager.DEFAULT_BASE_URL;
        String caseRoot = "cases/mysql2mysql";
        String outRoot = "results";
        boolean headless = false;
        String onlyCase = null;
        boolean dryRun = false;
        String pair = null;
        boolean allPairs = false;

        for (String arg : args) {
            if (arg.startsWith("--base-url=")) {
                baseUrl = arg.substring("--base-url=".length());
            } else if (arg.startsWith("--case-root=")) {
                caseRoot = arg.substring("--case-root=".length());
            } else if (arg.startsWith("--out-root=")) {
                outRoot = arg.substring("--out-root=".length());
            } else if (arg.equals("--headless")) {
                headless = true;
            } else if (arg.startsWith("--case=")) {
                onlyCase = arg.substring("--case=".length());
            } else if (arg.startsWith("--pair=")) {
                // 矩阵驱动：cases/<pairId>/
                pair = arg.substring("--pair=".length());
            } else if (arg.equals("--all")) {
                // 扫 cases/ 下全部含 index.json 的 pair 目录
                allPairs = true;
            } else if (arg.equals("--dry-run")) {
                // dry-run：走到 step7 填表为止，不点最终创建、不触发 build
                dryRun = true;
            }
        }

        String runId = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path runDir = RootPaths.resolve(outRoot).resolve(runId);
        Files.createDirectories(runDir);
        Path screenshots = runDir.resolve("screenshots");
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
                    Path caseFile = indexFile.getParent().resolve(caseId).resolve("case.json");
                    CaseFile cf = CaseFile.parse(FileUtils.readFileToString(caseFile.toFile(), StandardCharsets.UTF_8));

                    boolean ok;
                    try {
                        ok = new CaseRunner(pm, eventWriter, screenshots, indexFile.getParent(), dryRun, runId)
                                .runCase(cf, seq);
                    } catch (Exception e) {
                        // 兜底：runCase 内部已捕获步骤异常，这里防外围炸穿
                        ok = false;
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
            System.out.println("RUN DONE: passed=" + passed + ", failed=" + failed);
            System.out.println("results dir: " + runDir.toAbsolutePath());
        }

        System.exit(0);
    }

    /** pair / all / 显式 case-root 三种语义的 index.json 定位 */
    private static List<Path> resolveIndexFiles(String pair, boolean allPairs, String caseRoot) throws IOException {
        List<Path> result = new ArrayList<>();
        if (pair != null) {
            result.add(resolveExisting(RootPaths.resolve("cases/" + pair + "/index.json")));
            return result;
        }
        if (allPairs) {
            Path casesDir = RootPaths.resolve("cases");
            try (Stream<Path> dirs = Files.list(casesDir)) {
                dirs.filter(Files::isDirectory)
                        .map(d -> d.resolve("index.json"))
                        .filter(Files::exists)
                        .sorted()
                        .forEach(result::add);
            }
            return result;
        }
        // v1 兼容：--case-root 相对 cwd / 工程根都试
        Path p = Paths.get(caseRoot, "index.json");
        if (!Files.exists(p)) {
            p = RootPaths.resolve(caseRoot).resolve("index.json");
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
