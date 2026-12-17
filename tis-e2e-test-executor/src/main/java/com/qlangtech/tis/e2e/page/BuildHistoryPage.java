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

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.WaitForSelectorState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * M6：全量构建触发与状态等待。
 * <p>路由：/x/&lt;pipeline&gt;/app_build_history → 触发构建（confirm 模态，按钮「执行」）→
 * <b>不跳转</b>：通知里带「查看构建状态(id)」链接、构建历史列表头部插入新行（a[routerLink=./id]）→
 * 点进 /x/&lt;pipeline&gt;/app_build_history/&lt;taskId&gt; 详情页 → WebSocket 推送 literalState。
 */
public class BuildHistoryPage {

    private static final Logger LOG = LoggerFactory.getLogger(BuildHistoryPage.class);

    // ---------- 路由 / UI 文案常量 ----------

    private static final String PATH_BUILD_HISTORY = "/x/%s/app_build_history";
    private static final String BTN_TRIGGER_BUILD = "触发构建";
    /** confirm 模态确认按钮文案（nzOkText，漏点会静默卡住） */
    private static final String BTN_CONFIRM_EXEC = "执行";
    private static final String STATE_SUCCESS = "成功";
    /** 构建终态（waitBuildResult 返回值 / ui assert 期望值） */
    public static final String BUILD_STATE_SUCCESS = STATE_SUCCESS;
    private static final String STATE_FAILED = "失败";
    private static final String SEL_CONFIRM_BTNS = ".ant-modal-confirm-btns button";
    private static final String SEL_STATE_TAG = "nz-tag";

    private static final Pattern TASK_ID_PATTERN = Pattern.compile("/app_build_history/(\\d+)");

    /** 构建历史页绝对 URL（Page.navigate 只接受绝对 URL；taskId 为 null 时为列表页） */
    private String buildHistoryUrl(String pipelineName, String taskId) {
        String path = String.format(PATH_BUILD_HISTORY, pipelineName)
                + (taskId != null ? "/" + taskId : "");
        return pm.getBaseUrl() + path;
    }

    private final Page page;
    private final PlaywrightManager pm;

    public BuildHistoryPage(Page page, PlaywrightManager pm) {
        this.page = page;
        this.pm = pm;
    }

    /**
     * 触发全量构建，返回 taskId。
     * 触发后停留在列表页，构建记录在列表头部插入（异步轮询，最长等 60s）。
     */
    public String triggerFullBuild(String pipelineName) {
        LOG.info("trigger full build: {}", pipelineName);
        page.navigate(buildHistoryUrl(pipelineName, null));
        page.waitForLoadState();

        // 「触发构建」按钮：构造期 formDisabled=true，须等 getAllDesc 加载完成解锁后再点
        Locator triggerBtn = page.locator("button")
                .filter(new Locator.FilterOptions().setHasText(BTN_TRIGGER_BUILD)).first();
        triggerBtn.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(30000));
        long btnDeadline = System.currentTimeMillis() + 30_000;
        while (!triggerBtn.isEnabled() && System.currentTimeMillis() < btnDeadline) {
            page.waitForTimeout(500);
        }
        triggerBtn.click();

        // confirm 模态：文案「是否要触发数据管道执行？」确认按钮文案是「执行」（漏点会静默卡住）
        Locator confirmBtn = page.locator(SEL_CONFIRM_BTNS)
                .filter(new Locator.FilterOptions().setHasText(BTN_CONFIRM_EXEC)).first();
        confirmBtn.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(15000));
        confirmBtn.click();

        // 触发后不跳转：等构建历史列表头部出现新行（a[routerLink] 文本 #<id>），解析 taskId；
        // 列表不自动轮询，等待期间周期性点刷新按钮重拉
        Locator refreshBtn = page.locator("button[nz-icon]:near(:text('" + BTN_TRIGGER_BUILD + "'))").first();
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            for (Locator link : page.locator("a:has-text('#')").all()) {
                String text = link.innerText().trim();
                Matcher m = Pattern.compile("^#(\\d+)$").matcher(text);
                if (m.matches()) {
                    String taskId = m.group(1);
                    LOG.info("build triggered: pipeline={}, taskId={}", pipelineName, taskId);
                    return taskId;
                }
            }
            try {
                refreshBtn.click(new Locator.ClickOptions().setTimeout(2000));
            } catch (Exception e) {
                LOG.warn("refresh button click fail (pure wait fallback): {}", e.getMessage().split("\n")[0]);
            }
            page.waitForTimeout(3000);
        }
        throw new IllegalStateException("no new build history row appeared within 60s after trigger");
    }

    /**
     * 等待构建「成功」/「失败」。
     * 先进 taskId 详情页，再轮询状态（literalState 经 WebSocket 推送，DOM 轮询兜底）。
     *
     * @return 最终状态文本（"成功" / "失败" / 超时前最后状态）
     */
    public String waitBuildResult(String pipelineName, String taskId, long timeoutMs) {
        LOG.info("wait build result: pipeline={}, taskId={}, timeout={}ms", pipelineName, taskId, timeoutMs);
        page.navigate(buildHistoryUrl(pipelineName, taskId));
        page.waitForLoadState();

        Locator stateTag = page.locator(SEL_STATE_TAG);
        long deadline = System.currentTimeMillis() + timeoutMs;
        String lastState = "";
        while (System.currentTimeMillis() < deadline) {
            try {
                int count = stateTag.count();
                for (int i = 0; i < count; i++) {
                    String text = stateTag.nth(i).innerText().trim();
                    if (text.equals(STATE_SUCCESS) || text.equals(STATE_FAILED)) {
                        LOG.info("build finished: pipeline={}, taskId={}, state={}", pipelineName, taskId, text);
                        return text;
                    }
                }
                // 状态文本兜底：操作历史/进度标题
                Locator progressTitle = page.locator("tis-progress-title, .build-state");
                if (progressTitle.count() > 0) {
                    lastState = progressTitle.first().innerText().trim();
                }
            } catch (Exception ignore) {
                // 页面元素瞬时不可达，继续轮询
            }
            page.waitForTimeout(5000);
        }
        LOG.warn("build result wait timeout: pipeline={}, taskId={}, lastState={}", pipelineName, taskId, lastState);
        return lastState.isEmpty() ? "timeout" : lastState;
    }
}
