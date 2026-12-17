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

import java.util.Map;

/**
 * 数据源创建页面对象：
 * <ul>
 *   <li><b>creator-router 入口（主路径）</b>：dataxadd 表单字段旁的「配置/添加」下拉助手
 *       （tis-console <code>creator-router.component.ts</code>）——<code>[data-testid='&lt;key&gt;_create_router']</code>
 *       触发菜单，<code>[data-testid='&lt;key&gt;_create_router_add']</code> 按 displayName 选择后
 *       弹 PluginsComponent 创建模态（标题「添加&lt;displayName&gt;」）。不跳页，在 dataxadd 步骤内完成；</li>
 *   <li><b>/offline/ds 管理页（回退路径）</b>：<code>tis-plugin-add-btn</code> 添加按钮 → 下拉选 displayName
 *       → 同一创建模态。</li>
 * </ul>
 * 两条路径共用同一模态表单（tis-plugins 动态表单，data-testid 约定同 dataxadd）与保存探测逻辑
 * （模态关闭=成功 vs 表单红字 <code>.ant-form-item-explain-error</code>=校验失败）。
 */
public class DsManagerPage {

    private static final Logger LOG = LoggerFactory.getLogger(DsManagerPage.class);

    // ---------- 页面结构常量 ----------

    /** 数据源管理页路由（回退入口） */
    public static final String PATH_DS_MANAGER = "/offline/ds";
    /** creator-router 按钮/菜单项 testid 模板（%s = 字段 key） */
    private static final String TESTID_CREATE_ROUTER = "%s_create_router";
    private static final String TESTID_CREATE_ROUTER_ADD = "%s_create_router_add";
    /** creator-router 下拉浮层（CDK 渲染到 body） */
    private static final String SEL_ROUTER_OVERLAY = ".tis-router-menu-overlay";
    /** 已建实例树（/offline/ds） */
    private static final String SEL_INSTANCE_TREE = "#ds-tree";
    /** 添加数据源按钮容器（tis-plugin-add-btn；按钮形态随 descriptors 加载状态切换） */
    private static final String SEL_ADD_BTN_HOST = "tis-plugin-add-btn";
    /** 下拉菜单项（displayName 匹配） */
    private static final String SEL_DROPDOWN_MENU_ITEM = ".ant-dropdown-menu-item";
    /** 插件创建模态（nz-modal 内容区，内嵌 tis-plugins 表单） */
    private static final String SEL_MODAL = ".ant-modal-content";
    private static final String SEL_MODAL_VISIBLE = ".ant-modal-content:visible";
    /** 保存按钮（PluginsComponent DEFAULT_SAVE_BTN_LABEL） */
    private static final String BTN_SAVE = "保存";
    /** 表单校验红字（ng-zorro nzErrorTip 渲染，与 DataxAddPage 同款） */
    private static final String SEL_FIELD_ERROR = ".ant-form-item-explain-error";
    /** 等待模态表单渲染 */
    private static final long MODAL_TIMEOUT_MS = 30_000;
    /** 保存后竞态探测总超时 */
    private static final long SAVE_PROBE_TIMEOUT_MS = 60_000;

    private final Page page;
    private final PlaywrightManager pm;
    private final FormFiller filler;

    public DsManagerPage(Page page, PlaywrightManager pm) {
        this.page = page;
        this.pm = pm;
        this.filler = new FormFiller(page, pm);
    }

    public FormFiller getFiller() {
        return this.filler;
    }

    /** creator-router 入口是否存在（dataxadd 字段旁） */
    public boolean hasCreatorRouter(String fieldKey) {
        return page.locator("[data-testid='" + String.format(TESTID_CREATE_ROUTER, fieldKey) + "']").count() > 0;
    }

