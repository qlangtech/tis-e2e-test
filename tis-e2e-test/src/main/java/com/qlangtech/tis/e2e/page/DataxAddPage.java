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

/**
 * M4：dataxadd 流程页面对象。URL 全程 /base/dataxadd 不变，
 * 步骤切换 = 页内 MultiViewDAG 销毁重建组件，必须以「新步骤标志元素 attach」判定到位。
 */
public class DataxAddPage {

    private final Page page;
    private final PlaywrightManager pm;
    private final FormFiller filler;

    public DataxAddPage(Page page, PlaywrightManager pm) {
        this.page = page;
        this.pm = pm;
        this.filler = new FormFiller(page, pm);
    }

    public FormFiller getFiller() {
        return this.filler;
    }

    public void open() {
        page.navigate(pm.getBaseUrl() + "/base/dataxadd");
        // step1 标志：插件表单出现
        waitAttach("tis-plugins", 30000);
        pm.settle(page);
    }

    /** 等待元素 attach（步骤切换 DOM 全量重建，不能只等 spinner 消失） */
    public void waitAttach(String selector, long timeoutMs) {
        page.locator(selector).first().waitFor(
                new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED).setTimeout(timeoutMs));
    }

    // ---------- 各步骤标志元素 ----------

    public Locator step1Form() {
        return page.locator("tis-plugins");
    }

    public Locator datasourceCards() {
        return page.locator(".datasource-card");
    }

    public Locator pluginLink(String implContains) {
        return page.locator("a.plugin-link")
                .filter(new Locator.FilterOptions().setHasText(implContains));
    }

    // ---------- 通用导航 ----------

    /** 点击「下一步」（tis-steps-tools-bar 的 data-testid=next-step） */
    public void clickNext() {
        page.locator("[data-testid='next-step']").click();
    }

    // ---------- step2：选数据源类型卡片 ----------

    /**
     * step2 类型选择：点卡片 → 选项列表（>3 个数据源时走 nz-drawer，
     * 否则走 popover；两者都渲染 .datasource-option 或 .datasource-option-drawer）→
     * 点含指定 displayName 的选项后选择器自动关闭。
     * 卡片是页面上第 index 个 .datasource-card（reader=0、writer=1）。
     *
     * @param cardIndex 0=Reader 卡片、1=Writer 卡片
     * @param dsLabel   数据源展示名（如 "MySQL"）
     */
    public void selectDataSourceType(int cardIndex, String dsLabel) {
        Locator card = page.locator(".datasource-card").nth(cardIndex);
        card.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(20000));
        card.click();
        // drawer 模式与 popover 模式的选项类名不同，两者取或
        Locator option = page.locator(
                ".datasource-option-drawer, .datasource-selector-popover .datasource-option")
                .filter(new Locator.FilterOptions().setHasText(dsLabel))
                .first();
        option.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(20000));
        option.click();
        // 选择后选择器自动关闭（nz-drawer 关闭动画后 DOM 残留，不能等 HIDDEN），统一 settle
        pm.settle(page);
    }

    // ---------- step4：nz-transfer 选表（自定义 renderList：nz-table + 分页 + 搜索）+ 抽屉设置 ----------

    /**
     * 左列表搜索过滤 → 勾选行 → 点中间「向右」→ 验证右侧出现该表。
     * 自定义 renderList 有两类异步竞态：
     * ① 过滤重渲染会清掉刚点的选择集；② move 后 subFieldForms 重载可能把条目弹回左侧。
     * 统一做闭环重试：右侧出现该表行才算成功。
     */
    public void transferSelectAndMove(String tableName) {
        Locator rightRow = rightListRow(tableName);
        Locator searchBox = page.locator(".ant-transfer-list .ant-transfer-list-search input").first();
        searchBox.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(20000));
        for (int attempt = 1; attempt <= 5; attempt++) {
            // 已在右侧即完成（可能上一轮点击实际成功但验证超时）
            if (rightRow.count() > 0 && rightRow.first().isVisible()) {
                break;
            }
            try {
                // 左列表过滤
                searchBox.fill(tableName);
                page.waitForTimeout(1000);
                Locator row = page.locator(".ant-transfer-list:has(.ant-transfer-list-search input) .ant-table-row")
                        .filter(new Locator.FilterOptions().setHasText(tableName))
                        .first();
                row.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(8000));
                if (row.locator("input[type=checkbox]:checked").count() == 0) {
                    row.locator("td").nth(1).click(); // 点表名单元格（避开 checkbox 原生点击不冒泡的问题）
                }
                // 等中间「向右」按钮解禁（btn[0]=「<」恒 disabled，btn[1]=「>」勾选后解禁）
                page.locator(".ant-transfer-operation button:not([disabled])").last()
                        .waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(3000));
                page.waitForTimeout(400); // 让选择集渲染稳定再点
                page.locator(".ant-transfer-operation button:not([disabled])").last()
                        .click(new Locator.ClickOptions().setTimeout(5000));
                rightRow.first().waitFor(new Locator.WaitForOptions()
                        .setState(WaitForSelectorState.VISIBLE).setTimeout(8000));
                break;
            } catch (Exception e) {
                System.out.println("[transferSelectAndMove] retry " + attempt + " for " + tableName
                        + ": " + e.getMessage().split("\n")[0]);
                page.waitForTimeout(1000);
            }
        }
        if (!(rightRow.count() > 0 && rightRow.first().isVisible())) {
            throw new IllegalStateException("table " + tableName + " not in transfer right list after 5 attempts");
        }
        pm.settle(page);
        // 清空左侧搜索框（供下一张表过滤）
        page.locator(".ant-transfer-list .ant-transfer-list-search input").first().fill("");
        page.waitForTimeout(500);
    }

    private Locator rightListRow(String tableName) {
        // 右侧列表 = 第二个 .ant-transfer-list
        return page.locator(".ant-transfer-list").nth(1).locator(".ant-table-row")
                .filter(new Locator.FilterOptions().setHasText(tableName));
    }

    /** 点右侧已选表行内「设置」按钮，打开 nz-drawer（80% 宽，TableBaseComponent） */
    public void openTableSettingDrawer(String tableName) {
        Locator row = rightListRow(tableName).first();
        row.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(15000));
        row.locator("button")
                .filter(new Locator.FilterOptions().setHasText("设置")).first().click();
        page.locator(".ant-drawer-content").first().waitFor(
                new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(20000));
        pm.settle(page);
    }

    public Locator drawerScope() {
        return page.locator(".ant-drawer-content");
    }

    /**
     * 抽屉（设置 <表名>）第一步表单：name（已填）/表列名/主键(s)（必填）/where（dft 1=1）/同步列（全选）。
     * 主键(s) 是 ENUM + enumMode=multiple 多选下拉（SelectedTab.primaryKeys，选项=列名），
     * 必须在 dropdown 里点选 option（fill 搜索框不会改变模型值）；
     * 同步列是 MULTI_SELECTABLE，勾「全选」。
     * 填完 → 点右上「保存&关闭」→ 子流程保存后抽屉关闭。
     */
    public void closeDrawerWithSave(String pkCols) {
        Locator drawer = page.locator(".ant-drawer-content").first();
        if (pkCols != null && !pkCols.isEmpty()) {
            Locator pkCtl = drawer.locator("[data-testid='primaryKeys']");
            if (pkCtl.count() == 0) {
                pkCtl = drawer.locator("nz-form-item")
                        .filter(new Locator.FilterOptions().setHasText("主键"))
                        .locator(".ant-select");
            }
            Locator ctl = pkCtl.first();
            ctl.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(15000));
            for (String pk : pkCols.split(",")) {
                // 候选列表 uncache_true 每次动态拉取，与点击有竞态（round14 成功/round18 失败证明），
                // 闭环验证：选择器上出现该列名的选中标签才算成功，否则重试
                for (int attempt = 1; attempt <= 4; attempt++) {
                    try {
                        ctl.locator(".ant-select-selector").click();
                        page.locator(".ant-select-dropdown:visible").first().waitFor(
                                new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(10000));
                        // 在选择器内部搜索框输入，本地过滤候选
                        Locator searchInput = ctl.locator("input.ant-select-selection-search-input").first();
                        searchInput.fill(pk);
                        page.waitForTimeout(800);
                        Locator option = page.locator(".ant-select-dropdown:visible .ant-select-item-option")
                                .getByText(pk, new Locator.GetByTextOptions().setExact(true))
                                .first();
                        option.waitFor(new Locator.WaitForOptions()
                                .setState(WaitForSelectorState.VISIBLE).setTimeout(8000));
                        option.click();
                        // 验证选中标签出现（multiple 模式选择器内渲染 .ant-select-selection-item）
                        Locator selectedTag = ctl.locator(".ant-select-selection-item")
                                .filter(new Locator.FilterOptions().setHasText(pk));
                        selectedTag.first().waitFor(new Locator.WaitForOptions()
                                .setState(WaitForSelectorState.VISIBLE).setTimeout(4000));
                        break;
                    } catch (Exception e) {
                        System.out.println("[closeDrawerWithSave] pk option retry " + attempt + " for " + pk
                                + ": " + e.getMessage().split("\n")[0]);
                        page.waitForTimeout(600);
                        if (attempt == 4) {
                            throw new IllegalStateException("pk option [" + pk + "] not selectable after retries", e);
                        }
                    }
                }
            }
            // multiple 模式点完 option 下拉仍开着，Esc 收起再点保存
            page.keyboard().press("Escape");
            page.waitForTimeout(300);
        }
        // 同步列必填：勾「全选」
        Locator checkAll = drawer.locator("nz-form-item")
                .filter(new Locator.FilterOptions().setHasText("同步列"))
                .locator("label")
                .filter(new Locator.FilterOptions().setHasText("全选"))
                .locator("input[type=checkbox]");
        if (checkAll.count() > 0 && !checkAll.first().isChecked()) {
            checkAll.first().check();
            pm.settle(page);
        }
        drawer.locator("button")
                .filter(new Locator.FilterOptions().setHasText("保存&关闭")).first().click();
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            if (page.locator(".ant-drawer-content:visible").count() == 0) {
                return;
            }
            page.waitForTimeout(500);
        }
        throw new IllegalStateException("drawer did not close within 60s after 保存&关闭");
    }

    // ---------- step7：确认创建 ----------

    /** 点击「创建」并处理可能弹出的确认模态 */
    public void confirmCreate() {
        page.locator("button")
                .filter(new Locator.FilterOptions().setHasText("创建")).first().click();
        pm.settle(page);
        // 若弹出确认模态（nz-modal），点确定
        Locator okBtn = page.locator(".ant-modal .ant-btn-primary")
                .filter(new Locator.FilterOptions().setHasText("确"));
        if (okBtn.count() > 0) {
            okBtn.first().click();
            pm.settle(page);
        }
    }
}
