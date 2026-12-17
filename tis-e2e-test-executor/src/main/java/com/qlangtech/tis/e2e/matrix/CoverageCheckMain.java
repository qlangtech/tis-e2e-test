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
import org.apache.commons.io.FileUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * 覆盖校验入口：全量集合覆盖报告，未覆盖时 exit 1（可直接当 CI 门禁）。
 *
 * <pre>
 * mvn -o -Dmaven.repo.local=$HOME/j2ee_solution/mvn_repository -pl tis-e2e-test-executor \
 *   exec:java -Dexec.mainClass=com.qlangtech.tis.e2e.matrix.CoverageCheckMain \
 *   -Dexec.cleanupDaemonThreads=false
 * </pre>
 *
 * @author e2e
 */
public class CoverageCheckMain {

    public static void main(String[] args) throws Exception {
        JSONObject index = load(RootPaths.resolve("schema/all-endtypes/_index.json"));
        JSONArray pairs = loadArray(RootPaths.resolve("matrix/pairs.json"));

        CoverageChecker.Report report = CoverageChecker.fullCheck(index, pairs);
        // transformer UDF 覆盖统计（初期 WARN 不阻断）
        CoverageChecker.warnUncoveredTransformers(index, RootPaths.resolve("cases"));
        System.out.println(report.render());
        if (!report.fullyCovered()) {
            System.err.println("coverage gate FAILED: "
                    + report.uncoveredSources.size() + " source / "
                    + report.uncoveredTargets.size() + " target end types uncovered");
            System.exit(1);
        }
    }

    private static JSONObject load(Path p) throws IOException {
        if (!java.nio.file.Files.exists(p)) {
            throw new IllegalStateException("not found: " + p + " (run SchemaCollectorMain first)");
        }
        return JSON.parseObject(FileUtils.readFileToString(p.toFile(), StandardCharsets.UTF_8));
    }

    private static JSONArray loadArray(Path p) throws IOException {
        if (!java.nio.file.Files.exists(p)) {
            throw new IllegalStateException("not found: " + p + " (run MatrixGenMain first)");
        }
        return JSON.parseArray(FileUtils.readFileToString(p.toFile(), StandardCharsets.UTF_8));
    }
}
