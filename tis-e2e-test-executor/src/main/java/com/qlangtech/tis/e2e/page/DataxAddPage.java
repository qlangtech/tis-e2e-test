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

import java.util.ArrayList;
import java.util.List;

/**
 * M4：dataxadd 流程页面对象。URL 全程 /base/dataxadd 不变，
 * 步骤切换 = 页内 MultiViewDAG 销毁重建组件，必须以「新步骤标志元素 attach」判定到位。
 */
public class DataxAddPage {

    private static final Logger LOG = LoggerFactory.getLogger(DataxAddPage.class);

    // ---------- 页面结构 / 选择器常量（tis-console dataxadd DOM 约定） ----------

    /** dataxadd 深链路径 */
    public static final String PATH_DATAX_ADD = "/base/dataxadd";
    /** step1 标志：插件表单元素 */
    public static final String SEL_PLUGINS_FORM = "tis-plugins";
    /** step2 标志：数据源类型卡片（reader=0、writer=1） */
    public static final String SEL_DATASOURCE_CARD = ".datasource-card";
    /** step3 标志：表映射穿梭框 */
    public static final String SEL_TRANSFER_LIST = ".ant-transfer-list";
    private static final String SEL_TRANSFER_SEARCH_INPUT =
            ".ant-transfer-list .ant-transfer-list-search input";
    private static final String SEL_TRANSFER_ROW = ".ant-transfer-list:has(.ant-transfer-list-search input) .ant-table-row";
    private static final String SEL_TRANSFER_MOVE_BTN = ".ant-transfer-operation button:not([disabled])";
    /** 表设置抽屉（nz-drawer 80% 宽，TableBaseComponent） */
    public static final String SEL_DRAWER_CONTENT = ".ant-drawer-content";
    public static final String SEL_DRAWER_VISIBLE = ".ant-drawer-content:visible";
    private static final String SEL_FORM_ITEM = "nz-form-item";
    /** nz-select 系 */
    private static final String SEL_SELECT_SELECTOR = ".ant-select-selector";
    private static final String SEL_SELECT_DROPDOWN_VISIBLE = ".ant-select-dropdown:visible";
    private static final String SEL_SELECT_OPTION = ".ant-select-item-option";
    private static final String SEL_SELECT_SEARCH_INPUT = "input.ant-select-selection-search-input";
    private static final String SEL_SELECT_ITEM_TAG = ".ant-select-selection-item";
    /** 服务端表单校验失败的红字（ng-zorro nz-form-control 的 explain-error，位于 <key>_item 行内） */
    public static final String SEL_FIELD_ERROR = ".ant-form-item-explain-error";
    /** 行级 data-testid 后缀（<key>_item），红字 key 由此解析 */
    private static final String TESTID_ROW_SUFFIX = "_item";
    private static final String SEL_TESTID_ROW = "[data-testid$='" + TESTID_ROW_SUFFIX + "']";
    /** 通用导航：下一步按钮（tis-steps-tools-bar 的 data-testid） */
    private static final String SEL_NEXT_STEP_BTN = "[data-testid='next-step']";

    // ---------- UI 按钮文案（tis-console 中文文案约定） ----------

    private static final String BTN_SETTINGS = "设置";
    private static final String BTN_SAVE_CLOSE = "保存&关闭";
    /** step7 创建按钮文案（public：CaseRunner 用它拼 step5 成功判据） */
    public static final String BTN_CREATE = "创建";
    private static final String LBL_PK = "主键";
    private static final String LBL_SYNC_COLS = "同步列";
    private static final String LBL_SELECT_ALL = "全选";

    /** 一条服务端字段校验错误的现象记录：字段 key、红字原文、行内 input 当前值 */
    public static final class FieldError {
        public final String fieldKey;
        public final String message;
        public final String currentValue;

        public FieldError(String fieldKey, String message, String currentValue) {
            this.fieldKey = fieldKey;
            this.message = message;
            this.currentValue = currentValue;
        }

        @Override
        public String toString() {
            return fieldKey + ": " + message;
        }
    }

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

    public Page getPage() {
        return this.page;
    }

