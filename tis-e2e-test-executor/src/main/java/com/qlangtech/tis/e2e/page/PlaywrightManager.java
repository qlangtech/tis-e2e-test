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
package com.qlangtech.tis.e2e.page;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.LoadState;
import com.microsoft.playwright.options.WaitForSelectorState;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Optional;

/**
 * Playwright 生命周期管理：单 Playwright 实例贯穿一次 run，默认有头模式便于调试。
 *
 * @author e2e
 */
public class PlaywrightManager implements AutoCloseable {

    public static final String DEFAULT_BASE_URL = "http://localhost:4200";

    private final Playwright playwright;
    private final Browser browser;
    private final BrowserContext context;
    private final String baseUrl;
    private final Path screenshotDir;

    private PlaywrightManager(String baseUrl, boolean headless, Path screenshotDir) {
        this.playwright = Playwright.create();
        BrowserType.LaunchOptions launchOptions = new BrowserType.LaunchOptions().setHeadless(headless);
        this.browser = playwright.chromium().launch(launchOptions);
        Browser.NewContextOptions ctxOptions = new Browser.NewContextOptions().setViewportSize(1600, 900);
        this.context = browser.newContext(ctxOptions);
        this.baseUrl = baseUrl;
        this.screenshotDir = screenshotDir;
    }

    public static PlaywrightManager create(String baseUrl, boolean headless, Path screenshotDir) {
        return new PlaywrightManager(baseUrl, headless, screenshotDir);
    }

    public Page newPage() {
        Page page = context.newPage();
        page.setDefaultTimeout(30000);
        return page;
    }

    public String getBaseUrl() {
        return this.baseUrl;
    }

    public Path getScreenshotDir() {
        return this.screenshotDir;
    }

    /**
     * 失败现场全页截图，返回截图相对路径（落盘失败不抛，返回 empty）
     */
    public Optional<Path> takeScreenshot(Page page, String caseId, String step, int seq) {
        try {
            Files.createDirectories(screenshotDir);
            Path target = screenshotDir.resolve(caseId + "-" + step + "-" + seq + ".png");
            page.screenshot(new Page.ScreenshotOptions().setPath(target).setFullPage(true));
            return Optional.of(target);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /**
     * 等待页面网络静默 + nz-spin 消失，valueChangePipe 级联刷新后的统一 settle 点
     */
    public void settle(Page page) {
        try {
            page.waitForLoadState(LoadState.NETWORKIDLE,
                    new Page.WaitForLoadStateOptions().setTimeout(5000));
        } catch (Exception ignore) {
            // 长轮询/SSE/WS 场景 networkidle 可能永不达成，降级为固定等待
        }
        this.waitSpinDismiss(page, 5000);
        page.waitForTimeout(300);
    }

    public void waitSpinDismiss(Page page, long timeoutMs) {
        try {
            page.locator("nz-spin.ant-spin-spinning").first()
                    .waitFor(new Locator.WaitForOptions()
                            .setState(WaitForSelectorState.HIDDEN).setTimeout(timeoutMs));
        } catch (Exception ignore) {
            // 没有 spin 出现也是合法状态
        }
    }

    @Override
    public void close() {
        List<Page> pages = context.pages();
        for (Page p : pages) {
            try {
                p.close();
            } catch (Exception ignore) {

            }
        }
        try {
            context.close();
            browser.close();
            playwright.close();
        } catch (Exception e) {
            // ignore shutdown noise
        }
    }
}
