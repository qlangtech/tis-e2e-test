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

/**
 * M4：表单填写引擎。基于 tis-console 动态表单的 data-testid 约定
 * （行级 key_item、控件级 key，见 tis-console/src/common/plugin/item-prop-val.component.ts）。
 *
 * <p>填写顺序严格按 case fields 的声明顺序；每次 fill 后统一 settle
 * （等网络静默 + nz-spin 消失 + 300ms），防 valueChangePipe 级联清值。
 */
public class FormFiller {

    private static final Logger LOG = LoggerFactory.getLogger(FormFiller.class);

    // ---------- 选择器 / 属性常量（tis-console 动态表单 DOM 约定） ----------

    /** body 定位根（scope 为 null 时的默认查找范围） */
    private static final String SEL_BODY = "body";
    /** data-testid 选择器前缀 / 行级后缀（tis-console 约定：控件级 key、行级 key_item） */
    private static final String TESTID_PREFIX = "[data-testid='";
    private static final String TESTID_SUFFIX = "']";
    private static final String TESTID_ROW_SUFFIX = "_item']";
    /** nz-select 选择器区域 */
    private static final String SEL_SELECT_SELECTOR = ".ant-select-selector";
    /** nz-select dropdown overlay（渲染在 body 级） */
    private static final String SEL_SELECT_DROPDOWN_VISIBLE = ".ant-select-dropdown:visible";
    private static final String SEL_SELECT_OPTION = ".ant-select-item-option";
    /** nz-select 内部搜索框 */
    private static final String SEL_SELECT_SEARCH_INPUT = "input.ant-select-selection-search-input";
    /** nz-switch 选中态 class（ng-zorro 不渲染 aria-checked，状态由 class 表达） */
    private static final String CLS_SWITCH_CHECKED = "ant-switch-checked";
    /** nz-radio-group 形态（ENUM flat_single_choice/flow） */
    private static final String SEL_RADIO_GROUP = "nz-radio-group, .ant-radio-group";
    /** nz-switch 形态（ENUM bool_mode） */
    private static final String SEL_SWITCH = "button.ant-switch";
    /** describable 子插件 impl 选择/切换控件的后缀 */
    private static final String SUFFIX_PLUGIN_IMPL_SELECT = "_plugin_impl_select";
    private static final String SUFFIX_PLUGIN_IMPL_SWITCH = "_plugin_impl_switch";

    private final Page page;
    private final PlaywrightManager pm;

    public FormFiller(Page page, PlaywrightManager pm) {
        this.page = page;
        this.pm = pm;
    }

    // ---------- 按 data-testid 定位 ----------

    /** 字段行（nz-form-item），scope 可为插件 item-block 或 page */
    public Locator fieldRow(String key, Locator scope) {
        return rootOf(scope).locator(TESTID_PREFIX + key + TESTID_ROW_SUFFIX);
    }

    /** 控件本体 */
    public Locator control(String key, Locator scope) {
        return rootOf(scope).locator(TESTID_PREFIX + key + TESTID_SUFFIX);
    }

    private Locator rootOf(Locator scope) {
        return scope == null ? page.locator(SEL_BODY) : scope;
    }

    // ---------- 值类型分派 ----------

    /**
     * 判断控件是否为下拉选择（nz-select 系：enum-icon-select / plugin-impl-select 等）。
     * String 值在 runner 侧无类型标记，靠控件形态自动分派 text / select。
     */
    public boolean isSelect(String key, Locator scope) {
        return control(key, scope).locator(SEL_SELECT_SELECTOR).count() > 0;
    }

