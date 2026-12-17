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
package com.qlangtech.tis.e2e.runner;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.qlangtech.tis.TIS;
import com.qlangtech.tis.e2e.page.DsManagerPage;
import com.qlangtech.tis.e2e.page.PlaywrightManager;
import com.qlangtech.tis.e2e.schema.TisRuntimeBootstrap;
import com.qlangtech.tis.extension.Describable;
import com.qlangtech.tis.extension.Descriptor;
import com.qlangtech.tis.extension.util.PluginExtraProps;
import com.qlangtech.tis.plugin.IdentityName;
import com.qlangtech.tis.plugin.ds.DataSourceFactory;
import com.qlangtech.tis.plugin.ds.PostedDSProp;
import com.qlangtech.tis.util.AttrValMap;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * ds 实例自举编排：case.json 引用的数据源实例（step2 useExisting / step3/step5 dbName）
 * 在 TIS 中不存在时，通过 UI 操作创建（e2e 哲学：创建经被测界面；
 * release 包冷启动时 cfg_repo 与 tis_console 均为空，必须自举）。
 *
 * <p>存在性判定走后端（不走前端 Playwright）：惰性 {@link TisRuntimeBootstrap#bootstrap()} 后，
 * 用 {@link AttrValMap#findExistPlugin}（同款逻辑自 BasicStepExecutor 迁入，类型+逐字段属性全等比对）
 * 与目标实例名比对——全等复用（跳过创建）、同名但配置不一致 fail-loud、不存在则 UI 创建。
 * 凭据/主机取自 endpoints.json 的 verify.{host,port,user,passwordRef} 声明（与 case verify 同源，
 * 密码 env 解析不落盘）。
 */
public class DsInstanceBootstrapper {

    private static final Logger LOG = LoggerFactory.getLogger(DsInstanceBootstrapper.class);

    /** endpoints.json 中 ds 实例名声明 */
    private static final String KEY_DS_INSTANCE = "dsInstance";
    private static final String KEY_VERIFY = "verify";
    private static final String KEY_DS_IMPL = "dsImpl";
    private static final String KEY_ENDTYPE = "endType";

    /** 后端 findExistPlugin 存在性判定结果 */
    public enum InstanceState {
        /** 同名且类型+逐字段属性全等（可复用，跳过创建） */
        EXISTS_EQUAL,
        /** 同名但类型或属性不一致（配置漂移，fail-loud 由人工处理） */
        EXISTS_NOT_EQUAL,
        /** 不存在 */
        NOT_EXISTS
    }

    /** hetero 扩展点标识（DataSourceFactory） */
    private static final String HETERO_DATASOURCE = "datasource";
    /** ds 表单默认字段（与 UI 表单提交同构；服务端默认值） */
    private static final String DFT_ENCODE = "utf8";
    private static final String DFT_TIME_ZONE = "Asia/Shanghai";
    private static final String DFT_USE_COMPRESSION = "true";
    /** 字段默认值的描述符实现类（表单提交 descVal.impl） */
    private static final String NONE_SPLIT_TABLE_STRATEGY_IMPL =
            "com.qlangtech.tis.plugin.ds.NoneSplitTableStrategy";
    private static final String DEFAULT_TISTIMEZONE_IMPL =
            "com.qlangtech.tis.plugin.timezone.DefaultTISTimeZone";

    // ds 表单字段 key（AttrValMap JSON vals 键名，与 @FormField 字段名一致）
    private static final String F_NAME = "name";
    private static final String F_PORT = "port";
    private static final String F_DB_NAME = "dbName";
    private static final String F_USER_NAME = "userName";
    private static final String F_PASSWORD = "password";
    private static final String F_ENCODE = "encode";
    private static final String F_USE_COMPRESSION = "useCompression";
    private static final String F_SPLIT_TABLE_STRATEGY = "splitTableStrategy";
    private static final String F_HOST = "host";
    private static final String F_TIME_ZONE = "timeZone";

    private final PlaywrightManager pm;
    private final RunEventWriter eventWriter;
    private final Path endpointsFile;
    /** 采集产物根（定位 dss/<Impl>.json 的 displayName） */
    private final Path schemaRoot;

    public DsInstanceBootstrapper(PlaywrightManager pm, RunEventWriter eventWriter,
                                  Path endpointsFile, Path schemaRoot) {
        this.pm = pm;
        this.eventWriter = eventWriter;
        this.endpointsFile = endpointsFile;
        this.schemaRoot = schemaRoot;
    }

    /**
     * 后端判定同名实例状态（findExistPlugin：类型 + 逐字段属性全等比对）。
     * 全等 → EXISTS_EQUAL；同名但内容不一致 → EXISTS_NOT_EQUAL；不存在 → NOT_EXISTS。
     */
    public InstanceState checkExistBackend(JSONObject endpoint, String instanceName) throws Exception {
        TisRuntimeBootstrap.bootstrap();
        String dsImpl = endpoint.getString(KEY_DS_IMPL);
        String displayName = resolveDisplayName(endpoint);
        PluginExtraProps.CandidatePlugin candidate =
                new PluginExtraProps.CandidatePlugin(displayName, Optional.empty(), HETERO_DATASOURCE, true);
        AttrValMap attrs = buildAttrValMap(endpoint, instanceName, dsImpl);
        IdentityName target = IdentityName.create(instanceName);
        Optional<Describable> found = attrs.findExistPlugin(candidate, Collections.singletonList(target));
        if (found.isPresent()) {
            return InstanceState.EXISTS_EQUAL;
        }
        // findExistPlugin 返回 empty 包含「不存在」与「同名但不等」两种——用同名加载区分
        DataSourceFactory sameName = TIS.getDataBasePlugin(PostedDSProp.parse(instanceName), false);
        if (sameName == null) {
            return InstanceState.NOT_EXISTS;
        }
        com.qlangtech.tis.util.impl.PluginEqualResult eq = attrs.getAttrVals().isPluginEqual(sameName);
        LOG.warn("[{}] exists but differs from endpoints.json declaration: {}", instanceName, eq.unEqualLogger);
        return InstanceState.EXISTS_NOT_EQUAL;
    }

    /**
     * 组装与 UI 表单提交同构的属性值封装（供 findExistPlugin 逐字段比对）。
     * 字段值必须覆盖既存实例落盘的全部非 identity 字段（含嵌套 describable），
     * 否则 isPluginEqual 会因 exist 非空而本方为空判不等。
     */
    private AttrValMap buildAttrValMap(JSONObject endpoint, String instanceName, String dsImpl) {
        JSONObject verify = endpoint.getJSONObject(KEY_VERIFY);
        JSONObject vals = new JSONObject(true);
        vals.put(F_NAME, primary(instanceName));
        vals.put(F_PORT, primary(verify.getIntValue("port")));
        vals.put(F_DB_NAME, primary(instanceName));
        vals.put(F_USER_NAME, primary(verify.getString("user")));
        vals.put(F_PASSWORD, primary(resolvePassword(verify)));
        vals.put(F_ENCODE, primary(DFT_ENCODE));
        vals.put(F_USE_COMPRESSION, primary(DFT_USE_COMPRESSION));
        // 嵌套 describable：splitTableStrategy(NoneSplitTableStrategy).host
        JSONObject splitVals = new JSONObject(true);
        splitVals.put(F_HOST, primary(verify.getString("host")));
        vals.put(F_SPLIT_TABLE_STRATEGY, descField(NONE_SPLIT_TABLE_STRATEGY_IMPL, splitVals));
        // 嵌套 describable：timeZone(DefaultTISTimeZone).timeZone
        JSONObject tzVals = new JSONObject(true);
        tzVals.put(F_TIME_ZONE, primary(DFT_TIME_ZONE));
        vals.put(F_TIME_ZONE, descField(DEFAULT_TISTIMEZONE_IMPL, tzVals));

        JSONObject root = new JSONObject(true);
        root.put(AttrValMap.PLUGIN_EXTENSION_IMPL, dsImpl);
        root.put(AttrValMap.PLUGIN_EXTENSION_VALS, vals);
        return AttrValMap.parseDescribableMap(Optional.empty(), root);
    }

    /** 标量字段 JSON：{_primaryVal: value} */
    private static JSONObject primary(Object val) {
        JSONObject o = new JSONObject(true);
        o.put(Descriptor.KEY_primaryVal, val);
        return o;
    }

    /** describable 字段 JSON：{descVal: {impl, vals}} */
    private static JSONObject descField(String impl, JSONObject nestedVals) {
        JSONObject descVal = new JSONObject(true);
        descVal.put(AttrValMap.PLUGIN_EXTENSION_IMPL, impl);
        descVal.put(AttrValMap.PLUGIN_EXTENSION_VALS, nestedVals);
        JSONObject field = new JSONObject(true);
        field.put(Descriptor.KEY_DESC_VAL, descVal);
        return field;
    }

    /**
     * 确保 requiredNames 中每个实例在 TIS 中存在（缺失则 UI 创建）。
     *
     * @param caseId        事件记录用
     * @param fieldKey      ds 引用字段 key（creator-router 入口所在字段，通常 dbName）
     * @param requiredNames case 实际引用的实例名集合
     * @param currentPage   当前 dataxadd 页面（step3/step5 已加载、dbName 字段可点 creator-router）；
     *                      为 null 或页面上无 creator-router 时回退 /offline/ds 管理页
     */
    public void ensure(String caseId, String fieldKey, Set<String> requiredNames,
                       com.microsoft.playwright.Page currentPage) {
        if (requiredNames.isEmpty()) {
            return;
        }
        JSONObject endpoint = findEndpoint(requiredNames);
        if (endpoint == null) {
            LOG.warn("[{}] no endpoint declaration in endpoints.json for instances {}, skip bootstrap",
                    caseId, requiredNames);
            return;
        }

        // 先走后端存在性判定（findExistPlugin 全等复用），仅对不存在实例开 UI 创建
        java.util.List<String> missing = new java.util.ArrayList<>();
        for (String name : requiredNames) {
            InstanceState state;
            try {
                state = checkExistBackend(endpoint, name);
            } catch (Exception e) {
                throw new IllegalStateException("ds instance existence check fail for [" + name + "]: "
                        + e.getMessage(), e);
            }
            if (state == InstanceState.EXISTS_EQUAL) {
                LOG.info("[{}] ds instance [{}] exists and matches endpoint config, reuse", caseId, name);
                eventWriter.dsInstanceEnsured(caseId, name, "exists");
            } else if (state == InstanceState.EXISTS_NOT_EQUAL) {
                throw new IllegalStateException("ds instance [" + name
                        + "] exists but its config differs from endpoints.json declaration"
                        + " — resolve manually (delete or fix the instance), not auto-overwriting");
            } else {
                missing.add(name);
            }
        }
        if (missing.isEmpty()) {
            return;
        }

        // 创建入口：优先当前 dataxadd 页面字段旁的 creator-router（不跳页）；无则回退 /offline/ds
        DsManagerPage onCurrent = currentPage == null ? null : new DsManagerPage(currentPage, pm);
        if (onCurrent != null && onCurrent.hasCreatorRouter(fieldKey)) {
            for (String name : missing) {
                onCurrent.createInstanceByCreatorRouter(fieldKey, resolveDisplayName(endpoint),
                        buildFormFields(endpoint, name));
                eventWriter.dsInstanceEnsured(caseId, name, "created");
            }
            return;
        }

        com.microsoft.playwright.Page page = pm.newPage();
        DsManagerPage dsPage = new DsManagerPage(page, pm);
        try {
            dsPage.open();
            for (String name : missing) {
                dsPage.createInstance(resolveDisplayName(endpoint), buildFormFields(endpoint, name));
                eventWriter.dsInstanceEnsured(caseId, name, "created");
            }
        } finally {
            try {
                page.close();
            } catch (Exception ignore) {
            }
        }
    }

    /** passwordRef 双语义解析（env 优先、否则字面量密码——与 CaseRunner.resolvePassword 语义一致） */
    private String resolvePassword(JSONObject verify) {
        String pwdRef = verify.getString("passwordRef");
        String ref = StringUtils.defaultIfEmpty(pwdRef, CaseRunner.ENV_MYSQL_PWD);
        String envPwd = System.getenv(ref);
        return StringUtils.isNotEmpty(envPwd) ? envPwd : ref;
    }

    /** 在 endpoints.json 中查找包含任一 requiredName 的端点声明（首个命中） */
    private JSONObject findEndpoint(Set<String> requiredNames) {
        try {
            com.alibaba.fastjson.JSONArray endpoints = JSON.parseArray(
                    org.apache.commons.io.FileUtils.readFileToString(endpointsFile.toFile(),
                            StandardCharsets.UTF_8));
            for (int i = 0; i < endpoints.size(); i++) {
                JSONObject ep = endpoints.getJSONObject(i);
                JSONObject dsInst = ep.getJSONObject(KEY_DS_INSTANCE);
                if (dsInst == null) {
                    continue;
                }
                for (String role : new String[]{"source", "target"}) {
                    if (requiredNames.contains(dsInst.getString(role))) {
                        return ep;
                    }
                }
            }
        } catch (Exception e) {
            LOG.warn("load endpoints.json fail: {}", e.getMessage());
        }
        return null;
    }

    /** dsImpl → displayName（从采集 schema dss/<Simple>.json 读取，不硬编码） */
    private String resolveDisplayName(JSONObject endpoint) {
        String dsImpl = endpoint.getString(KEY_DS_IMPL);
        String simpleName = dsImpl.substring(dsImpl.lastIndexOf('.') + 1);
        Path schemaFile = schemaRoot.resolve("dss").resolve(simpleName + ".json");
        try {
            JSONObject schema = JSON.parseObject(org.apache.commons.io.FileUtils.readFileToString(
                    schemaFile.toFile(), StandardCharsets.UTF_8));
            return schema.getString("displayName");
        } catch (Exception e) {
            throw new IllegalStateException("resolve ds displayName fail: " + schemaFile
                    + " (先跑 SchemaCollectorMain)", e);
        }
    }

    /**
     * 组装创建表单字段（data-testid → 值）。
     * 字段名与 MySQLV5DataSourceFactory/BasicDataSourceFactory 的 @FormField 对齐：
     * name（实例名）、dbName（=实例名，与现有 order2/shop 实例结构一致）、
     * port/userName/password（endpoints.json verify 声明）、
     * splitTableStrategy 子表单的 host、encode/timeZone 默认值。
     */
    private Map<String, Object> buildFormFields(JSONObject endpoint, String instanceName) {
        JSONObject verify = endpoint.getJSONObject(KEY_VERIFY);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("name", instanceName);
        fields.put("dbName", instanceName);
        fields.put("port", verify.getIntValue("port"));  // Integer：INT_NUMBER 控件走 fillNumber
        fields.put("userName", verify.getString("user"));
        fields.put("password", resolvePassword(verify));
        // NoneSplitTableStrategy 子表单 host（模态中为顶层独立字段，探针核实）
        fields.put("host", verify.getString("host"));
        // encode/timeZone/useCompression 均有服务端默认值（探针核实：UTF-8 / Asia/Shanghai / 默认开关），
        // 不下发——ENUM 下拉的搜索框本地过滤对 val->label 映射（utf8 vs UTF-8）会滤光候选，依赖默认更稳
        return fields;
    }
}
