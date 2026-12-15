# 前置数据 fixture（按端类型分目录）

每个端类型一个子目录，存放该方言的全类型字段表 DDL + 种子数据 INSERT。
`matrix/endpoints.json` 的 `fixture` 字段引用这里的文件（相对 resources 根的路径）。

- `mysql/` — full_types 建表 + INSERT（当前唯一可用环境，192.168.28.200）

其余端类型（oracle / kingbase / dameng / postgresql / sqlserver / …）：
**待该端类型测试实例可用后补方言 DDL**。注意各方言与 mysql full_types 的类型映射
差异（空间类型、bit/blob、无符号整型、JSON 等在各自方言下的等价类型或裁剪决策）
需要在 DDL 头部注释里写明，供 case 断言的 normalize 归一化配置参考。
