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
package com.qlangtech.tis.e2e.schema;

import com.qlangtech.tis.TIS;
import com.qlangtech.tis.manage.common.HttpUtils;
import com.qlangtech.tis.util.IPluginContext;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.FilenameUtils;
import org.mockito.Mockito;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * TIS 运行时引导（采集器 / LLM 工厂共用）。
 *
 * <p>直连本机真实运行时 {@code /opt/data/tis}（方案 A）：
 * <ul>
 *   <li>按目录动态 stub 加载全部 {@code *.tpi}（不再手工列清单，新装插件自动纳入），
 *       单个失败 WARN 不中断；</li>
 *   <li>descriptor 构造期需要线程上下文，铺 Mockito 版 {@link IPluginContext}；</li>
 *   <li>首行 {@link TIS#get()}（避开 creator/descriptor 惰性初始化构造期坑）。</li>
 * </ul>
 *
 * <p>启动要求（README 同款）：{@code -Ddata.dir=/opt/data/tis
 * -Dplugin_dir_root=/opt/data/tis/libs/plugins}，插件目录可用
 * {@code -Dplugin_dir_root} 覆盖。
 *
 * @author e2e
 */
public class TisRuntimeBootstrap {

    private static final Logger LOG = LoggerFactory.getLogger(TisRuntimeBootstrap.class);

    private static volatile boolean bootstrapped = false;
    private static IPluginContext pluginContext;

    public static synchronized void bootstrap() {
        if (bootstrapped) {
            return;
        }
        File pluginDir = TIS.pluginDirRoot;
        if (!pluginDir.isDirectory()) {
            throw new IllegalStateException("plugin dir not found: " + pluginDir
                    + " (set -Dplugin_dir_root=...)");
        }
        List<File> tpis = Arrays.stream(pluginDir.listFiles((d, n) -> n.endsWith(".tpi")))
                .sorted()
                .collect(Collectors.toList());
        if (tpis.isEmpty()) {
            throw new IllegalStateException("no *.tpi under " + pluginDir);
        }
        for (File tpi : tpis) {
            try {
                stubTpi(tpi);
            } catch (Exception e) {
                LOG.warn("stub tpi fail: {} -> {}", tpi.getName(), e.getMessage());
            }
        }
        LOG.info("tpi stub loaded: {} files from {}", tpis.size(), pluginDir);

        // descriptor 构造期（如 LLMProvider）需要线程上下文；
        // LLM 等 ParamsConfig 类插件按用户隔离存储（cfg_repo/.../admin/LLM/），
        // HeteroEnum.LLM.getPluginStore 要求 getLoginUser() 非 null，stub 成 admin
        pluginContext = Mockito.mock(IPluginContext.class,
                Mockito.withSettings().name("e2eRuntime"));
        Mockito.when(pluginContext.getLoginUser()).thenAnswer(inv ->
                new com.qlangtech.tis.manage.common.ILoginUser() {
                    @Override
                    public String getName() {
                        return "admin";
                    }
                });
        IPluginContext.setPluginContext(pluginContext);

        TIS.get();
        LOG.info("TIS initialized, plugin dir root: {}", TIS.pluginDirRoot);
        bootstrapped = true;
    }

    public static IPluginContext pluginContext() {
        if (!bootstrapped) {
            throw new IllegalStateException("TisRuntimeBootstrap.bootstrap() not called yet");
        }
        return pluginContext;
    }

    /** 与 TestComponentMeta 同款：从本机运行时目录读 tpi，绕过 center 仓库下载 */
    private static void stubTpi(File tpiFile) {
        final String pluginFilePath = tpiFile.getAbsolutePath();
        HttpUtils.addMockApply(FilenameUtils.getName(pluginFilePath), new HttpUtils.LatestUpdateTimestampClasspathRes() {
            @Override
            public InputStream getResourceAsStream(URL url) {
                try {
                    return FileUtils.openInputStream(new File(pluginFilePath));
                } catch (IOException e) {
                    throw new RuntimeException(pluginFilePath, e);
                }
            }
        });
    }
}
