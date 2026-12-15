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

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.assertions.PlaywrightAssertions;

import java.util.regex.Pattern;

/**
 * M1 冒烟入口：验证本地仓库中的 playwright 1.32.0 能驱动 Chromium 打开 TIS 前端。
 * <pre>
 * mvn -o -Dmaven.repo.local=$HOME/j2ee_solution/mvn_repository -pl tis-e2e-test-executor \
 *   exec:java -Dexec.mainClass=com.qlangtech.tis.e2e.SmokeTestMain \
 *   -Dexec.cleanupDaemonThreads=false \
 *   -Dexec.args="--base-url=http://localhost:4200"
 * </pre>
 *
 * @author e2e
 */
public class SmokeTestMain {

    public static void main(String[] args) {
        String baseUrl = "http://localhost:4200";
        boolean headless = false;
        for (String arg : args) {
            if (arg.startsWith("--base-url=")) {
                baseUrl = arg.substring("--base-url=".length());
            } else if (arg.equals("--headless")) {
                headless = true;
            }
        }

        try (Playwright playwright = Playwright.create()) {
            Browser browser = playwright.chromium().launch(
                    new com.microsoft.playwright.BrowserType.LaunchOptions().setHeadless(headless));
            Page page = browser.newPage();
            page.setViewportSize(1600, 900);
            page.navigate(baseUrl);
            System.out.println("page title: " + page.title());
            PlaywrightAssertions.assertThat(page).hasTitle(Pattern.compile("TIS"));
            System.out.println("SMOKE PASS");
        } catch (Exception e) {
            System.err.println("SMOKE FAIL: " + e.getMessage());
            System.exit(1);
        }
    }
}
