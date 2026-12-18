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

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.WaitForSelectorState;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * step4 抽屉 transformer 配置页（TableTransformerComponent）页面对象。
 *
 * <p>UI 结构（tis-console 源码 + 探针核实）：
 * <ul>
 *   <li>工具条「保存&关闭」（createStepNext → transformerSavePlugin）收尾整个抽屉；</li>
 *   <li><code>transformer-rules</code> 组件：规则表格——「添加」按钮加行，行内
 *       <code>tis-plugin-add-btn</code>（extendPoint=UDFDefinition，多 descriptor 下拉按
 *       displayName 选）弹「设置 &lt;displayName&gt;」模态（tis-plugins 表单），
 *       模态保存后规则行回显；</li>
 *   <li>UDF 模态内 <code>to</code> 字段渲染为 <code>jdbc-type-props</code>（单值形态），
 *       内嵌第二个 <code>tis-plugin-add-btn</code>（extendPoint=TargetColumn：
 *       Virtual Column=虚拟列名 INPUTTEXT / Target Column=已有列 ENUM）——点击弹
 *       <b>嵌套模态</b>（与 UDF 模态堆叠，取 <code>:visible</code> 的 last()），
 *       填 name 保存后回填。</li>
 * </ul>
 * 表单填写复用 {@link FormFiller#fillOne}；模态红字探测与 DataxAddPage 同款 DOM。
 */
public class TransformerDrawerPage {

    private static final Logger LOG = LoggerFactory.getLogger(TransformerDrawerPage.class);

    // ---------- 页面结构常量（transformer-rules / jdbc-type-props DOM 约定） ----------

    /** 规则表格组件 */
    private static final String SEL_RULES = "transformer-rules";
    /** 添加规则行按钮文案 */
    private static final String BTN_ADD_RULE = "添加";
    /** UDF 类型 / 目标列类型下拉菜单项 */
    private static final String SEL_DROPDOWN_MENU_ITEM = ".ant-dropdown-menu-item";
    /** 嵌套模态：虚拟列类型菜单项 */
    private static final String MENU_VIRTUAL_COLUMN = "Virtual Column";
    /** 嵌套模态：已有列类型菜单项 */
    private static final String MENU_EXIST_COLUMN = "Target Column";
    /** 添加按钮容器（ tis-plugin-add-btn，与 DsManagerPage 同款） */
    private static final String SEL_ADD_BTN_HOST = "tis-plugin-add-btn";
    /** 模态（堆叠时 :visible 的 last() 为最上层） */
    private static final String SEL_MODAL_VISIBLE = ".ant-modal-content:visible";
    private static final String SEL_MODAL_TITLE = ".ant-modal-title";
    /** 模态保存按钮 */
    private static final String BTN_SAVE = "保存";
    /** 抽屉收尾按钮（transformer 页工具条） */
    private static final String BTN_SAVE_CLOSE = "保存&关闭";
    /** 表单校验红字（与 DataxAddPage 同款 DOM） */
    private static final String SEL_FIELD_ERROR = ".ant-form-item-explain-error";
    /** UDF 模态 to 字段（jdbc-type-props 宿主） */
    private static final String SEL_TO_CONTROL = "[data-testid='to']";
    /** 嵌套模态内虚拟列名输入 key */
    private static final String F_NAME = "name";
    /** UDF 模态 to 字段（目标列声明：对象=虚拟列 / 字符串=已有列） */
    private static final String KEY_TO = "to";
    /** 模态/抽屉探测超时 */
    private static final long MODAL_TIMEOUT_MS = 30_000;
    private static final long SAVE_PROBE_TIMEOUT_MS = 60_000;

    private final Page page;
    private final PlaywrightManager pm;
    private final FormFiller filler;

    public TransformerDrawerPage(Page page, PlaywrightManager pm) {
        this.page = page;
        this.pm = pm;
        this.filler = new FormFiller(page, pm);
    }

    /**
     * 在 transformer 配置页按 case 声明逐个配置 UDF 并保存收尾。
     *
     * @param drawer          抽屉 Locator（由 {@link DataxAddPage#openDrawerBaseNext} 返回）
     * @param transformerDecl case.json step4.transformer 声明（skip=false + udfs[]）
     */
    public void configTransformer(Locator drawer, JSONObject transformerDecl) {
        JSONArray udfs = transformerDecl.getJSONArray("udfs");
        if (udfs == null || udfs.isEmpty()) {
            throw new IllegalStateException("transformer.skip=false but udfs empty");
        }
        LOG.info("config {} transformer rule(s)", udfs.size());
        for (int i = 0; i < udfs.size(); i++) {
            JSONObject udf = udfs.getJSONObject(i);
            addUdfRule(udf.getString("displayName"), udf.getJSONObject("fields"));
        }
        // 页面工具条「保存&关闭」收尾 → 抽屉关闭 vs 红字竞态
        Locator saveClose = drawer.locator("button")
                .filter(new Locator.FilterOptions().setHasText(BTN_SAVE_CLOSE)).first();
        saveClose.click();
        long deadline = System.currentTimeMillis() + SAVE_PROBE_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            Locator drawerErr = drawer.locator(":visible" + SEL_FIELD_ERROR);
            if (drawerErr.count() > 0) {
                throw new IllegalStateException("transformer page save rejected: "
                        + drawerErr.first().innerText().trim());
            }
            // 规则行空 UDF（udfError）以 ant-form-item-has-error 标记（如「必须填写」）
            if (drawer.locator(SEL_RULES + " .ant-form-item-has-error").count() > 0) {
                throw new IllegalStateException("transformer rules contain unfilled UDF row"
                        + " (必须填写) — every added rule must have a UDF configured");
            }
            if (page.locator(DataxAddPage.SEL_DRAWER_VISIBLE).count() == 0) {
                LOG.info("transformer configured, drawer closed");
                pm.settle(page);
                return;
            }
            page.waitForTimeout(500);
        }
        throw new IllegalStateException("drawer did not close within "
                + SAVE_PROBE_TIMEOUT_MS + "ms after transformer save");
    }

    /**
     * 加一条规则行 → 选 UDF 类型 → 填模态（含 to 嵌套模态）→ 模态保存。
     * <p>plugin-add-btn 定位限定<b>最后一行</b>（tbody tr:last-child）——多行规则时
     * 跨行 nth() 会命中前几行的按钮（首轮实测踩坑：第二个 UDF 覆盖了第一行配置）。
     */
    private void addUdfRule(String displayName, JSONObject fields) {
        LOG.info("add transformer rule: {}", displayName);
        // 1. 添加规则行
        page.locator(SEL_RULES).first().locator("button")
                .filter(new Locator.FilterOptions().setHasText(BTN_ADD_RULE)).first().click();
        page.waitForTimeout(1000);
        // 2. 最后一行的 plugin-add-btn 选 UDF 类型（多 descriptor 走下拉）
        Locator btnGroup = page.locator(SEL_RULES + " tbody tr:last-child " + SEL_ADD_BTN_HOST
                + " nz-button-group button");
        btnGroup.first().waitFor(new Locator.WaitForOptions()
                .setState(WaitForSelectorState.VISIBLE).setTimeout(MODAL_TIMEOUT_MS));
        btnGroup.nth(1).click();
        Locator item = page.locator(SEL_DROPDOWN_MENU_ITEM)
                .filter(new Locator.FilterOptions().setHasText(displayName)).first();
        item.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(10000));
        item.click();
        pm.settle(page);

        // 3. UDF 模态（最上层）填字段：to 特殊处理（嵌套 TargetColumn 模态），其余走 fillOne。
        //    to 双形态：对象 {name: 虚拟列名}（Virtual Column）/ 字符串（Target Column 选已有列）
        Locator udfModal = topModal();
        udfModal.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(MODAL_TIMEOUT_MS));
        String toExistCol = null;
        JSONObject toVirtual = null;
        Object toDecl = fields.get(KEY_TO);
        if (toDecl instanceof JSONObject) {
            toVirtual = (JSONObject) toDecl;
        } else if (toDecl instanceof String s2 && !s2.isEmpty()) {
            toExistCol = s2;
        }
        for (String key : fields.keySet()) {
            if (KEY_TO.equals(key)) {
                continue;
            }
            try {
                filler.fillOne(fields.get(key), key, udfModal);
            } catch (Exception ex) {
                throw new RuntimeException("fill udf modal field [" + key + "] fail: "
                        + ex.getMessage().split("\n")[0], ex);
            }
        }
        if (toVirtual != null) {
            fillToField(udfModal, toVirtual);
        } else if (toExistCol != null) {
            fillToExistColumn(udfModal, toExistCol);
        }

        // 4. UDF 模态保存 → 关闭（红字即抛）
        udfModal.locator("button")
                .filter(new Locator.FilterOptions().setHasText(BTN_SAVE)).first().click();
        long deadline = System.currentTimeMillis() + SAVE_PROBE_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (!udfModal.isVisible()) {
                LOG.info("udf rule [{}] saved", displayName);
                pm.settle(page);
                return;
            }
            Locator errors = udfModal.locator(":visible" + SEL_FIELD_ERROR);
            if (errors.count() > 0) {
                throw new IllegalStateException("udf modal [" + displayName + "] rejected: "
                        + errors.first().innerText().trim());
            }
            page.waitForTimeout(500);
        }
        throw new IllegalStateException("udf modal [" + displayName + "] did not close within "
                + SAVE_PROBE_TIMEOUT_MS + "ms after save");
    }

    /**
     * to 字段：jdbc-type-props 内 plugin-add-btn → 目标列类型下拉（Virtual Column/Target Column）
     * → 嵌套模态填 name → 保存。case 声明形态：
     * <ul>
     *   <li>{@code to:{name:"varchar_c_copy"}} → Virtual Column（新建虚拟列）；</li>
     *   <li>{@code to:"varchar_c"}（字符串）→ Target Column（选已有列）。</li>
     * </ul>
     */
    private void fillToField(Locator udfModal, JSONObject to) {
        String targetName = to.getString(F_NAME);
        if (StringUtils.isEmpty(targetName)) {
            throw new IllegalStateException("to.name (virtual column) required");
        }
        fillToVirtualColumn(udfModal, targetName);
    }

    /** to 选已有列（Target Column 下拉 → ENUM 选列名，选项文本「列名 类型」回退匹配） */
    private void fillToExistColumn(Locator udfModal, String existCol) {
        Locator toCtl = udfModal.locator(SEL_TO_CONTROL).first();
        Locator addBtn = toCtl.locator(SEL_ADD_BTN_HOST + " nz-button-group button");
        addBtn.first().waitFor(new Locator.WaitForOptions()
                .setState(WaitForSelectorState.VISIBLE).setTimeout(MODAL_TIMEOUT_MS));
        addBtn.nth(1).click();
        Locator item = page.locator(SEL_DROPDOWN_MENU_ITEM)
                .filter(new Locator.FilterOptions().setHasText(MENU_EXIST_COLUMN)).first();
        item.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(10000));
        item.click();
        pm.settle(page);
        Locator nested = topModal();
        nested.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(MODAL_TIMEOUT_MS));
        filler.selectByLabel(F_NAME, existCol, nested);
        nested.locator("button")
                .filter(new Locator.FilterOptions().setHasText(BTN_SAVE)).first().click();
        awaitNestedClose(nested);
    }

    /** to 建虚拟列（Virtual Column 下拉 → INPUTTEXT 填虚拟列名） */
    private void fillToVirtualColumn(Locator udfModal, String virtualName) {
        Locator toCtl = udfModal.locator(SEL_TO_CONTROL).first();
        Locator addBtn = toCtl.locator(SEL_ADD_BTN_HOST + " nz-button-group button");
        addBtn.first().waitFor(new Locator.WaitForOptions()
                .setState(WaitForSelectorState.VISIBLE).setTimeout(MODAL_TIMEOUT_MS));
        addBtn.nth(1).click();
        Locator item = page.locator(SEL_DROPDOWN_MENU_ITEM)
                .filter(new Locator.FilterOptions().setHasText(MENU_VIRTUAL_COLUMN)).first();
        item.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(10000));
        item.click();
        pm.settle(page);
        Locator nested = topModal();
        nested.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(MODAL_TIMEOUT_MS));
        filler.fillText(F_NAME, virtualName, nested);
        awaitNestedClose(nested);
    }

    /** 嵌套模态保存 → 等模态层数回落（红字即抛） */
    private void awaitNestedClose(Locator nested) {
        nested.locator("button")
                .filter(new Locator.FilterOptions().setHasText(BTN_SAVE)).first().click();
        long deadline = System.currentTimeMillis() + SAVE_PROBE_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (page.locator(SEL_MODAL_VISIBLE).count() < 2) {
                LOG.info("nested target-column modal saved");
                pm.settle(page);
                return;
            }
            Locator errors = nested.locator(":visible" + SEL_FIELD_ERROR);
            if (errors.count() > 0) {
                throw new IllegalStateException("target column modal rejected: "
                        + errors.first().innerText().trim());
            }
            page.waitForTimeout(500);
        }
        throw new IllegalStateException("target column modal did not close within "
                + SAVE_PROBE_TIMEOUT_MS + "ms after save");
    }

    /** 当前最上层可见模态（堆叠模态取 last） */
    private Locator topModal() {
        return page.locator(SEL_MODAL_VISIBLE).last();
    }
}
