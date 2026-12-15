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
        public String error;

        public Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("passed", passed);
            m.put("sourceRows", sourceRows);
            m.put("targetRows", targetRows);
            m.put("diffRows", diffRows);
            m.put("diffSamples", diffSamples);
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

    /** 双端点比对：db 已在端点内声明（case.json meta.verify.source/target） */
    public CompareResult compare(JdbcEndpoint source, String sourceTable,
                                 JdbcEndpoint target, String targetTable,
                                 String orderByCol, boolean dedupTargetRows) {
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
            r.passed = (r.diffRows == 0);
        } catch (Exception e) {
            r.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            r.passed = false;
        }
        return r;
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
                    Object raw = rs.getObject(i);
                    row.put(col, RowNormalizer.normalize(raw, type, col));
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
