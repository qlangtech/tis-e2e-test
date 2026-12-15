package com.qlangtech.tis.e2e.debug;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.WaitForSelectorState;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class BuildDebug {
    public static void main(String[] args) throws Exception {
        String pipeline = "mysql_mysql_e2e_basic_20261128_040702";
        try (Playwright pw = Playwright.create();
             Browser browser = pw.chromium().launch(new BrowserType.LaunchOptions().setHeadless(false));
             Page page = browser.newPage()) {
            page.navigate("http://localhost:4200/x/" + pipeline + "/app_build_history");
            page.waitForLoadState();
            page.waitForTimeout(3000);

            // 点触发构建
            page.locator("button").filter(new Locator.FilterOptions().setHasText("触发构建")).first().click();
            page.waitForTimeout(2000);
            System.out.println("modal count: " + page.locator(".ant-modal-confirm").count());

            Locator confirmBtn = page.locator(".ant-modal-confirm-btns button")
                    .filter(new Locator.FilterOptions().setHasText("执行")).first();
            if (page.locator(".ant-modal-confirm").count() > 0) {
                confirmBtn.click();
            }
            page.waitForTimeout(3000);
            System.out.println("notification: " + page.locator("nz-notification").innerText().substring(0, Math.min(200, page.locator("nz-notification").innerText().length())));
            // 打印列表行
            page.waitForTimeout(5000);
            System.out.println("rows: " + page.locator("a:has-text('#')").count());
            for (Locator l : page.locator("a:has-text('#')").all()) {
                System.out.println("link: " + l.innerText());
            }
            page.waitForTimeout(5000);
        }
        System.exit(0);
    }
}
