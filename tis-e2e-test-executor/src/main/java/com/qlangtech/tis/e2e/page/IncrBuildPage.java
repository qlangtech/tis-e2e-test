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

import com.alibaba.fastjson.JSONObject;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.WaitForSelectorState;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 增量同步页面对象（/x/&lt;pipeline&gt;/incr_build，向导 step0~step2 + running 页）。
 *
 * <p>UI 流（tis-console 源码核实 + 需求文档 27 节）：
 * <ol>
 *   <li>step0 空态页：「创建增量通道」按钮（POST start_incr_sync_channal，校验
 *       reader/writer supportIncr）；</li>
 *   <li>step1 第一阶段（incr-config 表单，TISFlinkCDCStreamFactory）：cluster(Standalone
 *       内嵌 flinkCluster 下拉)、parallelism、checkpoint(CKOn) 等——填显式声明字段、
 *       其余依赖平台默认；「保存&下一步」；</li>
 *   <li>step1 第二阶段（mq + sinkFactory 表单，FlinkCDCMySQLSourceFactory/TISSinkFactory，
 *       字段极少走默认）：「保存&下一步」（serverForward create_incr_sync_channal）；</li>
 *   <li>step2 Stream 脚本确认（只读 codemirror）：点「部署」→ SSE 抽屉（allComplete→finish）
 *       → finish 后进 running 页（dto.state=RUNNING）；</li>
 *   <li>running 页：「操作」tab →「删除增量实例」→ TISService.channelDelete →
 *       successNotify（释放 flink slot）。</li>
 * </ol>
 */
public class IncrBuildPage {

    private static final Logger LOG = LoggerFactory.getLogger(IncrBuildPage.class);

    // ---------- 页面结构常量（incr wizard / running DOM 约定） ----------

    /** 增量页路由模板 */
    public static final String PATH_INCR_BUILD = "/x/%s/incr_build";
    /** step0 创建按钮文案 */
    private static final String BTN_CREATE_CHANNEL = "创建增量通道";
    /** step1 两阶段 / 向导通用「保存&下一步」按钮文案 */
    private static final String BTN_SAVE_NEXT = "保存&下一步";
    /** step2 部署按钮文案 */
    private static final String BTN_DEPLOY = "部署";
    /** running 页删除入口文案（操作 tab 内 control-prompt） */
    private static final String TXT_DELETE_INSTANCE = "删除增量实例";
    /** step1 标志元素：tis-plugins 表单（两阶段都有） */
    private static final String SEL_PLUGINS = "tis-plugins";
    /** running 页标志：实时同步 tabset（nz-tabset） */
    private static final String SEL_RUNNING_TABSET = "nz-tabset";
    /** 操作 tab 标题 */
    private static final String TAB_OPERATIONS = "操作";
    /** 空态页标志 */
    private static final String SEL_EMPTY = "nz-empty";
    /** 表单红字（与 DataxAddPage 同款 DOM） */
    private static final String SEL_FIELD_ERROR = ".ant-form-item-explain-error";
    /** multi-describable 空表单的添加按钮宿主（impl 选择入口） */
    private static final String SEL_PLUGIN_ADD_BTN = "tis-plugin-add-btn";
    /** impl 选择下拉菜单项 */
    private static final String SEL_DROPDOWN_MENU_ITEM = ".ant-dropdown-menu-item";
    /** 通知消息（successNotify） */
    private static final String SEL_MESSAGE = ".ant-message-notice";
    /** 深链导航等待 */
    private static final long NAV_TIMEOUT_MS = 30_000;
    /** 表单切换/保存探测超时 */
    private static final long STEP_TIMEOUT_MS = 30_000;
    /** 部署 SSE 完成等待超时（flink 首次编译打包可能较久） */
    private static final long DEPLOY_TIMEOUT_MS = 300_000;
    /** RUNNING 状态轮询超时 */
    private static final long RUNNING_TIMEOUT_MS = 120_000;

    private final Page page;
    private final PlaywrightManager pm;

    public IncrBuildPage(Page page, PlaywrightManager pm) {
        this.page = page;
        this.pm = pm;
    }

    private String incrUrl(String pipeline) {
        return pm.getBaseUrl() + String.format(PATH_INCR_BUILD, pipeline);
    }

