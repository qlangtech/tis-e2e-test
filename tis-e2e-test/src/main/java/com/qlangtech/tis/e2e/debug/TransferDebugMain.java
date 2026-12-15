/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a Page(screen) copy of the License at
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
package com.qlangtech.tis.e2e.debug;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.WaitForSelectorState;
import com.qlangtech.tis.e2e.page.PlaywrightManager;

/**
 * 调试脚本：定位 step4 穿梭框「>」按钮 disabled 的根因。
 */
public class TransferDebugMain {

    public static void main(String[] args) throws Exception {
        try (PlaywrightManager pm = PlaywrightManager.create("http://localhost:4200", false,
                java.nio.file.Paths.get("/tmp/e2e-debug-shots"))) {
            Page page = pm.newPage();

            // 快速走完 step1-3（复用 runner 逻辑）
            page.navigate("http://localhost:4200/base/dataxadd");
            page.locator("tis-plugins").first().waitFor(
                    new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED).setTimeout(30000));
            pm.settle(page);

            // step1
            page.locator("[data-testid='name']").fill("zz_debug_pipe");
            page.locator("[data-testid='globalCfg']").locator(".ant-select-selector").click();
            page.waitForTimeout(500);
            page.locator(".ant-select-dropdown:visible .ant-select-item-option")
                    .filter(new Locator.FilterOptions().setHasText("datax-global-config")).first().click();
            page.waitForTimeout(500);
            page.locator("[data-testid='dptId']").locator(".ant-select-selector").click();
            page.waitForTimeout(500);
            page.locator(".ant-select-dropdown:visible .ant-select-item-option")
                    .filter(new Locator.FilterOptions().setHasText("/2dfire/mis_centre")).first().click();
            page.waitForTimeout(500);
            page.locator("[data-testid='recept']").fill("e2e-tester");
            page.locator("[data-testid='next-step']").click();
            page.locator(".datasource-card").first().waitFor(
                    new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(60000));
            pm.settle(page);

            // step2 reader=MySQL writer=MySQL
            page.locator(".datasource-card").nth(0).click();
            page.waitForTimeout(800);
            page.locator(".datasource-option-drawer, .datasource-selector-popover .datasource-option")
                    .filter(new Locator.FilterOptions().setHasText("MySQL")).first().click();
            pm.settle(page);
            page.locator(".datasource-card").nth(1).click();
            page.waitForTimeout(800);
            page.locator(".datasource-option-drawer, .datasource-selector-popover .datasource-option")
                    .filter(new Locator.FilterOptions().setHasText("MySQL")).first().click();
            pm.settle(page);
            page.locator("[data-testid='next-step']").click();
            page.locator("a.plugin-link").filter(new Locator.FilterOptions().setHasText("Reader")).first().waitFor(
                    new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED).setTimeout(60000));
            pm.settle(page);

            // step3 dbName=order2
            page.locator("[data-testid='dbName']").locator(".ant-select-selector").click();
            page.waitForTimeout(500);
            page.locator("[data-testid='dbName'] input.ant-select-selection-search-input").first()
                    .fill("order2");
            page.waitForTimeout(800);
            page.locator(".ant-select-dropdown:visible .ant-select-item-option")
                    .getByText("order2", new Locator.GetByTextOptions().setExact(true)).first().click();
            page.waitForTimeout(500);
            page.locator("[data-testid='fetchSize'] input").fill("2000");
            page.locator("[data-testid='fetchSize'] input").blur();
            page.waitForTimeout(500);
            page.locator("[data-testid='next-step']").click();
            page.locator(".ant-transfer-list").first().waitFor(
                    new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(60000));
            pm.settle(page);

            // ===== step4 调试 =====
            System.out.println("== step4 debug ==");
            Locator searchBox = page.locator(".ant-transfer-list .ant-transfer-list-search input").first();
            searchBox.fill("full_copy");
            page.waitForTimeout(1000);

            // 打印行 HTML
            Locator row = page.locator(".ant-transfer-list .ant-table-row")
                    .filter(new Locator.FilterOptions().setHasText("full_copy")).first();
            System.out.println("row count: " + page.locator(".ant-transfer-list .ant-table-row").count());
            System.out.println("row html: " + row.evaluate("el => el.outerHTML.substring(0, 400)"));

            // 点击行（td 表名格）
            row.locator("td").nth(1).click();
            page.waitForTimeout(1000);

            // 打印按钮状态
            for (int i = 0; i < page.locator(".ant-transfer-operation button").count(); i++) {
                Locator btn = page.locator(".ant-transfer-operation button").nth(i);
                System.out.println("btn[" + i + "] disabled=" + btn.isDisabled()
                        + " text=" + btn.innerText().trim());
            }

            // 打印 nz-transfer 状态：左列表 header
            System.out.println("left header: " + page.locator(".ant-transfer-list-header").first().innerText());
            System.out.println("right header: " + page.locator(".ant-transfer-list-header").nth(1).innerText());

            // 尝试再点一次行 checkbox 之外的区域
            row.locator("td").nth(1).click();
            page.waitForTimeout(1000);
            for (int i = 0; i < page.locator(".ant-transfer-operation button").count(); i++) {
                Locator btn = page.locator(".ant-transfer-operation button").nth(i);
                System.out.println("after re-click btn[" + i + "] disabled=" + btn.isDisabled());
            }
            System.out.println("left header: " + page.locator(".ant-transfer-list-header").first().innerText());

            page.waitForTimeout(3000);
            page.close();
        }
        System.exit(0);
    }
}
