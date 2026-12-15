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

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * M6：全量构建触发与状态等待。
 * <p>路由：/x/&lt;pipeline&gt;/app_build_history → 触发构建（confirm 模态，按钮「执行」）→
 * <b>不跳转</b>：通知里带「查看构建状态(id)」链接、构建历史列表头部插入新行（a[routerLink=./id]）→
 * 点进 /x/&lt;pipeline&gt;/app_build_history/&lt;taskId&gt; 详情页 → WebSocket 推送 literalState。
 */
public class BuildHistoryPage {

    private static final Pattern TASK_ID_PATTERN = Pattern.compile("/app_build_history/(\\d+)");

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
        page.navigate(pm.getBaseUrl() + "/x/" + pipelineName + "/app_build_history");
        page.waitForLoadState();

        // 「触发构建」按钮：构造期 formDisabled=true，须等 getAllDesc 加载完成解锁后再点
        Locator triggerBtn = page.locator("button")
                .filter(new Locator.FilterOptions().setHasText("触发构建")).first();
        triggerBtn.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(30000));
        long btnDeadline = System.currentTimeMillis() + 30_000;
        while (!triggerBtn.isEnabled() && System.currentTimeMillis() < btnDeadline) {
            page.waitForTimeout(500);
        }
        triggerBtn.click();

        // confirm 模态：文案「是否要触发数据管道执行？」确认按钮文案是「执行」（漏点会静默卡住）
        Locator confirmBtn = page.locator(".ant-modal-confirm-btns button")
                .filter(new Locator.FilterOptions().setHasText("执行")).first();
        confirmBtn.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(15000));
        confirmBtn.click();

        // 触发后不跳转：等构建历史列表头部出现新行（a[routerLink] 文本 #<id>），解析 taskId；
        // 列表不自动轮询，等待期间周期性点刷新按钮重拉
        Locator refreshBtn = page.locator("button[nz-icon]:near(:text('触发构建'))").first();
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            for (Locator link : page.locator("a:has-text('#')").all()) {
                String text = link.innerText().trim();
                Matcher m = Pattern.compile("^#(\\d+)$").matcher(text);
                if (m.matches()) {
                    return m.group(1);
                }
            }
            try {
                refreshBtn.click(new Locator.ClickOptions().setTimeout(2000));
            } catch (Exception ignore) {
                // 刷新按钮定位失败就纯等待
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
        page.navigate(pm.getBaseUrl() + "/x/" + pipelineName + "/app_build_history/" + taskId);
        page.waitForLoadState();

        Locator stateTag = page.locator("nz-tag");
        long deadline = System.currentTimeMillis() + timeoutMs;
        String lastState = "";
        while (System.currentTimeMillis() < deadline) {
            try {
                int count = stateTag.count();
                for (int i = 0; i < count; i++) {
                    String text = stateTag.nth(i).innerText().trim();
                    if (text.equals("成功") || text.equals("失败")) {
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
        return lastState.isEmpty() ? "timeout" : lastState;
    }
}
