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
package com.qlangtech.tis.e2e;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 工程根目录定位：统一 matrix/ schema/ cases/ results/ 等相对路径的读写基准。
 *
 * <p>入口可能是工程根（README 的 java 命令）也可能是模块目录 tis-e2e-test-executor/
 * （exec:java 的工作目录），用「含 pom.xml 且含 tis-e2e-test-executor 子目录」识别工程根；
 * 可用环境变量 {@code E2E_ROOT} 强制指定。
 */
public class RootPaths {

    private static Path root;

    public static synchronized Path projectRoot() {
        if (root != null) {
            return root;
        }
        String env = System.getenv("E2E_ROOT");
        if (env != null && !env.isEmpty()) {
            root = Paths.get(env);
            return root;
        }
        Path cwd = Paths.get("").toAbsolutePath();
        if (isProjectRoot(cwd)) {
            root = cwd;
        } else if (isProjectRoot(cwd.getParent())) {
            root = cwd.getParent();
        } else {
            root = cwd;
        }
        return root;
    }

    public static Path resolve(String relative) {
        return projectRoot().resolve(relative);
    }

    private static boolean isProjectRoot(Path p) {
        return p != null
                && Files.exists(p.resolve("pom.xml"))
                && Files.isDirectory(p.resolve("tis-e2e-test-executor"));
    }
}