    public void open() {
        LOG.info("open dataxadd page: {}{}", pm.getBaseUrl(), PATH_DATAX_ADD);
        // SPA：DOMCONTENTLOADED 即可，其余依赖按元素等待（load 事件受 dev server 长连接影响可能不触发）
        page.navigate(pm.getBaseUrl() + PATH_DATAX_ADD,
                new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.DOMCONTENTLOADED));
        // step1 标志：插件表单出现
        waitAttach(SEL_PLUGINS_FORM, 30000);
        pm.settle(page);
    }

    /** 等待元素 attach（步骤切换 DOM 全量重建，不能只等 spinner 消失） */
    public void waitAttach(String selector, long timeoutMs) {
        page.locator(selector).first().waitFor(
                new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED).setTimeout(timeoutMs));
    }

    // ---------- 各步骤标志元素 ----------

    public Locator step1Form() {
        return page.locator(SEL_PLUGINS_FORM);
    }

    public Locator datasourceCards() {
        return page.locator(SEL_DATASOURCE_CARD);
    }

    public Locator pluginLink(String implContains) {
        return page.locator("a.plugin-link")
                .filter(new Locator.FilterOptions().setHasText(implContains));
    }

    // ---------- 通用导航 ----------

    /** 点击「下一步」（tis-steps-tools-bar 的 data-testid=next-step） */
    public void clickNext() {
        LOG.debug("click next-step");
        page.locator(SEL_NEXT_STEP_BTN).click();
    }

    /**
     * clickNext 后竞态探测：新步骤标志元素 vs 服务端校验红字，谁先出现走谁。
     * 服务端 addFieldError 校验失败时页面不切步，红字（.ant-form-item-explain-error）
     * 通常 1~2s 内出现——此时不再傻等 60s 超时，而是立即收集失败现象返回。
     *
     * @param successSelector 新步骤标志元素（与原 waitAttach 目标一致）
     * @param timeoutMs       总超时（超时仍未出现任一 → 抛 IllegalStateException，行为同原超时失败）
     * @return 成功切步返回空列表；校验失败返回各字段红字（fieldKey 从红字祖先 <key>_item 解析）
     */
    public List<FieldError> clickNextProbe(String successSelector, long timeoutMs) {
        return clickNextProbe(successSelector, null, timeoutMs);
    }

    /**
     * 同 {@link #clickNextProbe(String, long)}，重试场景需传上一轮已见错误：
     * ng-zorro 的 error 状态只在下一次保存响应时更新，重填后再点下一步，
     * 上一轮红字仍残留在页上——与上一轮完全相同的错误集视为「响应未回，继续等」，
     * 而非新失败。若直到超时仍是同一批错误，将其作为失败现象返回。
     */
    public List<FieldError> clickNextProbe(String successSelector, List<FieldError> previousErrors,
                                           long timeoutMs) {
        clickNext();
        return probeAfterAction(successSelector, null, previousErrors, timeoutMs);
    }

    /**
     * 探测动作结果：successSelector attach（成功）或 fieldErrorSelector 出现（校验失败）竞态等待。
     * scope 传 null 探测全页（表单 step），传 Locator（如抽屉）限定探测范围。
     */
    public List<FieldError> probeAfterAction(String successSelector, Locator scope, long timeoutMs) {
        return probeAfterAction(successSelector, scope, null, timeoutMs);
    }

    private List<FieldError> probeAfterAction(String successSelector, Locator scope,
                                              List<FieldError> previousErrors, long timeoutMs) {
        Locator success = rootOf(scope).locator(successSelector);
        Locator errors = rootOf(scope).locator(":visible" + SEL_FIELD_ERROR);
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            // 先查成功：切步瞬间旧表单销毁、红字随之消失，成功优先避免误收残留红字
            if (success.count() > 0) {
                LOG.debug("probe success: step-moved selector [{}] attached", successSelector);
                return new ArrayList<>();
            }
            if (errors.count() > 0) {
                List<FieldError> current = collectFieldErrors(scope);
                if (previousErrors == null || !sameErrors(current, previousErrors)) {
                    LOG.info("probe caught {} field validation error(s): {}", current.size(), current);
                    return current;
                }
                // 与上一轮相同的错误集 = 保存响应未回，继续轮询
            }
            page.waitForTimeout(500);
        }
        // 超时：仍有红字则把红字作为失败现象返回（同错误集卡到超时也是真实失败）
        if (errors.count() > 0) {
            List<FieldError> current = collectFieldErrors(scope);
            LOG.info("probe timeout with {} field validation error(s): {}", current.size(), current);
            return current;
        }
        throw new IllegalStateException("neither success selector [" + successSelector
                + "] nor field error appeared within " + timeoutMs + "ms");
    }

    private Locator rootOf(Locator scope) {
        return scope == null ? page.locator("body") : scope;
    }

    /** 错误集等价：fieldKey+message 完全一致（顺序无关），用于识别上一轮残留红字 */
    private static boolean sameErrors(List<FieldError> a, List<FieldError> b) {
        if (a.size() != b.size()) {
            return false;
        }
        java.util.Set<String> sa = new java.util.HashSet<>();
        java.util.Set<String> sb = new java.util.HashSet<>();
        for (FieldError e : a) {
            sa.add(e.fieldKey + "|" + e.message);
        }
        for (FieldError e : b) {
            sb.add(e.fieldKey + "|" + e.message);
        }
        return sa.equals(sb);
    }

    /** 收集当前可见的全部字段红字：key 从祖先 <key>_item 行解析、当前值从行内 input 读 */
    private List<FieldError> collectFieldErrors(Locator scope) {
        List<FieldError> result = new ArrayList<>();
        Locator rows = rootOf(scope)
                .locator(SEL_TESTID_ROW).locator(":visible" + SEL_FIELD_ERROR);
        for (int i = 0; i < rows.count(); i++) {
            Locator row = rows.nth(i);
            Locator item = row.locator("xpath=ancestor::*[@data-testid]");
            String key = item.count() > 0 ? item.first().getAttribute("data-testid") : null;
            // <key>_item -> key
            String fieldKey = key != null && key.endsWith(TESTID_ROW_SUFFIX)
                    ? key.substring(0, key.length() - TESTID_ROW_SUFFIX.length()) : key;
            String current = "";
            Locator input = row.locator("xpath=ancestor::*[@data-testid]//input").first();
            try {
                if (input.count() > 0) {
                    current = input.inputValue();
                }
            } catch (Exception ignore) {
                // 非 input 控件（下拉/开关）取不到值，留空
            }
            String msg = row.innerText().trim();
            result.add(new FieldError(fieldKey, msg, current));
        }
        return result;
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
        LOG.debug("select datasource type card[{}]: {}", cardIndex, dsLabel);
        Locator card = page.locator(SEL_DATASOURCE_CARD).nth(cardIndex);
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
        LOG.debug("transfer select-and-move: {}", tableName);
        Locator rightRow = rightListRow(tableName);
        Locator searchBox = page.locator(SEL_TRANSFER_SEARCH_INPUT).first();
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
                Locator row = page.locator(SEL_TRANSFER_ROW)
                        .filter(new Locator.FilterOptions().setHasText(tableName))
                        .first();
                row.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(8000));
                if (row.locator("input[type=checkbox]:checked").count() == 0) {
                    row.locator("td").nth(1).click(); // 点表名单元格（避开 checkbox 原生点击不冒泡的问题）
                }
                // 等中间「向右」按钮解禁（btn[0]=「<」恒 disabled，btn[1]=「>」勾选后解禁）
                page.locator(SEL_TRANSFER_MOVE_BTN).last()
                        .waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(3000));
                page.waitForTimeout(400); // 让选择集渲染稳定再点
                page.locator(SEL_TRANSFER_MOVE_BTN).last()
                        .click(new Locator.ClickOptions().setTimeout(5000));
                rightRow.first().waitFor(new Locator.WaitForOptions()
                        .setState(WaitForSelectorState.VISIBLE).setTimeout(8000));
                break;
            } catch (Exception e) {
                LOG.warn("[transferSelectAndMove] retry {} for {}: {}", attempt, tableName,
                        e.getMessage().split("\n")[0]);
                page.waitForTimeout(1000);
            }
        }
        if (!(rightRow.count() > 0 && rightRow.first().isVisible())) {
            throw new IllegalStateException("table " + tableName + " not in transfer right list after 5 attempts");
        }
        pm.settle(page);
        // 清空左侧搜索框（供下一张表过滤）
        page.locator(SEL_TRANSFER_SEARCH_INPUT).first().fill("");
        page.waitForTimeout(500);
    }

    private Locator rightListRow(String tableName) {
        // 右侧列表 = 第二个 .ant-transfer-list
        return page.locator(SEL_TRANSFER_LIST).nth(1).locator(".ant-table-row")
                .filter(new Locator.FilterOptions().setHasText(tableName));
    }

    /** 点右侧已选表行内「设置」按钮，打开 nz-drawer（80% 宽，TableBaseComponent） */
    public void openTableSettingDrawer(String tableName) {
        LOG.debug("open table setting drawer: {}", tableName);
        Locator row = rightListRow(tableName).first();
        row.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(15000));
        row.locator("button")
                .filter(new Locator.FilterOptions().setHasText(BTN_SETTINGS)).first().click();
        page.locator(SEL_DRAWER_CONTENT).first().waitFor(
                new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(20000));
        pm.settle(page);
    }

    public Locator drawerScope() {
        return page.locator(SEL_DRAWER_CONTENT);
    }

    /**
     * 抽屉（设置 <表名>）第一步表单：name（已填）/表列名/主键(s)（必填）/where（dft 1=1）/同步列（全选）。
     * 主键(s) 是 ENUM + enumMode=multiple 多选下拉（SelectedTab.primaryKeys，选项=列名），
     * 必须在 dropdown 里点选 option（fill 搜索框不会改变模型值）；
     * 同步列是 MULTI_SELECTABLE，勾「全选」。
     * 填完 → 点右上「保存&关闭」→ 子流程保存后抽屉关闭。
     */
    public void closeDrawerWithSave(String pkCols) {
        Locator drawer = page.locator(SEL_DRAWER_CONTENT).first();
        if (pkCols != null && !pkCols.isEmpty()) {
            Locator pkCtl = drawer.locator("[data-testid='primaryKeys']");
            if (pkCtl.count() == 0) {
                pkCtl = drawer.locator(SEL_FORM_ITEM)
                        .filter(new Locator.FilterOptions().setHasText(LBL_PK))
                        .locator(".ant-select");
            }
            Locator ctl = pkCtl.first();
            ctl.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(15000));
            for (String pk : pkCols.split(",")) {
                // 候选列表 uncache_true 每次动态拉取，与点击有竞态（round14 成功/round18 失败证明），
                // 闭环验证：选择器上出现该列名的选中标签才算成功，否则重试
                for (int attempt = 1; attempt <= 4; attempt++) {
                    try {
                        ctl.locator(SEL_SELECT_SELECTOR).click();
                        page.locator(SEL_SELECT_DROPDOWN_VISIBLE).first().waitFor(
                                new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(10000));
                        // 在选择器内部搜索框输入，本地过滤候选
                        Locator searchInput = ctl.locator(SEL_SELECT_SEARCH_INPUT).first();
                        searchInput.fill(pk);
                        page.waitForTimeout(800);
                        Locator option = page.locator(SEL_SELECT_DROPDOWN_VISIBLE + " " + SEL_SELECT_OPTION)
                                .getByText(pk, new Locator.GetByTextOptions().setExact(true))
                                .first();
                        option.waitFor(new Locator.WaitForOptions()
                                .setState(WaitForSelectorState.VISIBLE).setTimeout(8000));
                        option.click();
                        // 验证选中标签出现（multiple 模式选择器内渲染 .ant-select-selection-item）
                        Locator selectedTag = ctl.locator(SEL_SELECT_ITEM_TAG)
                                .filter(new Locator.FilterOptions().setHasText(pk));
                        selectedTag.first().waitFor(new Locator.WaitForOptions()
                                .setState(WaitForSelectorState.VISIBLE).setTimeout(4000));
                        break;
                    } catch (Exception e) {
                        LOG.warn("[closeDrawerWithSave] pk option retry {} for {}: {}",
                                attempt, pk, e.getMessage().split("\n")[0]);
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
        Locator checkAll = drawer.locator(SEL_FORM_ITEM)
                .filter(new Locator.FilterOptions().setHasText(LBL_SYNC_COLS))
                .locator("label")
                .filter(new Locator.FilterOptions().setHasText(LBL_SELECT_ALL))
                .locator("input[type=checkbox]");
        if (checkAll.count() > 0 && !checkAll.first().isChecked()) {
            checkAll.first().check();
            pm.settle(page);
        }
        drawer.locator("button")
                .filter(new Locator.FilterOptions().setHasText(BTN_SAVE_CLOSE)).first().click();
        // 保存后竞态探测：抽屉关闭（成功）vs 抽屉内红字（服务端校验失败，如 pk 未填）。
        // 红字时立即抛错带红字原文（不做 LLM 重填——pk 多选控件重填复杂度高）；
        // 关闭成功的判据仍是抽屉消失（nz-drawer 关闭动画后 DOM 残留，以 :visible 为准）
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            Locator drawerErr = drawer.locator(":visible" + SEL_FIELD_ERROR);
            if (drawerErr.count() > 0) {
                List<FieldError> errs = collectFieldErrors(drawer);
                LOG.info("drawer save rejected with {} field error(s): {}", errs.size(), errs);
                throw new IllegalStateException("drawer save rejected: " + errs);
            }
            if (page.locator(SEL_DRAWER_VISIBLE).count() == 0) {
                return;
            }
            page.waitForTimeout(500);
        }
        throw new IllegalStateException("drawer did not close within 60s after " + BTN_SAVE_CLOSE);
    }

    /**
     * 抽屉 base 页填 pk/同步列后点工具条「下一步」进 transformer 配置页（不跳过）。
     * pk/同步列逻辑与 {@link #closeDrawerWithSave} 一致，但保存动作走 createStepNext
     * （postPayload.skip=false），后续由 transformer 页「保存&关闭」收尾。
     * 返回抽屉 Locator（transformer 页对象继续在此作用域内操作）。
     */
    public Locator openDrawerBaseNext(String pkCols) {
        Locator drawer = page.locator(SEL_DRAWER_CONTENT).first();
        if (pkCols != null && !pkCols.isEmpty()) {
            Locator pkCtl = drawer.locator("[data-testid='primaryKeys']");
            if (pkCtl.count() == 0) {
                pkCtl = drawer.locator(SEL_FORM_ITEM)
                        .filter(new Locator.FilterOptions().setHasText(LBL_PK))
                        .locator(".ant-select");
            }
            Locator ctl = pkCtl.first();
            ctl.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(15000));
            for (String pk : pkCols.split(",")) {
                for (int attempt = 1; attempt <= 4; attempt++) {
                    try {
                        ctl.locator(SEL_SELECT_SELECTOR).click();
                        page.locator(SEL_SELECT_DROPDOWN_VISIBLE).first().waitFor(
                                new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(10000));
                        Locator searchInput = ctl.locator(SEL_SELECT_SEARCH_INPUT).first();
                        searchInput.fill(pk);
                        page.waitForTimeout(800);
                        Locator option = page.locator(SEL_SELECT_DROPDOWN_VISIBLE + " " + SEL_SELECT_OPTION)
                                .getByText(pk, new Locator.GetByTextOptions().setExact(true))
                                .first();
                        option.waitFor(new Locator.WaitForOptions()
                                .setState(WaitForSelectorState.VISIBLE).setTimeout(8000));
                        option.click();
                        Locator selectedTag = ctl.locator(SEL_SELECT_ITEM_TAG)
                                .filter(new Locator.FilterOptions().setHasText(pk));
                        selectedTag.first().waitFor(new Locator.WaitForOptions()
                                .setState(WaitForSelectorState.VISIBLE).setTimeout(4000));
                        break;
                    } catch (Exception e) {
                        LOG.warn("[openDrawerBaseNext] pk option retry {} for {}: {}",
                                attempt, pk, e.getMessage().split("\n")[0]);
                        page.waitForTimeout(600);
                        if (attempt == 4) {
                            throw new IllegalStateException("pk option [" + pk + "] not selectable after retries", e);
                        }
                    }
                }
            }
            page.keyboard().press("Escape");
            page.waitForTimeout(300);
        }
        Locator checkAll = drawer.locator(SEL_FORM_ITEM)
                .filter(new Locator.FilterOptions().setHasText(LBL_SYNC_COLS))
                .locator("label")
                .filter(new Locator.FilterOptions().setHasText(LBL_SELECT_ALL))
                .locator("input[type=checkbox]");
        if (checkAll.count() > 0 && !checkAll.first().isChecked()) {
            checkAll.first().check();
            pm.settle(page);
        }
        // 工具条「下一步」（保存 base 配置、skip=false）→ 进 transformer 页。
        // 注意：与主流程 next-step 同 testid，scope 限抽屉
        drawer.locator(SEL_NEXT_STEP_BTN).first().click();
        // transformer 页标志：tis-plugins 表单 + transformer-rules 组件渲染
        drawer.locator("transformer-rules").first().waitFor(
                new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED).setTimeout(30000));
        pm.settle(page);
        return drawer;
    }

    // ---------- step7：确认创建 ----------

    /** 点击「创建」并处理可能弹出的确认模态 */
    public void confirmCreate() {
        LOG.debug("confirm create pipeline");
        page.locator("button")
                .filter(new Locator.FilterOptions().setHasText(BTN_CREATE)).first().click();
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
