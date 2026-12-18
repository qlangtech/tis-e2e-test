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
package com.qlangtech.tis.e2e.verify;

import org.apache.commons.lang3.StringUtils;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * M6：源/目标端 JDBC 直连逐行比对。
 * 按 orderBy 列对齐两侧结果集，逐列经 RowNormalizer 归一化后比对；
 * 差异行记录 sample（两侧原始字符串），不做原因分析。
 */
public class JdbcComparator {

    public static final String MYSQL_URL_FMT = "jdbc:mysql://%s:%d/%s?useSSL=false&useUnicode=true&characterEncoding=utf8";

    /** 单列默认比对上限（防大表全量拉取，full_types 样例远小于此） */
    private static final int MAX_ROWS = 10000;
    /** 结果里最多保留的差异 sample 条数 */
    private static final int MAX_DIFF_SAMPLES = 20;

    public static class CompareResult {
        public boolean passed;
        public int sourceRows;
        public int targetRows;
        public int diffRows;
        /** 差异样例：key=orderBy 值，value={col, source, target} */
        public List<Map<String, String>> diffSamples = new ArrayList<>();
        /** 虚拟列断言结果（transformer 产出列 → 是否通过） */
        public Map<String, Boolean> virtualAsserts = new LinkedHashMap<>();
        public String error;