    /**
     * 经 dataxadd 字段旁的 creator-router 打开 ds 创建模态并保存（主路径，不跳页）。
     *
     * @param fieldKey    ds 引用字段 key（通常 dbName）
     * @param displayName 候选插件展示名（菜单项文本，如 MySQL-V5；来自采集 schema displayName）
     * @param fields      表单字段（data-testid → 值）
     */
    public void createInstanceByCreatorRouter(String fieldKey, String displayName,
                                              Map<String, Object> fields) {
        LOG.info("create ds instance via creator-router: field={}, displayName={}, name={}",
                fieldKey, displayName, fields.get("name"));
        Locator routerBtn = page.locator("[data-testid='" + String.format(TESTID_CREATE_ROUTER, fieldKey) + "']").first();
        routerBtn.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(MODAL_TIMEOUT_MS));
        // trigger 依候选数而定（>5 用 click，否则 hover）——先 hover，菜单未出再 click
        routerBtn.hover();
        Locator addItem = page.locator("[data-testid='" + String.format(TESTID_CREATE_ROUTER_ADD, fieldKey) + "']")
                .filter(new Locator.FilterOptions().setHasText(displayName)).first();
        try {
            addItem.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(2000));
        } catch (Exception hoverMiss) {
            routerBtn.click();
            addItem.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(10000));
        }
        addItem.click();
        awaitModalFillAndSave(fields);
    }

    /** 打开数据源管理页，等数据加载完成（树 spinner 消失 = 树节点与 descriptors 均已就绪） */
    public void open() {
        LOG.info("open ds manager page: {}{}", pm.getBaseUrl(), PATH_DS_MANAGER);
        page.navigate(pm.getBaseUrl() + PATH_DS_MANAGER,
                new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.DOMCONTENTLOADED));
        page.locator(SEL_INSTANCE_TREE).first().waitFor(
                new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED).setTimeout(30000));
        // loadDSWithDesc 异步请求返回后：treeLoad=false（spinner 消失），
        // 同时 datasourceDesc 填充（add 按钮组渲染的前提）——一个等待点覆盖两个依赖
        pm.waitSpinDismiss(page, 30000);
        pm.settle(page);
    }

    /**
     * 通过 /offline/ds 管理页 UI 创建数据源实例（回退路径；模态同 creator-router）。
     *
     * @param displayName 插件下拉项文本（从采集 schema dss/&lt;Impl&gt;.json 的 displayName 读取，如 MySQL-V5）
     * @param fields      表单字段：name/dbName/port/userName/password/host 等（data-testid → 值）
     */
    public void createInstance(String displayName, Map<String, Object> fields) {
        LOG.info("create ds instance via ds manager page: displayName={}, name={}", displayName, fields.get("name"));
        clickAddBtn(displayName);
        awaitModalFillAndSave(fields);
    }

    /** 等创建模态出现 → 填表 → 保存 → 竞态探测（模态关闭=成功 vs 表单红字=失败） */
    private void awaitModalFillAndSave(Map<String, Object> fields) {
        Locator modal = page.locator(SEL_MODAL).first();
        modal.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(MODAL_TIMEOUT_MS));
        modal.locator("tis-plugins").first().waitFor(
                new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED).setTimeout(MODAL_TIMEOUT_MS));
        pm.settle(page);

        fillForm(modal, fields);

        Locator saveBtn = modal.locator("button")
                .filter(new Locator.FilterOptions().setHasText(BTN_SAVE)).first();
        saveBtn.click();
        long deadline = System.currentTimeMillis() + SAVE_PROBE_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (page.locator(SEL_MODAL_VISIBLE).count() == 0) {
                LOG.info("ds instance created: {}", fields.get("name"));
                pm.settle(page);
                return;
            }
            Locator errors = modal.locator(":visible" + SEL_FIELD_ERROR);
            if (errors.count() > 0) {
                String phenomenon = errors.first().innerText().trim();
                throw new IllegalStateException("ds instance form rejected: " + phenomenon);
            }
            page.waitForTimeout(500);
        }
        throw new IllegalStateException("ds instance modal did not close within "
                + SAVE_PROBE_TIMEOUT_MS + "ms after save");
    }

    /**
     * 点击添加按钮并选择插件类型。
     * <p>按钮形态由 descriptors 数据绑定决定（ds 页面 [descriptors]="datasourceDesc"，
     * 非惰性 hover 加载）：open() 已等 loadDSWithDesc 返回（spinner 消失），此时
     * descriptors 已填充、ngSwitch 翻转渲染按钮组。直接点下拉箭头 → 菜单项按 displayName 选择。
     */
    private void clickAddBtn(String displayName) {
        Locator btnGroup = page.locator(SEL_ADD_BTN_HOST + " nz-button-group button");
        btnGroup.first().waitFor(
                new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(30000));
        // 等 getAllDesc 解锁（构造期 disabled，README 已知问题 2 同款）
        long deadline = System.currentTimeMillis() + 30000;
        while (btnGroup.nth(1).isDisabled() && System.currentTimeMillis() < deadline) {
            page.waitForTimeout(500);
        }
        // 多 descriptor：点右侧下拉箭头 → 菜单项精确匹配 displayName
        btnGroup.nth(1).click();
        Locator item = page.locator(SEL_DROPDOWN_MENU_ITEM)
                .filter(new Locator.FilterOptions().setHasText(displayName)).first();
        item.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(10000));
        item.click();
        pm.settle(page);
    }

    /** 模态内动态表单填写（复用 FormFiller.fillOne 公共引擎：值类型+控件形态分派；scope=模态） */
    private void fillForm(Locator modal, Map<String, Object> fields) {

        for (Map.Entry<String, Object> e : fields.entrySet()) {
            String key = e.getKey();
            Object val = e.getValue();
            try {
                filler.fillOne(val, key, modal);
            } catch (Exception ex) {
                throw new RuntimeException("fill ds form field [" + key + "] fail: "
                        + ex.getMessage().split("\n")[0], ex);
            }
        }
    }
}