    /** 打开增量页（SPA：DOMCONTENTLOADED，等 spinner 消失） */
    public void open(String pipeline) {
        LOG.info("open incr build page: {}", incrUrl(pipeline));
        page.navigate(incrUrl(pipeline),
                new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.DOMCONTENTLOADED));
        page.waitForTimeout(3000);
        pm.waitSpinDismiss(page, NAV_TIMEOUT_MS);
        pm.settle(page);
    }

    /** 增量通道是否已存在（非空态：running/向导中途都有 tis-plugins 或 tabset 渲染） */
    public boolean hasIncrChannel() {
        boolean empty = page.locator(SEL_EMPTY).count() > 0;
        boolean wizard = page.locator(SEL_PLUGINS).count() > 0;
        boolean running = page.locator(SEL_RUNNING_TABSET).count() > 0;
        // 空态页无通道；向导/running 均为已存在
        boolean exists = !empty || wizard || running;
        LOG.debug("incr channel exists: {} (empty={}, wizard={}, running={})", exists, empty, wizard, running);
        return exists;
    }

    /** 创建增量通道（step0 按钮） */
    private void clickCreateChannel() {
        Locator btn = page.locator("button")
                .filter(new Locator.FilterOptions().setHasText(BTN_CREATE_CHANNEL)).first();
        btn.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(STEP_TIMEOUT_MS));
        btn.click();
        pm.settle(page);
    }

    /**
     * 完整增量通道创建流程：step0 → step1 phase1（incr-config：multi-describable 空表单，
     * 须先点「添加 ∨」选 impl——displayName 见 case 声明——字段才渲染）→ phase2（mq +
     * sinkFactory 同款空表单，各选 impl）→ step2 部署 → RUNNING。
     * 仅填显式声明字段，其余依赖平台默认（历史实例即为默认配置）。
     */
    public void createIncrChannel(String pipeline, JSONObject incrDecl) {
        open(pipeline);
        if (!hasWizardStep0()) {
            throw new IllegalStateException("incr page not at step0 empty state — "
                    + "an incr channel may already exist (teardown first)");
        }
        clickCreateChannel();

        // step1 phase1：incr-config 空表单 → 选 impl（Flink）→ 字段渲染 → 填显式字段
        waitForPluginsForm();
        JSONObject incrConfig = incrDecl.getJSONObject("incrConfig");
        selectPluginImpl(0, requireDisplayName(incrConfig, "incrConfig"));
        if (incrConfig != null) {
            fillFlatFields(incrConfig.getJSONObject("fields"));
        }
        clickSaveNext();

        // step1 phase2：mq + sinkFactory 两个空表单，各选 impl（DOM 顺序 mq 在前）
        waitForPluginsForm();
        JSONObject mq = incrDecl.getJSONObject("mq");
        JSONObject sink = incrDecl.getJSONObject("sink");
        selectPluginImpl(0, requireDisplayName(mq, "mq"));
        fillFlatFields(mq != null ? mq.getJSONObject("fields") : null);
        selectPluginImpl(1, requireDisplayName(sink, "sink"));
        fillFlatFields(sink != null ? sink.getJSONObject("fields") : null);
        clickSaveNext();

        // step2：部署（SSE 抽屉等 finish → running 页）
        clickDeploy();
        awaitRunning();
    }

    private String requireDisplayName(JSONObject section, String sectionName) {
        String displayName = section != null ? section.getString("displayName") : null;
        if (StringUtils.isEmpty(displayName)) {
            throw new IllegalStateException("incr." + sectionName + ".displayName required"
                    + " (multi-describable form needs impl selection)");
        }
        return displayName;
    }

    /**
     * multi-describable 空表单的 impl 选择：第 idx 个 tis-plugin-add-btn 的下拉中
     * 按 displayName 选项点击（选项文本 = 实现 getDisplayName()，如 Flink/Flink-CDC-MySQL/StreamAPI）。
     */
    private void selectPluginImpl(int idx, String displayName) {
        Locator addBtn = page.locator(SEL_PLUGIN_ADD_BTN).nth(idx);
        Locator btnGroup = addBtn.locator("nz-button-group button");
        btnGroup.first().waitFor(new Locator.WaitForOptions()
                .setState(WaitForSelectorState.VISIBLE).setTimeout(STEP_TIMEOUT_MS));
        btnGroup.nth(1).click();
        Locator item = page.locator(SEL_DROPDOWN_MENU_ITEM)
                .filter(new Locator.FilterOptions().setHasText(displayName)).first();
        item.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(10000));
        item.click();
        // impl 选择后子表单异步渲染（含嵌套 describable 下拉拉取）
        page.waitForTimeout(2000);
        pm.waitSpinDismiss(page, 15000);
        pm.settle(page);
    }

    /** step0 空态判定（创建按钮可见） */
    private boolean hasWizardStep0() {
        return page.locator("button")
                .filter(new Locator.FilterOptions().setHasText(BTN_CREATE_CHANNEL)).count() > 0;
    }

    /** 等 tis-plugins 表单渲染 */
    private void waitForPluginsForm() {
        page.locator(SEL_PLUGINS).first().waitFor(
                new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED).setTimeout(STEP_TIMEOUT_MS));
        pm.settle(page);
    }

    /**
     * 扁平字段填写：key → 值（String/Number/Boolean/嵌套对象走 fillOne 分派）。
     * flinkCluster 等枚举选项由 FormFiller.selectByLabel 精确+回退匹配。
     */
    private void fillFlatFields(JSONObject fields) {
        if (fields == null) {
            return;
        }
        for (String key : fields.keySet()) {
            try {
                filler().fillOne(fields.get(key), key, null);
            } catch (Exception ex) {
                throw new RuntimeException("fill incr form field [" + key + "] fail: "
                        + ex.getMessage().split("\n")[0], ex);
            }
        }
    }

    private FormFiller filler() {
        return new FormFiller(page, pm);
    }

    /** 调试用：step0 创建 → phase1 选 impl → 填字段 → 保存&下一步（停在 phase2，供 dump） */
    public void walkToPhase2ForDebug(JSONObject incrDecl) throws Exception {
        clickCreateChannel();
        waitForPluginsForm();
        selectPluginImpl(0, "Flink");
        JSONObject incrConfig = incrDecl.getJSONObject("incrConfig");
        fillFlatFields(incrConfig.getJSONObject("fields"));
        clickSaveNext();
        waitForPluginsForm();
    }

    /**「保存&下一步」+ 完整 spinner 生命周期等待 + 红字探测 */
    private void clickSaveNext() {
        Locator btn = page.locator("button")
                .filter(new Locator.FilterOptions().setHasText(BTN_SAVE_NEXT)).first();
        btn.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(STEP_TIMEOUT_MS));
        btn.click();
        // 1. 等 spinner 出现（formDisabled 异步渲染，可能晚于 click 返回）
        boolean spinnerSeen = false;
        long spinnerDeadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < spinnerDeadline) {
            if (page.locator("nz-spin.ant-spin-spinning").count() > 0) {
                spinnerSeen = true;
                break;
            }
            if (page.locator(SEL_FIELD_ERROR).count() > 0) {
                break; // 同步校验失败，无 spinner
            }
            page.waitForTimeout(200);
        }
        // 2. 等 spinner 消失（服务端响应返回）
        if (spinnerSeen) {
            pm.waitSpinDismiss(page, STEP_TIMEOUT_MS);
        }
        // 3. 红字探测（服务端校验失败，如 flink 集群连通性检查 SocketTimeout）
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            if (page.locator(SEL_FIELD_ERROR).count() > 0) {
                throw new IllegalStateException("incr form rejected: "
                        + page.locator(SEL_FIELD_ERROR).first().innerText().trim());
            }
            page.waitForTimeout(500);
        }
        pm.settle(page);
    }

    /** 点「部署」并等 SSE 抽屉 finish → running 页 */
    private void clickDeploy() {
        Locator btn = page.locator("button")
                .filter(new Locator.FilterOptions().setHasText(BTN_DEPLOY)).first();
        btn.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(STEP_TIMEOUT_MS));
        btn.click();
        // SSE 抽屉显示部署过程，finish 后自动关闭并进 running 页
        long deadline = System.currentTimeMillis() + DEPLOY_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            // 部署抽屉关闭 + running 页 tabset 渲染 = 成功
            if (page.locator(SEL_RUNNING_TABSET).count() > 0
                    && page.locator(".launch-waitting-drawer:visible, .ant-drawer-content:visible").count() == 0) {
                LOG.info("incr channel deployed, running page rendered");
                pm.settle(page);
                return;
            }
            page.waitForTimeout(1000);
        }
        page.screenshot(new Page.ScreenshotOptions()
                .setPath(java.nio.file.Path.of("/tmp/incr-deploy-debug.png")).setFullPage(true));
        throw new IllegalStateException("incr deploy did not finish within " + DEPLOY_TIMEOUT_MS + "ms"
                + " (screenshot: /tmp/incr-deploy-debug.png)");
    }

    /** 等 running 页 dto.state=RUNNING（轮询「停止增量实例」control-prompt 出现，其 disabled 依 state） */
    public void awaitRunning() {
        long deadline = System.currentTimeMillis() + RUNNING_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            // RUNNING 时 flink job 状态卡片渲染实时同步实例信息
            if (page.locator(SEL_RUNNING_TABSET).count() > 0
                    && page.locator("nz-tab:has-text('" + TAB_OPERATIONS + "')").count() > 0) {
                pm.settle(page);
                LOG.info("incr channel RUNNING");
                return;
            }
            page.waitForTimeout(1000);
        }
        throw new IllegalStateException("incr channel not RUNNING within " + RUNNING_TIMEOUT_MS + "ms");
    }

    /**
     * 删除增量实例（running 页 →「操作」tab → control-prompt danger-delete →
     * TISService.channelDelete → successNotify）。
     */
    public void deleteIncrInstance() {
        LOG.info("delete incr instance");
        // 切「操作」tab
        Locator opTab = page.locator("nz-tab")
                .filter(new Locator.FilterOptions().setHasText(TAB_OPERATIONS)).first();
        opTab.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(STEP_TIMEOUT_MS));
        opTab.click();
        page.waitForTimeout(1000);
        // 删除入口（control-prompt 渲染的文案 span）
        Locator del = page.locator("control-prompt[paneltype='danger-delete']").first();
        del.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(STEP_TIMEOUT_MS));
        del.click();
        pm.settle(page);
        // channelDelete 直接执行（无确认模态），成功以 successNotify 出现/页面刷新为准
        long deadline = System.currentTimeMillis() + DEPLOY_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (page.locator(SEL_MESSAGE).count() > 0) {
                LOG.info("incr instance deleted");
                pm.settle(page);
                return;
            }
            page.waitForTimeout(1000);
        }
        throw new IllegalStateException("incr instance delete did not complete within "
                + DEPLOY_TIMEOUT_MS + "ms");
    }
}