        public Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("passed", passed);
            m.put("sourceRows", sourceRows);
            m.put("targetRows", targetRows);
            m.put("diffRows", diffRows);
            m.put("diffSamples", diffSamples);
            if (!virtualAsserts.isEmpty()) {
                m.put("virtualAsserts", virtualAsserts);
            }
            if (error != null) {
                m.put("error", error);
            }
            return m;
        }
    }

    /** 单侧 JDBC 验证端点（源/目标可在不同 host） */
    public static final class JdbcEndpoint {
        public final String host;
        public final int port;
        public final String user;
        public final String password;
        public final String db;

        public JdbcEndpoint(String host, int port, String user, String password, String db) {
            this.host = host;
            this.port = port;
            this.user = user;
            this.password = password;
            this.db = db;
        }

        /**
         * 从 TIS DataSourceFactory 插件实例解析端点（verify 复用管道自己的 ds 实例，
         * 消除 meta.verify 对 host/port/user/password 的重复声明）。
         *
         * <p>实现说明：连接信息经 {@code getDbConfig().vistDbName}（基类 API，走
         * {@code buidJdbcUrl} 方言多态）；凭据经反射读 {@code userName}/{@code password}
         * 公有字段——字段声明在 {@code BasicDataSourceFactory}（随 tpi 插件类加载器加载，
         * 不在 e2e 编译classpath），与 {@code LlmFactory.applyParams} 同款反射先例。
         *
         * @param ds 已加载的数据源工厂实例（运行期由 UI 自举创建）
         */
        public static JdbcEndpoint fromDataSourceFactory(
                com.qlangtech.tis.plugin.ds.DataSourceFactory ds) {
            final String[] jdbcUrl = new String[1];
            final String[] dbName = new String[1];
            try {
                ds.getDbConfig().vistDbName((config, url, ip, name) -> {
                    jdbcUrl[0] = url;
                    dbName[0] = name;
                    return true; // 取第一个即可
                });
            } catch (Exception e) {
                throw new IllegalStateException("resolve jdbc url from ds instance fail: "
                        + ds.identityValue(), e);
            }
            if (jdbcUrl[0] == null) {
                throw new IllegalStateException("ds instance has no jdbc url: " + ds.identityValue());
            }
            // 凭据：反射沿子类→父类链找 BasicDataSourceFactory 的公有字段
            String user = null, password = null;
            try {
                Class<?> c = ds.getClass();
                user = (String) c.getField("userName").get(ds);
                password = (String) c.getField("password").get(ds);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("credential fields not found on ds instance: "
                        + ds.getClass().getName(), e);
            }
            return new JdbcEndpoint(hostOf(jdbcUrl[0]), portOf(jdbcUrl[0]), user, password, dbName[0]);
        }

        /** jdbcUrl 提取 host（jdbc:mysql://host:port/db?params） */
        private static String hostOf(String jdbcUrl) {
            java.net.URI u = asUri(jdbcUrl);
            return u.getHost();
        }

        /** jdbcUrl 提取 port（缺省 3306） */
        private static int portOf(String jdbcUrl) {
            java.net.URI u = asUri(jdbcUrl);
            return u.getPort() > 0 ? u.getPort() : 3306;
        }

        /** jdbc:mysql://host:port/db?params → 可解析的 URI（scheme 换 http 便于 URI 解析） */
        private static java.net.URI asUri(String jdbcUrl) {
            String cleaned = jdbcUrl
                    .replaceFirst("^jdbc:[a-z0-9]+://", "http://")
                    .replaceFirst("\\?.*$", "");
            return java.net.URI.create(cleaned);
        }
    }

    private final JdbcEndpoint sourceEndpoint;
    private final JdbcEndpoint targetEndpoint;

    /** 单 host 版（源/目标同机，v1 兼容） */
    public JdbcComparator(String host, int port, String user, String password) {
        this(new JdbcEndpoint(host, port, user, password, null),
                new JdbcEndpoint(host, port, user, password, null));
    }

    /** 双端点版：源/目标各自 host/port/user/password/db */
    public JdbcComparator(JdbcEndpoint sourceEndpoint, JdbcEndpoint targetEndpoint) {
        this.sourceEndpoint = sourceEndpoint;
        this.targetEndpoint = targetEndpoint;
    }

    /**
     * 比对 sourceDb.table 与 targetDb.table（orderBy 对齐、逐列归一化）。
     */
    public CompareResult compare(String sourceDb, String sourceTable,
                                 String targetDb, String targetTable,
                                 String orderByCol) {
        return compare(sourceDb, sourceTable, targetDb, targetTable, orderByCol, false);
    }

    /**
     * @param dedupTargetRows 目标端按 orderBy 值去重（writer 追加模式下历史构建会累积重复行，
     *                        每个构建批次内容相同，取每个 key 的首次出现即可）；
     *                        去重模式下行数差不再计为差异。
     */
    public CompareResult compare(String sourceDb, String sourceTable,
                                 String targetDb, String targetTable,
                                 String orderByCol, boolean dedupTargetRows) {
        return compare(withDb(sourceEndpoint, sourceDb), sourceTable,
                withDb(targetEndpoint, targetDb), targetTable, orderByCol, dedupTargetRows);
    }

    /**
     * 在 targetEndpoint 上逐表清空（runner build 前清场）。
     * 表名来源由调用方限定为 case.json asserts[].targetTable 白名单；任一表失败即抛
     * （fail-loud：清不了场，Insert 模式后续 build 必然主键冲突）。
     *
     * <p>SQL 方言：优先 TRUNCATE（MySQL/PostgreSQL/Oracle/SQL Server/达梦等主流库均支持），
     * 失败回退 DELETE FROM（DML，全部 SQL 库通用——TRUNCATE 是 DDL，个别驱动/国产兼容库
     * 对其在事务中的行为有限制）。TRUNCATE 的自增重置特性对 e2e 比对无影响（orderBy 值
     * 来自源端数据）。
     */
    public void resetTables(List<String> tables) throws SQLException {
        try (Connection dst = open(targetEndpoint)) {
            for (String table : tables) {
                try (Statement st = dst.createStatement()) {
                    st.executeUpdate("TRUNCATE TABLE " + table);
                } catch (SQLException truncateFail) {
                    // 方言/权限限制回退 DML（自增不重置，对 orderBy 对齐比对无影响）
                    try (Statement st = dst.createStatement()) {
                        st.executeUpdate("DELETE FROM " + table);
                    } catch (SQLException deleteFail) {
                        deleteFail.addSuppressed(truncateFail);
                        throw deleteFail;
                    }
                }
            }
        }
    }

    /** String-db 版 + 虚拟列断言（v2 case：db 来自 meta.verify） */
    public CompareResult compare(String sourceDb, String sourceTable,
                                 String targetDb, String targetTable,
                                 String orderByCol, boolean dedupTargetRows,
                                 List<VirtualAssert> virtualAsserts) {
        return compare(withDb(sourceEndpoint, sourceDb), sourceTable,
                withDb(targetEndpoint, targetDb), targetTable, orderByCol, dedupTargetRows, virtualAsserts);
    }

    /** 双端点比对：db 已在端点内声明（case.json meta.verify.source/target） */
    public CompareResult compare(JdbcEndpoint source, String sourceTable,
                                 JdbcEndpoint target, String targetTable,
                                 String orderByCol, boolean dedupTargetRows) {
        return compare(source, sourceTable, target, targetTable, orderByCol, dedupTargetRows, null);
    }

    /**
     * 虚拟列断言（transformer 转换结果校验）。
     */
    public static final class VirtualAssert {
        /** 目标端列（transformer 产出） */
        private final String targetCol;
        /** 断言形态一：等于源端某列值（如 Copy Field） */
        private final String sourceCol;
        /** 断言形态二：等于字面量（如 Copy Constant） */
        private final String expectVal;

        private VirtualAssert(String targetCol, String sourceCol, String expectVal) {
            this.targetCol = targetCol;
            this.sourceCol = sourceCol;
            this.expectVal = expectVal;
        }

        /** targetCol 值 == sourceCol 值（Copy Field 语义） */
        public static VirtualAssert equalsSourceCol(String targetCol, String sourceCol) {
            return new VirtualAssert(targetCol, sourceCol, null);
        }

        /** targetCol 值 == 字面量（Copy Constant / SubStr 固定截取等） */
        public static VirtualAssert equalsValue(String targetCol, String expectVal) {
            return new VirtualAssert(targetCol, null, expectVal);
        }

        public String getTargetCol() {
            return targetCol;
        }
    }

    /**
     * 双端点比对 + 虚拟列断言（transformer 接入后目标端多出虚拟列——比对列集取源端列集的
     * 交集，目标端多出的列不参与逐列 diff；虚拟列按 {@link VirtualAssert} 单独校验）。
     *
     * @param virtualAsserts 虚拟列断言列表（可为 null）
     */
    public CompareResult compare(JdbcEndpoint source, String sourceTable,
                                 JdbcEndpoint target, String targetTable,
                                 String orderByCol, boolean dedupTargetRows,
                                 List<VirtualAssert> virtualAsserts) {
        CompareResult r = new CompareResult();
        try (Connection src = open(source); Connection dst = open(target)) {
            List<Map<String, Object>> srcRows = fetchRows(src, sourceTable, orderByCol);
            List<Map<String, Object>> dstRows = fetchRows(dst, targetTable, orderByCol);
            if (dedupTargetRows) {
                // 保持首次出现顺序去重：追加式累积的每个构建批次内容一致
                Map<String, Map<String, Object>> seen = new LinkedHashMap<>();
                for (Map<String, Object> row : dstRows) {
                    seen.putIfAbsent(String.valueOf(row.get(orderByCol)), row);
                }
                dstRows = new ArrayList<>(seen.values());
            }
            r.sourceRows = srcRows.size();
            r.targetRows = dstRows.size();

            if (!dedupTargetRows && srcRows.size() != dstRows.size()) {
                r.diffRows = Math.abs(srcRows.size() - dstRows.size());
                r.diffSamples.add(Map.of("key", "__rowcount__",
                        "source", String.valueOf(srcRows.size()),
                        "target", String.valueOf(dstRows.size())));
            }

            // 按 orderBy 值对齐（无主键场景也适用：orderBy 保证顺序确定）
            Map<String, Map<String, Object>> dstByKey = new HashMap<>();
            for (Map<String, Object> row : dstRows) {
                dstByKey.put(String.valueOf(row.get(orderByCol)), row);
            }

            for (Map<String, Object> srow : srcRows) {
                String key = String.valueOf(srow.get(orderByCol));
                Map<String, Object> drow = dstByKey.get(key);
                if (drow == null) {
                    r.diffRows++;
                    if (r.diffSamples.size() < MAX_DIFF_SAMPLES) {
                        r.diffSamples.add(Map.of("key", key, "col", "__missing_in_target__",
                                "source", rowToString(srow), "target", ""));
                    }
                    continue;
                }
                List<String> diffCols = compareRow(srow, drow);
                if (!diffCols.isEmpty()) {
                    r.diffRows++;
                    if (r.diffSamples.size() < MAX_DIFF_SAMPLES) {
                        r.diffSamples.add(Map.of("key", key, "col", String.join(",", diffCols),
                                "source", rowToString(srow), "target", rowToString(drow)));
                    }
                }
            }

            // 虚拟列断言（transformer 转换结果）：目标端列存在 + 值匹配
            boolean virtualOk = true;
            if (virtualAsserts != null) {
                for (VirtualAssert va : virtualAsserts) {
                    boolean ok = checkVirtualColumn(va, srcRows, dstRows, orderByCol);
                    r.virtualAsserts.put(va.targetCol, ok);
                    if (!ok) {
                        virtualOk = false;
                        if (r.diffSamples.size() < MAX_DIFF_SAMPLES) {
                            r.diffSamples.add(Map.of("key", "__virtual__", "col", va.targetCol,
                                    "source", va.sourceCol != null ? va.sourceCol : va.expectVal, "target", "mismatch/null"));
                        }
                    }
                }
            }
            r.passed = (r.diffRows == 0) && virtualOk;
        } catch (Exception e) {
            r.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            r.passed = false;
        }
        return r;
    }

    /** 单个虚拟列断言：全部目标行该列被产出且值与期望（源列值/字面量，均已 normalize）一致返回 true */
    private boolean checkVirtualColumn(VirtualAssert va, List<Map<String, Object>> srcRows,
                                       List<Map<String, Object>> dstRows, String orderByCol) {
        Map<String, Map<String, Object>> srcByKey = new HashMap<>();
        for (Map<String, Object> row : srcRows) {
            srcByKey.put(String.valueOf(row.get(orderByCol)), row);
        }
        for (Map<String, Object> drow : dstRows) {
            Object actual = drow.get(va.targetCol);
            String actualStr = actual == null ? null : StringUtils.trimToNull(String.valueOf(actual));
            Object expect;
            if (va.sourceCol != null) {
                Map<String, Object> srow = srcByKey.get(String.valueOf(drow.get(orderByCol)));
                expect = srow != null ? srow.get(va.sourceCol) : null;
            } else {
                expect = va.expectVal;
            }
            String expectStr = expect == null ? null : StringUtils.trimToNull(String.valueOf(expect));
            // null == null 视为一致（Copy Field 复制 NULL 值是合法转换结果）
            if (expectStr == null && actualStr == null) {
                continue;
            }
            if (expectStr == null || actualStr == null || !expectStr.equals(actualStr)) {
                return false;
            }
        }
        return true;
    }

    private Connection open(JdbcEndpoint endpoint) throws SQLException {
        String db = endpoint.db != null ? endpoint.db : "";
        String url = String.format(MYSQL_URL_FMT, endpoint.host, endpoint.port, db);
        return DriverManager.getConnection(url, endpoint.user, endpoint.password);
    }

    private static JdbcEndpoint withDb(JdbcEndpoint endpoint, String db) {
        return new JdbcEndpoint(endpoint.host, endpoint.port, endpoint.user, endpoint.password, db);
    }

    private List<Map<String, Object>> fetchRows(Connection conn, String table, String orderByCol) throws SQLException {
        String sql = "SELECT * FROM " + table + " ORDER BY " + orderByCol;
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            ResultSetMetaData meta = rs.getMetaData();
            int colCount = meta.getColumnCount();
            int fetched = 0;
            while (rs.next() && fetched < MAX_ROWS) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= colCount; i++) {
                    String col = meta.getColumnLabel(i);
                    int type = meta.getColumnType(i);
                    String typeName = meta.getColumnTypeName(i);
                    Object raw = rs.getObject(i);
                    row.put(col, RowNormalizer.normalize(raw, type, col, typeName));
                }
                rows.add(row);
                fetched++;
            }
        }
        return rows;
    }

    /** 逐列归一化值比对，返回差异列名列表 */
    private List<String> compareRow(Map<String, Object> srow, Map<String, Object> drow) {
        List<String> diffCols = new ArrayList<>();
        // 以源端列为准（目标端列集合应一致）
        for (Map.Entry<String, Object> e : srow.entrySet()) {
            String col = e.getKey();
            Object sval = e.getValue();
            Object dval = drow.get(col);
            if (!Objects.equals(sval, dval)) {
                // 两端同为 null（目标端列不存在时 dval 为 null）不算差异？
                // 不：目标端缺列应视为差异，但列集合不同由 rowcount/missing 通道体现，这里跳过目标端独有列
                diffCols.add(col);
            }
        }
        return diffCols;
    }

    private String rowToString(Map<String, Object> row) {
        return StringUtils.abbreviate(row.toString(), 400);
    }
}
