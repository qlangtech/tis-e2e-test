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
import com.microsoft.playwright.options.AriaRole;

/**
 * M4：表单填写引擎。基于 tis-console 动态表单的 data-testid 约定
 * （行级 key_item、控件级 key，见 tis-console/src/common/plugin/item-prop-val.component.ts）。
 *
 * <p>填写顺序严格按 case fields 的声明顺序；每次 fill 后统一 settle
 * （等网络静默 + nz-spin 消失 + 300ms），防 valueChangePipe 级联清值。
 */
public class FormFiller {

    private final Page page;
    private final PlaywrightManager pm;

    public FormFiller(Page page, PlaywrightManager pm) {
        this.page = page;
        this.pm = pm;
    }

    // ---------- 按 data-testid 定位 ----------

    /** 字段行（nz-form-item），scope 可为插件 item-block 或 page */
    public Locator fieldRow(String key, Locator scope) {
        return (scope == null ? page.locator("body") : scope).locator("[data-testid='" + key + "_item']");
    }

    /** 控件本体 */
    public Locator control(String key, Locator scope) {
        return (scope == null ? page.locator("body") : scope).locator("[data-testid='" + key + "']");
    }

    // ---------- 值类型分派 ----------

    /**
     * 判断控件是否为下拉选择（nz-select 系：enum-icon-select / plugin-impl-select 等）。
     * String 值在 runner 侧无类型标记，靠控件形态自动分派 text / select。
     */
    public boolean isSelect(String key, Locator scope) {
        return control(key, scope).locator(".ant-select-selector").count() > 0;
    }

    public void fillText(String key, String val, Locator scope) {
        Locator ctl = control(key, scope);
        ctl.waitFor(new Locator.WaitForOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.VISIBLE)
                .setTimeout(15000));
        ctl.fill(val);
        pm.settle(page);
    }

    public void fillNumber(String key, Number val, Locator scope) {
        Locator ctl = control(key, scope);
        ctl.waitFor(new Locator.WaitForOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.VISIBLE)
                .setTimeout(15000));
        // nz-input-number 内部是 input[type=text]
        ctl.locator("input").fill(String.valueOf(val));
        // blur 触发 onChange
        ctl.locator("input").blur();
        pm.settle(page);
    }

    public void fillBool(String key, boolean val, Locator scope) {
        Locator ctl = control(key, scope);
        ctl.waitFor(new Locator.WaitForOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.VISIBLE)
                .setTimeout(15000));
        boolean checked = "true".equals(ctl.getAttribute("aria-checked"));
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
        Locator ctl = control(key, scope);
        openDropdown(key, scope);
        // nz-select 搜索 input 在选择器内部（非 dropdown overlay），输入让本地过滤收窄候选
        Locator searchInput = ctl.locator("input.ant-select-selection-search-input").first();
        try {
            searchInput.fill(label, new Locator.FillOptions().setTimeout(3000));
            page.waitForTimeout(800);
        } catch (Exception ignore) {
            // 非 searchable select，退回全量列表滚动查找
        }
        // 精确文本匹配（1.32.0 FilterOptions 无 setExact，用 get_by_text exact）
        Locator dropdown = page.locator(".ant-select-dropdown:visible").first();
        Locator option = dropdown.locator(".ant-select-item-option")
                .getByText(label, new Locator.GetByTextOptions().setExact(true))
                .first();
        option.waitFor(new Locator.WaitForOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.VISIBLE)
                .setTimeout(10000));
        option.click();
        pm.settle(page);
    }

    /**
     * SELECTABLE 下拉（如 dbName 引用数据源实例）：同 enum，按实例名点选
     */
    public void selectOption(String key, String optionLabel, Locator scope) {
        selectByLabel(key, optionLabel, scope);
    }

    private void openDropdown(String key, Locator scope) {
        Locator ctl = control(key, scope);
        ctl.waitFor(new Locator.WaitForOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.VISIBLE)
                .setTimeout(15000));
        // nz-select 选择器区域
        ctl.locator(".ant-select-selector").click();
        // dropdown 出现于 body overlay
        page.locator(".ant-select-dropdown:visible")
                .first()
                .waitFor(new Locator.WaitForOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.VISIBLE)
                        .setTimeout(10000));
    }

    // ---------- 多态 describable 子表单 ----------

    /**
     * 在 scope 内选中子插件 impl（data-testid=key_plugin_impl_select 或 key_plugin_impl_switch）。
     * 选完 impl 后返回子表单 scope（在原 scope 内继续按 key 填写）。
     */
    public Locator selectNestedImpl(String key, String implSimpleOrFqcn, Locator scope) {
        // switch 模式（off/on 布尔切换）与 select 模式两种
        Locator implSwitch = control(key + "_plugin_impl_switch", scope);
        if (implSwitch.count() > 0) {
            implSwitch.first().click();
            pm.settle(page);
            return scope;
        }
        Locator implSelect = control(key + "_plugin_impl_select", scope);
        if (implSelect.count() == 0) {
            // 默认展开已选定 impl，无选择器
            return scope;
        }
        String simpleName = implSimpleOrFqcn.substring(implSimpleOrFqcn.lastIndexOf('.') + 1);
        openDropdown(key + "_plugin_impl_select", scope);
        Locator option = page.locator(".ant-select-dropdown:visible .ant-select-item-option")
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
