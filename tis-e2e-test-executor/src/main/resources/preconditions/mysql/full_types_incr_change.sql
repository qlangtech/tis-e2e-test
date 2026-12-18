-- 增量同步触发 DML（runner 经源端 JDBC 逐条执行，binlog → flink cdc → 目标端）
-- UPDATE 多类型列（行 id 1~7 各涉不同类型）
UPDATE full_types SET varchar_c = 'Updated World', char_c = 'xyz' WHERE id = 1;
UPDATE full_types SET tiny_c = 100, small_c = 30000 WHERE id = 2;
UPDATE full_types SET int_c = 123456789, medium_c = 1000000 WHERE id = 3;
UPDATE full_types SET decimal_c = 888.8888, big_decimal_c = 99999999.9 WHERE id = 4;
UPDATE full_types SET date_c = '2026-12-18', year_c = 2026 WHERE id = 5;
UPDATE full_types SET json_c = '{"updated": true}', enum_c = 'blue' WHERE id = 6;
UPDATE full_types SET text_c = 'incremental text updated', time_c = '23:59:59' WHERE id = 7;
-- INSERT 新行（id=100 避开种子数据）
INSERT INTO full_types VALUES (
    100, 88, 200, 30000, 60000, 8000000, 16000000, 111111111, 2222222222, 111111111, 888888888888,
    18446744073709551615,
    'incr insert row', 'ins', 11.11, 22.22, 33.33, 44.4444, 55, 66666666.6, 0, 1, true,
    '2026-12-18', '12:00:00', '2026-12-18 12:00:00', '2026-12-18 12:00:00.000000', '2026-12-18 12:00:00',
    UNHEX(HEX(8)), b'000000010000000100000001000000010000000100000001000000010000000100',
    'incr text', UNHEX(HEX(4)), UNHEX(HEX(4)), UNHEX(HEX(4)), UNHEX(HEX(4)), 2026,
    'blue', 'b', '{"incr": "row"}',
    ST_GeomFromText('POINT(5 5)'),
    ST_GeomFromText('POLYGON((1 1, 3 1, 3 3, 1 3, 1 1))'),
    ST_GeomFromText('LINESTRING(1 1, 2 2)'),
    ST_GeomFromText('POLYGON((2 2, 4 2, 4 4, 2 4, 2 2))'),
    ST_GeomFromText('MULTIPOINT((1 1),(3 3))'),
    ST_GeomFromText('MultiLineString((1 1,2 2))'),
    ST_GeomFromText('MULTIPOLYGON(((0 0, 5 0, 5 5, 0 5, 0 0)))'),
    ST_GeomFromText('GEOMETRYCOLLECTION(POINT(1 1))')
);
-- DELETE 已同步行
DELETE FROM full_types WHERE id = 2;