    public void fillText(String key, String val, Locator scope) {
        LOG.debug("fill text [{}]={}", key, val);
        Locator ctl = control(key, scope);
        ctl.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE)
                .setTimeout(15000));
        ctl.fill(val);
        pm.settle(page);
    }

    public void fillNumber(String key, Number val, Locator scope) {
        LOG.debug("fill number [{}]={}", key, val);
        Locator ctl = control(key, scope);
        ctl.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE)
                .setTimeout(15000));
        // nz-input-number 内部是 input[type=text]
        ctl.locator("input").fill(String.valueOf(val));
        // blur 触发 onChange
        ctl.locator("input").blur();
        pm.settle(page);
    }

    public void fillBool(String key, boolean val, Locator scope) {
        LOG.debug("fill bool [{}]={}", key, val);
        Locator ctl = control(key, scope);
        ctl.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE)
                .setTimeout(15000));
        // ng-zorro nz-switch 不渲染 aria-checked，选中态由 class 表达（ant-switch-checked）
        boolean checked = Boolean.TRUE.equals(ctl.evaluate(
                "e => e.classList.contains('" + CLS_SWITCH_CHECKED + "')"));
        if (checked != val) {
            ctl.click();
        }
        pm.settle(page);
    }

    /**
     * enum 下拉：enum-icon-select 内部 nz-select（nzShowSearch），选项渲染在 body 级
     * .ant-select-dropdown overlay。先在下拉搜索框输入 label 让 nz-select 本地过滤，
     * 再点选精确匹配项（子串 filter 会被 "order" 误命中 "order3"）。
     */
    public void selectByLabel(String key, String label, Locator scope) {
        LOG.debug("select [{}] by label: {}", key, label);
        Locator ctl = control(key, scope);
        openDropdown(key, scope);
        // nz-select 搜索 input 在选择器内部（非 dropdown overlay），输入让本地过滤收窄候选
        Locator searchInput = ctl.locator(SEL_SELECT_SEARCH_INPUT).first();
        try {
            searchInput.fill(label, new Locator.FillOptions().setTimeout(3000));
            page.waitForTimeout(800);
        } catch (Exception ignore) {
            // 非 searchable select，退回全量列表滚动查找
        }
        // 精确文本匹配（1.32.0 FilterOptions 无 setExact，用 get_by_text exact）；
        // 次选：枚举选项 label 与 val 可能不同形（如 encode val="utf8" label="UTF-8"），
        // 精确匹配失败时回退大小写不敏感匹配（getByText 默认大小写不敏感、非 exact）
        Locator dropdown = page.locator(SEL_SELECT_DROPDOWN_VISIBLE).first();
        Locator option = dropdown.locator(SEL_SELECT_OPTION)
                .getByText(label, new Locator.GetByTextOptions().setExact(true))
                .first();
        try {
            option.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE)
                    .setTimeout(4000));
        } catch (Exception exactMiss) {
            LOG.debug("exact label [{}] miss, fallback to case-insensitive match", label);
            option = dropdown.locator(SEL_SELECT_OPTION)
                    .getByText(label, new Locator.GetByTextOptions().setExact(false))
                    .first();
            option.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE)
                    .setTimeout(6000));
        }
        option.click();
        pm.settle(page);
    }

    /**
     * SELECTABLE 下拉（如 dbName 引用数据源实例）：同 enum，按实例名点选
     */
    public void selectOption(String key, String optionLabel, Locator scope) {
        selectByLabel(key, optionLabel, scope);
    }

    /**
     * nz-radio-group（ENUM 的 flat_single_choice / flow enumMode 渲染形态）：
     * 控件内 label 文本精确匹配 → 点击对应 radio。
     */
    public void selectRadio(String key, String label, Locator scope) {
        LOG.debug("select radio [{}] by label: {}", key, label);
        Locator ctl = control(key, scope);
        ctl.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE)
                .setTimeout(15000));
        Locator radio = ctl.locator("label")
                .filter(new Locator.FilterOptions().setHasText(label)).first();
        radio.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE)
                .setTimeout(10000));
        radio.click();
        pm.settle(page);
    }

    /** nz-radio-group 形态判定（ENUM flat_single_choice/flow） */
    public boolean isRadioGroup(String key, Locator scope) {
        return control(key, scope).locator(SEL_RADIO_GROUP).count() > 0;
    }

    // ---------- 统一分派入口 ----------

    /**
     * 按值类型 + 控件形态分派填写（CaseRunner.fillOne 的逻辑下沉，全工程唯一入口）。
     * <ul>
     *   <li>Boolean → fillBool（nz-switch，class 判定选中态）；</li>
     *   <li>Number → fillNumber（nz-input-number 内部 input）；</li>
     *   <li>String → nz-select（isSelect）→ selectByLabel；nz-radio-group → selectRadio；
     *       其余（nz-switch 的 bool_mode String 值 "true"/"false" 归一、原生 input/textarea）→ fillText；</li>
     * </ul>
     * DATE/DateTime/MULTI_SELECTABLE/codemirror/Color/MULTI_DESCRIBLE 等复杂控件
     * 当前不支持——命中时抛 IllegalStateException（fail-loud，提示扩展 FormFiller）。
     */
    public void fillOne(Object val, String key, Locator scope) {
        if (val instanceof Boolean) {
            fillBool(key, (Boolean) val, scope);
        } else if (val instanceof Number) {
            fillNumber(key, (Number) val, scope);
        } else if (val instanceof String) {
            String s = (String) val;
            if (isSelect(key, scope)) {
                // bool_mode 是 nz-switch 不是 nz-select；isSelect 判定 .ant-select-selector 不会命中它
                selectByLabel(key, s, scope);
            } else if (isRadioGroup(key, scope)) {
                selectRadio(key, s, scope);
            } else if (isSwitch(key, scope)) {
                fillBool(key, Boolean.parseBoolean(s.trim()), scope);
            } else {
                fillText(key, s, scope);
            }
        } else {
            throw new IllegalStateException("unsupported field value type for [" + key + "]: "
                    + (val == null ? "null" : val.getClass().getName())
                    + " — if the form control is a complex editor (DATE/DateTime/MULTI_SELECTABLE/"
                    + "codemirror/Color/MULTI_DESCRIBLE), extend FormFiller");
        }
    }

    /** nz-switch 形态判定（ENUM bool_mode） */
    public boolean isSwitch(String key, Locator scope) {
        return control(key, scope).locator(SEL_SWITCH).count() > 0;
    }

    private void openDropdown(String key, Locator scope) {
        Locator ctl = control(key, scope);
        ctl.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE)
                .setTimeout(15000));
        // nz-select 选择器区域
        ctl.locator(SEL_SELECT_SELECTOR).click();
        // dropdown 出现于 body overlay
        page.locator(SEL_SELECT_DROPDOWN_VISIBLE)
                .first()
                .waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE)
                        .setTimeout(10000));
    }

    // ---------- 多态 describable 子表单 ----------

    /**
     * 在 scope 内选中子插件 impl（data-testid=key_plugin_impl_select 或 key_plugin_impl_switch）。
     * 选完 impl 后返回子表单 scope（在原 scope 内继续按 key 填写）。
     */
    public Locator selectNestedImpl(String key, String implSimpleOrFqcn, Locator scope) {
        // switch 模式（off/on 布尔切换）与 select 模式两种
        Locator implSwitch = control(key + SUFFIX_PLUGIN_IMPL_SWITCH, scope);
        if (implSwitch.count() > 0) {
            implSwitch.first().click();
            pm.settle(page);
            return scope;
        }
        Locator implSelect = control(key + SUFFIX_PLUGIN_IMPL_SELECT, scope);
        if (implSelect.count() == 0) {
            // 默认展开已选定 impl，无选择器
            return scope;
        }
        String simpleName = implSimpleOrFqcn.substring(implSimpleOrFqcn.lastIndexOf('.') + 1);
        openDropdown(key + SUFFIX_PLUGIN_IMPL_SELECT, scope);
        Locator option = page.locator(SEL_SELECT_DROPDOWN_VISIBLE + " " + SEL_SELECT_OPTION)
                .filter(new Locator.FilterOptions().setHasText(simpleName))
                .first();
        option.click();
        pm.settle(page);
        return scope;
    }

    /** 按 label 查找 checkbox 组中选项并勾选 */
    public void checkByLabel(String key, String label, Locator scope) {
        Locator row = fieldRow(key, scope);
        Locator cb = row.locator("label")
                .filter(new Locator.FilterOptions().setHasText(label))
                .locator("input[type=checkbox]");
        if (!cb.isChecked()) {
            cb.check();
        }
        pm.settle(page);
    }
}
