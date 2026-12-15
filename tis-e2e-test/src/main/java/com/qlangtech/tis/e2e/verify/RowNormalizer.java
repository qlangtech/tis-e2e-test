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
 * WITHOUT WARRANTIES OR CONDITIONS OF OR CONDITIONS OF ANY KIND, either express
 * or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.qlangtech.tis.e2e.verify;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.sql.Types;
import java.text.SimpleDateFormat;
import java.util.Objects;

/**
 * M6：跨源/目标端逐行比对的值归一化。
 * 设计文档点名六类：bit / blob / geometry / decimal / datetime / float。
 * 归一化目标：两端表达差异（JDBC 驱动映射、时区、精度）不影响「数据是否同步成功」的判定，
 * 差异行仍会原样记录 sample（不做原因分析，但 sample 中保留原始字符串）。
 */
public class RowNormalizer {

    /** float 容差（FLOAT 单精度 ~7 位有效数字，DataX 写入往返可能有末位抖动） */
    private static final double FLOAT_EPSILON = 1e-5;
    /** double 容差 */
    private static final double DOUBLE_EPSILON = 1e-12;

    /**
     * 按目标端列的 JDBC 类型归一化一个值。null 与空串统一为 null。
     */
    public static Object normalize(Object raw, int jdbcType, String colName) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof String s && s.isEmpty()) {
            return null;
        }
        return switch (jdbcType) {
            case Types.BIT, Types.BOOLEAN -> normalizeBit(raw);
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> normalizeBinary(raw);
            case Types.DECIMAL, Types.NUMERIC -> normalizeDecimal(raw);
            case Types.FLOAT, Types.REAL -> normalizeFloat(raw, FLOAT_EPSILON);
            case Types.DOUBLE -> normalizeFloat(raw, DOUBLE_EPSILON);
            // MySQL DATETIME 在 JDBC 里映射 Types.TIMESTAMP（java.sql.Types 无 DATETIME）
            case Types.TIMESTAMP -> normalizeDatetime(raw);
            case Types.DATE -> normalizeDate(raw);
            case Types.TIME -> normalizeTime(raw);
            case Types.INTEGER, Types.BIGINT, Types.SMALLINT, Types.TINYINT -> normalizeIntegral(raw);
            default -> normalizeAsText(raw);
        };
    }

    private static Object normalizeBit(Object raw) {
        // mysql-connector 对 BIT(1) 可能返回 boolean 或 byte[]（BIT(64)）
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof byte[] bytes) {
            // BIT(n>1)：按 unsigned long 解读（驱动默认映射为 byte[]）
            long v = 0;
            for (byte b2 : bytes) {
                v = (v << 8) | (b2 & 0xFF);
            }
            return v;
        }
        if (raw instanceof Number n) {
            return n.longValue() != 0;
        }
        return normalizeAsText(raw);
    }

    private static Object normalizeBinary(Object raw) {
        if (raw instanceof byte[] bytes) {
            // 统一转小写 hex，两端口径一致
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        }
        return normalizeAsText(raw);
    }

    private static Object normalizeDecimal(Object raw) {
        // 统一去掉尾零（"1.10" vs "1.1"）；stripTrailingZeros 对 0 值产生 0E-x，再转 plain string
        try {
            BigDecimal d = raw instanceof BigDecimal bd ? bd : new BigDecimal(raw.toString().trim());
            BigDecimal stripped = d.stripTrailingZeros();
            if (stripped.compareTo(BigDecimal.ZERO) == 0) {
                return "0";
            }
            return stripped.toPlainString();
        } catch (NumberFormatException e) {
            return normalizeAsText(raw);
        }
    }

    private static Object normalizeFloat(Object raw, double epsilon) {
        try {
            double v = raw instanceof Number n ? n.doubleValue() : Double.parseDouble(raw.toString().trim());
            // 抖动落在容差内则归一为定长字符串，消除末位差异
            long scaled = Math.round(v / epsilon);
            return String.valueOf(scaled);
        } catch (NumberFormatException e) {
            return normalizeAsText(raw);
        }
    }

    private static Object normalizeDatetime(Object raw) {
        // DATETIME(0..6) 统一到秒（源端 datetime3/6 的小数秒 DataX 写入目标端可能被四舍五入/截断）
        try {
            if (raw instanceof Timestamp ts) {
                return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(ts);
            }
            if (raw instanceof java.util.Date d) {
                return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(d);
            }
            String s = raw.toString().trim();
            // 字符串形态：截到秒
            if (s.length() > 19 && s.charAt(10) == ' ') {
                return s.substring(0, 19);
            }
            return s;
        } catch (Exception e) {
            return normalizeAsText(raw);
        }
    }

    private static Object normalizeDate(Object raw) {
        try {
            if (raw instanceof Date d) {
                return new SimpleDateFormat("yyyy-MM-dd").format(d);
            }
            if (raw instanceof java.util.Date d) {
                return new SimpleDateFormat("yyyy-MM-dd").format(d);
            }
            String s = raw.toString().trim();
            return s.length() > 10 ? s.substring(0, 10) : s;
        } catch (Exception e) {
            return normalizeAsText(raw);
        }
    }

    private static Object normalizeTime(Object raw) {
        try {
            String s = raw.toString().trim();
            // TIME 可能带天数前缀（mysql 驱动对 TIME 超范围值返回 "1 02:03:04"），保留原样
            return s.length() > 8 && s.charAt(0) >= '0' && s.charAt(0) <= '9' && !s.contains("-") ? s : s;
        } catch (Exception e) {
            return normalizeAsText(raw);
        }
    }

    private static Object normalizeIntegral(Object raw) {
        // TINYINT(1) 驱动可能映射 boolean，统一为 long
        if (raw instanceof Boolean b) {
            return b ? 1L : 0L;
        }
        if (raw instanceof Number n) {
            return n.longValue();
        }
        return normalizeAsText(raw);
    }

    private static Object normalizeAsText(Object raw) {
        if (raw instanceof byte[] bytes) {
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        }
        return String.valueOf(raw);
    }
}
