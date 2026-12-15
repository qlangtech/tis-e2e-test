# E2E Case 生成 Prompt 存档

## 任务
基于以下 TIS 插件表单 schema 子集，为 mysql2mysql（mysql -> mysql）全量同步流程设计端到端测试 Case。
Case 需覆盖：1) 正常全量同步基线；2) 字段类型敏感表；3) 并发切分（如 reader 支持 splitPk）。
表单字段 key 与前端 data-testid 一一对应；值类型：text|number|bool|enum|enumByLabel|secret。

## 已存在的数据源实例
- 源端：mysql / order2
- 目标端：mysql / shop
- 验证策略：jdbc

## 插件表单 Schema 子集

```json
{
	"com.qlangtech.tis.plugin.datax.DataxMySQLReader":{
		"impl":"com.qlangtech.tis.plugin.datax.DataxMySQLReader",
		"jsonSchema":{
			"schema":{
				"additionalProperties":false,
				"type":"object",
				"properties":{
					"impl":{
						"const":"com.qlangtech.tis.plugin.datax.DataxMySQLReader",
						"description":"concrete plugin implement class",
						"type":"string"
					},
					"vals":{
						"additionalProperties":false,
						"type":"object",
						"properties":{
							"template":{
								"default":"com.qlangtech.tis.plugin.datax.DataxMySQLReader.getDftTemplate()",
								"description":"无特殊情况请不要修改模版内容，避免不必要的错误\n `default`:\"com.qlangtech.tis.plugin.datax.DataxMySQLReader.getDftTemplate()\"",
								"type":"string"
							},
							"fetchSize":{
								"default":2000,
								"description":"执行数据批量导出时单次从数据库中提取记录条数，可以有效减少网络IO次数，提升导出效率。切忌不能设置太大以免OOM发生\n `default`:2000",
								"type":"integer"
							},
							"dbName":{
								"description":"\n需要让用户先创建插件实例，以新建实例的主键值作为属性的输入值。实例可选类型如下:\n1. MySQL-V5:hetero=datasource,impl=com.qlangtech.tis.plugin.ds.mysql.MySQLV5DataSourceFactory\n2. MySQL-V8:hetero=datasource,impl=com.qlangtech.tis.plugin.ds.mysql.MySQLV8DataSourceFactory",
								"type":"string"
							},
							"splitPk":{
								"default":false,
								"pattern":"[A-Z\\da-z_\\-]+",
								"description":"进行数据抽取时，如果指定splitPk，表示用户希望使用splitPk代表的字段进行数据分片，DataX因此会启动并发任务进行数据同步，这样可以大大提供数据同步的效能。\n\n推荐splitPk用户使用表主键，因为表主键通常情况下比较均匀，因此切分出来的分片也不容易出现数据热点。\n\n 目前splitPk仅支持整形数据切分，不支持浮点、字符串、日期等其他类型。如果用户指定其他非支持类型，MysqlReader将报错！\n 如果splitPk不填写，包括不提供splitPk或者splitPk值为空，DataX视作使用单通道同步该表数据。\n `default`:false 枚举说明：1.\"true\": 是,2.\"false\": 否",
								"type":"boolean",
								"enum":[
									true,
									false
								]
							}
						},
						"required":[
							"template",
							"fetchSize",
							"dbName",
							"splitPk"
						]
					}
				},
				"required":[
					"impl",
					"vals"
				]
			},
			"name":"MySQL",
			"strict":true
		},
		"displayName":"MySQL",
		"fieldsDescText":"\n1. `impl` : concrete plugin implement class\n2. `vals.dbName` : \n   \n   需要让用户先创建插件实例，以新建实例的主键值作为属性的输入值。实例可选类型如下:\n   1. MySQL-V5:hetero=datasource,impl=com.qlangtech.tis.plugin.ds.mysql.MySQLV5DataSourceFactory\n   2. MySQL-V8:hetero=datasource,impl=com.qlangtech.tis.plugin.ds.mysql.MySQLV8DataSourceFactory\n3. `vals.splitPk` : \n   进行数据抽取时，如果指定splitPk，表示用户希望使用splitPk代表的字段进行数据分片，DataX因此会启动并发任务进行数据同步，这样可以大大提供数据同步的效能。\n   \n   推荐splitPk用户使用表主键，因为表主键通常情况下比较均匀，因此切分出来的分片也不容易出现数据热点。\n   \n    目前splitPk仅支持整形数据切分，不支持浮点、字符串、日期等其他类型。如果用户指定其他非支持类型，MysqlReader将报错！\n    如果splitPk不填写，包括不提供splitPk或者splitPk值为空，DataX视作使用单通道同步该表数据。\n    `default`:false\n4. `vals.fetchSize` : \n   执行数据批量导出时单次从数据库中提取记录条数，可以有效减少网络IO次数，提升导出效率。切忌不能设置太大以免OOM发生\n    `default`:2000\n5. `vals.template` : \n   无特殊情况请不要修改模版内容，避免不必要的错误\n    `default`:\"com.qlangtech.tis.plugin.datax.DataxMySQLReader.getDftTemplate()\""
	},
	"com.qlangtech.tis.plugin.datax.DataxMySQLWriter":{
		"impl":"com.qlangtech.tis.plugin.datax.DataxMySQLWriter",
		"jsonSchema":{
			"schema":{
				"additionalProperties":false,
				"type":"object",
				"properties":{
					"impl":{
						"const":"com.qlangtech.tis.plugin.datax.DataxMySQLWriter",
						"description":"concrete plugin implement class",
						"type":"string"
					},
					"vals":{
						"additionalProperties":false,
						"type":"object",
						"properties":{
							"postSql":{
								"description":" 写入数据到目的表后，会执行这里的标准语句。（原理同 preSql ）",
								"type":"string"
							},
							"template":{
								"default":"com.qlangtech.tis.plugin.datax.DataxMySQLWriter.getDftTemplate()",
								"description":"无特殊情况请不要修改模版内容，避免不必要的错误\n `default`:\"com.qlangtech.tis.plugin.datax.DataxMySQLWriter.getDftTemplate()\"",
								"type":"string"
							},
							"autoCreateTable":{
								"oneOf":[
									{
										"additionalProperties":false,
										"type":"object",
										"properties":{
											"addComment":{
												"oneOf":[
													{
														"additionalProperties":false,
														"type":"object",
														"properties":{
															"$id":{
																"const":"com.qlangtech.tis.plugin.datax.common.impl.AutoCreateTableColCommentSwitchOFF",
																"description":"代表本`oneOf`之一的标识符",
																"type":"string"
															}
														},
														"required":[
															"$id"
														]
													},
													{
														"additionalProperties":false,
														"type":"object",
														"properties":{
															"$id":{
																"const":"com.qlangtech.tis.plugin.datax.common.impl.AutoCreateTableColCommentSwitchON",
																"description":"代表本`oneOf`之一的标识符",
																"type":"string"
															}
														},
														"required":[
															"$id"
														]
													}
												],
												"description":"在建表DDL上添加列注释，需要依赖源端表列是否定义注释，如源端列上没有列注释，则目标端建表列DDL上也没有列注释"
											},
											"aliasPrefix":{
												"pattern":"[A-Z\\da-z_\\-]+",
												"description":"统一为目标表添加前缀，例如在构建分层数仓用于为ods层目标表统一添加前缀,例如：`ods_erp_`,例子:ods_",
												"type":"string"
											},
											"$id":{
												"const":"com.qlangtech.tis.plugin.datax.MySQLAutoCreateTable",
												"description":"代表本`oneOf`之一的标识符",
												"type":"string"
											}
										},
										"required":[
											"addComment",
											"$id"
										]
									},
									{
										"additionalProperties":false,
										"type":"object",
										"properties":{
											"aliasPrefix":{
												"pattern":"[A-Z\\da-z_\\-]+",
												"description":"统一为目标表添加前缀，例如在构建分层数仓用于为ods层目标表统一添加前缀,例如：`ods_erp_`,例子:ods_",
												"type":"string"
											},
											"$id":{
												"const":"com.qlangtech.tis.plugin.datax.common.impl.NoneCreateTable",
												"description":"代表本`oneOf`之一的标识符",
												"type":"string"
											}
										},
										"required":[
											"$id"
										]
									}
								],
								"description":"\n解析Reader的元数据，自动生成Writer create table DDL语句，有三种选择：\n* `off`：关闭自动生成及同步目标端建表DDL语句，当目标端表实例已经存在可选择此选项。\n* `default`：打开动生成及自动执行目标端建表DDL语句，执行任务状态由程序自动控制毋需人为干涉。\n* `customized`：用户可自定义设置`自动执行目标端建表DDL语句逻辑`，如：是否需要生成列注释等。"
							},
							"session":{
								"description":"  DataX在获取Mysql连接时，执行session指定的SQL语句，修改当前connection session属性 ,例子:set session sql_mode='ANSI'",
								"type":"string"
							},
							"dbName":{
								"description":"\n需要让用户先创建插件实例，以新建实例的主键值作为属性的输入值。实例可选类型如下:\n1. MySQL-V5:hetero=datasource,impl=com.qlangtech.tis.plugin.ds.mysql.MySQLV5DataSourceFactory\n2. MySQL-V8:hetero=datasource,impl=com.qlangtech.tis.plugin.ds.mysql.MySQLV8DataSourceFactory",
								"type":"string"
							},
							"writeMode":{
								"default":"replace",
								"description":"\n控制写入数据到目标表采用 `insert into` 或者 `replace into` 或者 `ON DUPLICATE KEY UPDATE` 语句\n `default`:\"replace\"",
								"type":"string"
							},
							"batchSize":{
								"default":1000,
								"pattern":"-?[1-9]{1}[\\d]{0,}|0",
								"description":" * 描述：一次性批量提交的记录数大小，该值可以极大减少DataX与Mysql的网络交互次数，并提升整体吞吐量。但是该值设置过大可能会造成DataX运行进程OOM情况。\n `default`:1000",
								"type":"integer"
							},
							"preSql":{
								"description":" 描述：写入数据到目的表前，会先执行这里的标准语句。如果 Sql 中有你需要操作到的表名称，请使用 `@table` 表示，这样在实际执行 Sql 语句时，会对变量按照实际表名称进行替换。比如你的任务是要写入到目的端的100个同构分表(表名称为:datax_00,datax01, ... datax_98,datax_99)，并且你希望导入数据前，先对表中数据进行删除操作，那么你可以这样配置：`\"preSql\":[\"delete from 表名\"]`，效果是：在执行到每个表写入数据前，会先执行对应的 delete from 对应表名称,例子:delete from @table",
								"type":"string"
							}
						},
						"required":[
							"template",
							"autoCreateTable",
							"dbName",
							"writeMode"
						]
					}
				},
				"required":[
					"impl",
					"vals"
				]
			},
			"name":"MySQL",
			"strict":true
		},
		"displayName":"MySQL",
		"fieldsDescText":"\n1. `impl` : concrete plugin implement class\n2. `vals.dbName` : \n   \n   需要让用户先创建插件实例，以新建实例的主键值作为属性的输入值。实例可选类型如下:\n   1. MySQL-V5:hetero=datasource,impl=com.qlangtech.tis.plugin.ds.mysql.MySQLV5DataSourceFactory\n   2. MySQL-V8:hetero=datasource,impl=com.qlangtech.tis.plugin.ds.mysql.MySQLV8DataSourceFactory\n3. `vals.writeMode` : \n   \n   控制写入数据到目标表采用 `insert into` 或者 `replace into` 或者 `ON DUPLICATE KEY UPDATE` 语句\n    `default`:\"replace\"\n4. `vals.preSql` :  描述：写入数据到目的表前，会先执行这里的标准语句。如果 Sql 中有你需要操作到的表名称，请使用 `@table` 表示，这样在实际执行 Sql 语句时，会对变量按照实际表名称进行替换。比如你的任务是要写入到目的端的100个同构分表(表名称为:datax_00,datax01, ... datax_98,datax_99)，并且你希望导入数据前，先对表中数据进行删除操作，那么你可以这样配置：`\"preSql\":[\"delete from 表名\"]`，效果是：在执行到每个表写入数据前，会先执行对应的 delete from 对应表名称,例子:delete from @table\n5. `vals.postSql` :  写入数据到目的表后，会执行这里的标准语句。（原理同 preSql ）\n6. `vals.session` :   DataX在获取Mysql连接时，执行session指定的SQL语句，修改当前connection session属性 ,例子:set session sql_mode='ANSI'\n7. `vals.autoCreateTable` : \n   解析Reader的元数据，自动生成Writer create table DDL语句，有三种选择：\n   * `off`：关闭自动生成及同步目标端建表DDL语句，当目标端表实例已经存在可选择此选项。\n   * `default`：打开动生成及自动执行目标端建表DDL语句，执行任务状态由程序自动控制毋需人为干涉。\n   * `customized`：用户可自定义设置`自动执行目标端建表DDL语句逻辑`，如：是否需要生成列注释等。\n   * `$id`属性为:on\n      1. `vals.autoCreateTable.addComment` : 在建表DDL上添加列注释，需要依赖源端表列是否定义注释，如源端列上没有列注释，则目标端建表列DDL上也没有列注释\n         * `$id`属性为:off\n            1. `vals.autoCreateTable.addComment.$id` : 代表本`oneOf`之一的标识符\n         * `$id`属性为:on\n            1. `vals.autoCreateTable.addComment.$id` : 代表本`oneOf`之一的标识符\n      2. `vals.autoCreateTable.aliasPrefix` : 统一为目标表添加前缀，例如在构建分层数仓用于为ods层目标表统一添加前缀,例如：`ods_erp_`,例子:ods_\n      3. `vals.autoCreateTable.$id` : 代表本`oneOf`之一的标识符\n   * `$id`属性为:off\n      1. `vals.autoCreateTable.aliasPrefix` : 统一为目标表添加前缀，例如在构建分层数仓用于为ods层目标表统一添加前缀,例如：`ods_erp_`,例子:ods_\n      2. `vals.autoCreateTable.$id` : 代表本`oneOf`之一的标识符\n8. `vals.batchSize` : \n    * 描述：一次性批量提交的记录数大小，该值可以极大减少DataX与Mysql的网络交互次数，并提升整体吞吐量。但是该值设置过大可能会造成DataX运行进程OOM情况。\n    `default`:1000\n9. `vals.template` : \n   无特殊情况请不要修改模版内容，避免不必要的错误\n    `default`:\"com.qlangtech.tis.plugin.datax.DataxMySQLWriter.getDftTemplate()\""
	},
	"com.qlangtech.tis.plugin.ds.mysql.MySQLV5DataSourceFactory":{
		"impl":"com.qlangtech.tis.plugin.ds.mysql.MySQLV5DataSourceFactory",
		"jsonSchema":{
			"schema":{
				"additionalProperties":false,
				"type":"object",
				"properties":{
					"impl":{
						"const":"com.qlangtech.tis.plugin.ds.mysql.MySQLV5DataSourceFactory",
						"description":"concrete plugin implement class",
						"type":"string"
					},
					"vals":{
						"additionalProperties":false,
						"type":"object",
						"properties":{
							"encode":{
								"default":"utf8",
								"pattern":"[A-Z\\da-z_\\-]+",
								"description":"数据数据\n `default`:\"utf8\" 枚举说明：1.\"gbk\": GBK,2.\"utf8\": UTF-8",
								"type":"string",
								"enum":[
									"gbk",
									"utf8"
								]
							},
							"password":{
								"pattern":"^$|.*\\S.*",
								"description":"",
								"type":"string"
							},
							"port":{
								"default":3306,
								"pattern":"-?[1-9]{1}[\\d]{0,}|0",
								"description":"\n `default`:3306",
								"type":"integer"
							},
							"splitTableStrategy":{
								"oneOf":[
									{
										"additionalProperties":false,
										"type":"object",
										"properties":{
											"host":{
												"pattern":"[-A-Za-z0-9+&@#/%?=~_|!,.;]+[-A-Za-z0-9+&@#/%=~_|]",
												"description":"服务器节点连接地址，可以为IP或者域名,例子:192.168.28.200\n单数据源地址（仅当未启用分表时使用）。注意：此字段与分表策略中的 nodeDesc 完全无关。",
												"type":"string"
											},
											"$id":{
												"const":"com.qlangtech.tis.plugin.ds.NoneSplitTableStrategy",
												"description":"代表本`oneOf`之一的标识符",
												"type":"string"
											}
										},
										"required":[
											"host",
											"$id"
										]
									},
									{
										"additionalProperties":false,
										"type":"object",
										"properties":{
											"prefixWildcardStyle":{
												"default":false,
												"description":"使用前缀匹配的样式，在flink-cdc表前缀通配匹配的场景中使用\n* 选择`是`：在增量监听流程中使用`逻辑表`+`*`的方式对目标表监听，例如，逻辑表名为`base`,启动时使用`base*` 对数据库中 `base01`,`base02`启用增量监听，在运行期用户又增加了`base03`表则执行逻辑会自动对`base03`表开启监听\n* 选择`否`：在增量监听流程中使用物理表全匹配的方式进行匹配。在运行期用户增加的新的分表忽略，如需对新加的分表增量监听生效，需要重启增量执行管道。\n `default`:false 枚举说明：1.\"true\": 是,2.\"false\": 否",
												"type":"boolean",
												"enum":[
													true,
													false
												]
											},
											"tabPattern":{
												"description":"\n识别分表的正则式，默认识别分表策略为 `(tabname)_\\d+` , 如需使用其他分表策略，如带字母[a-z]的后缀则需要用户自定义\n\n`注意`：如输入自定义正则式，表达式中逻辑表名部分，必须要用括号括起来，不然无法从物理表名中抽取出逻辑表名。\n\n**可参考**：https://github.com/qlangtech/tis/issues/361",
												"type":"string"
											},
											"testTab":{
												"description":"提交表单用户测试，所填正则式是否能正确识别物理分表。输入需要识别的逻辑表名，点击‘校验’按钮会进行自动识别。,例子:orderdetail",
												"type":"string"
											},
											"nodeDesc":{
												"description":"\n将分布在多个数据库冗余节点中的物理表视作一个逻辑表，在数据同步管道中进行配置，输入框中可输入以下内容：\n\n* `192.168.28.200[00-07]` ： 单节点多库，导入 192.168.28.200:3306 节点的 order00,order01,order02,order03,order04,order05,order06,order078个库。也可以将节点描述写成：`192.168.28.200[0-7]`，则会导入 192.168.28.200:3306 节点的 order0,order1,order2,order3,order4,order5,order6,order78个库\n* `192.168.28.200[00-07],192.168.28.201[08-15]`：会导入 192.168.28.200:3306 节点的 order00,order01,order02,order03,order04,order05,order06,order078个库 和 192.168.28.201:3306 节点的 order08,order09,order10,order11,order12,order13,order14,order158个库，共计16个库\n\n[详细说明](http://tis.pub/docs/guide/datasource/multi-ds-rule)\n,例子:127.0.0.1[00-31],127.0.0.2[32-63],127.0.0.3,127.0.0.4[9],baisui.com[0-9]\n仅当用户明确提到分表、多节点、表后缀范围（如 [00-07]）时才填写此字段。",
												"type":"string"
											},
											"$id":{
												"const":"com.qlangtech.tis.plugin.ds.split.DefaultSplitTableStrategy",
												"description":"代表本`oneOf`之一的标识符",
												"type":"string"
											}
										},
										"required":[
											"prefixWildcardStyle",
											"testTab",
											"nodeDesc",
											"$id"
										]
									}
								],
								"description":"数据库中使用分表策略：\n* `off`：不启用分表策略\n* `on`: 启用分表策略。每张分表数据结构需要保证相同，且有规则的后缀作为物理表的分区规则，逻辑层面视为同一张表。如逻辑表`order` 对应的物理分表为：  `order_01`,`order_02`,`order_03`,`order_04`\n\n**注意**：若用户未提及分表、多节点、表后缀等关键词，默认选择 id = 'off'\n\n[详细说明](https://tis.pub/docs/guide/datasource/multi-table-rule/)\n若用户未提及分表、多节点、表后缀等关键词，默认选择 id = 'off'"
							},
							"dbName":{
								"pattern":"[A-Z\\da-z_\\-]+",
								"description":"数据库名,创建JDBC实例时用",
								"type":"string"
							},
							"name":{
								"pattern":"[A-Z\\da-z_\\-]+",
								"description":"数据源实例名称，请起一个有意义且唯一的名称",
								"type":"string"
							},
							"timeZone":{
								"oneOf":[
									{
										"additionalProperties":false,
										"type":"object",
										"properties":{
											"timeZone":{
												"description":"设置服务端所在时区编码,例子:example：Asia/Shanghai\n必须要符合java`java.time.ZoneId.of()`函数的解析规范",
												"type":"string"
											},
											"$id":{
												"const":"com.qlangtech.tis.plugin.timezone.CustomizeTISTimeZone",
												"description":"代表本`oneOf`之一的标识符",
												"type":"string"
											}
										},
										"required":[
											"timeZone",
											"$id"
										]
									},
									{
										"additionalProperties":false,
										"type":"object",
										"properties":{
											"timeZone":{
												"default":"com.qlangtech.tis.plugin.timezone.TISTimeZone.dftZoneId()",
												"description":"选择服务端所在时区\n `default`:\"com.qlangtech.tis.plugin.timezone.TISTimeZone.dftZoneId()\"",
												"type":"string"
											},
											"$id":{
												"const":"com.qlangtech.tis.plugin.timezone.DefaultTISTimeZone",
												"description":"代表本`oneOf`之一的标识符",
												"type":"string"
											}
										},
										"required":[
											"timeZone",
											"$id"
										]
									}
								],
								"description":"设置服务端所在时区，有两种输入方式：1. default 从下拉框中选择，2. customize：用户手动输入时区编码"
							},
							"extraParams":{
								"description":"例子:a=123&b=456",
								"type":"string"
							},
							"userName":{
								"default":"root",
								"pattern":"[A-Z\\da-z_\\-\\.\\$]+",
								"description":"\n `default`:\"root\"",
								"type":"string"
							},
							"useCompression":{
								"default":true,
								"description":"与服务端通信时采用zlib进行压缩，效果请参考[https://blog.csdn.net/Shadow_Light/article/details/100749537](https://blog.csdn.net/Shadow_Light/article/details/100749537)\n `default`:true 枚举说明：1.\"true\": 是,2.\"false\": 否",
								"type":"boolean",
								"enum":[
									true,
									false
								]
							}
						},
						"required":[
							"encode",
							"password",
							"port",
							"splitTableStrategy",
							"dbName",
							"name",
							"timeZone",
							"userName",
							"useCompression"
						]
					}
				},
				"required":[
					"impl",
					"vals"
				]
			},
			"name":"MySQL-V5",
			"strict":true
		},
		"displayName":"MySQL-V5",
		"fieldsDescText":"\n1. `impl` : concrete plugin implement class\n2. `vals.name` : 数据源实例名称，请起一个有意义且唯一的名称\n3. `vals.splitTableStrategy` : \n   数据库中使用分表策略：\n   * `off`：不启用分表策略\n   * `on`: 启用分表策略。每张分表数据结构需要保证相同，且有规则的后缀作为物理表的分区规则，逻辑层面视为同一张表。如逻辑表`order` 对应的物理分表为：  `order_01`,`order_02`,`order_03`,`order_04`\n   \n   **注意**：若用户未提及分表、多节点、表后缀等关键词，默认选择 id = 'off'\n   \n   [详细说明](https://tis.pub/docs/guide/datasource/multi-table-rule/)\n   若用户未提及分表、多节点、表后缀等关键词，默认选择 id = 'off'\n   * `$id`属性为:off\n      1. `vals.splitTableStrategy.host` : \n         服务器节点连接地址，可以为IP或者域名,例子:192.168.28.200\n         单数据源地址（仅当未启用分表时使用）。注意：此字段与分表策略中的 nodeDesc 完全无关。\n      2. `vals.splitTableStrategy.$id` : 代表本`oneOf`之一的标识符\n   * `$id`属性为:on\n      1. `vals.splitTableStrategy.nodeDesc` : \n         \n         将分布在多个数据库冗余节点中的物理表视作一个逻辑表，在数据同步管道中进行配置，输入框中可输入以下内容：\n         \n         * `192.168.28.200[00-07]` ： 单节点多库，导入 192.168.28.200:3306 节点的 order00,order01,order02,order03,order04,order05,order06,order078个库。也可以将节点描述写成：`192.168.28.200[0-7]`，则会导入 192.168.28.200:3306 节点的 order0,order1,order2,order3,order4,order5,order6,order78个库\n         * `192.168.28.200[00-07],192.168.28.201[08-15]`：会导入 192.168.28.200:3306 节点的 order00,order01,order02,order03,order04,order05,order06,order078个库 和 192.168.28.201:3306 节点的 order08,order09,order10,order11,order12,order13,order14,order158个库，共计16个库\n         \n         [详细说明](http://tis.pub/docs/guide/datasource/multi-ds-rule)\n         ,例子:127.0.0.1[00-31],127.0.0.2[32-63],127.0.0.3,127.0.0.4[9],baisui.com[0-9]\n         仅当用户明确提到分表、多节点、表后缀范围（如 [00-07]）时才填写此字段。\n      2. `vals.splitTableStrategy.tabPattern` : \n         \n         识别分表的正则式，默认识别分表策略为 `(tabname)_\\d+` , 如需使用其他分表策略，如带字母[a-z]的后缀则需要用户自定义\n         \n         `注意`：如输入自定义正则式，表达式中逻辑表名部分，必须要用括号括起来，不然无法从物理表名中抽取出逻辑表名。\n         \n         **可参考**：https://github.com/qlangtech/tis/issues/361\n      3. `vals.splitTableStrategy.testTab` : 提交表单用户测试，所填正则式是否能正确识别物理分表。输入需要识别的逻辑表名，点击‘校验’按钮会进行自动识别。,例子:orderdetail\n      4. `vals.splitTableStrategy.prefixWildcardStyle` : \n         \n         使用前缀匹配的样式，在flink-cdc表前缀通配匹配的场景中使用\n         * 选择`是`：在增量监听流程中使用`逻辑表`+`*`的方式对目标表监听，例如，逻辑表名为`base`,启动时使用`base*` 对数据库中 `base01`,`base02`启用增量监听，在运行期用户又增加了`base03`表则执行逻辑会自动对`base03`表开启监听\n         * 选择`否`：在增量监听流程中使用物理表全匹配的方式进行匹配。在运行期用户增加的新的分表忽略，如需对新加的分表增量监听生效，需要重启增量执行管道。\n          `default`:false\n      5. `vals.splitTableStrategy.$id` : 代表本`oneOf`之一的标识符\n4. `vals.port` : \n   \n    `default`:3306\n5. `vals.dbName` : 数据库名,创建JDBC实例时用\n6. `vals.userName` : \n   \n    `default`:\"root\"\n7. `vals.password`\n8. `vals.timeZone` : 设置服务端所在时区，有两种输入方式：1. default 从下拉框中选择，2. customize：用户手动输入时区编码\n   * `$id`属性为:customize\n      1. `vals.timeZone.timeZone` : \n         设置服务端所在时区编码,例子:example：Asia/Shanghai\n         必须要符合java`java.time.ZoneId.of()`函数的解析规范\n      2. `vals.timeZone.$id` : 代表本`oneOf`之一的标识符\n   * `$id`属性为:default\n      1. `vals.timeZone.timeZone` : \n         选择服务端所在时区\n          `default`:\"com.qlangtech.tis.plugin.timezone.TISTimeZone.dftZoneId()\"\n      2. `vals.timeZone.$id` : 代表本`oneOf`之一的标识符\n9. `vals.useCompression` : \n   \n   与服务端通信时采用zlib进行压缩，效果请参考[https://blog.csdn.net/Shadow_Light/article/details/100749537](https://blog.csdn.net/Shadow_Light/article/details/100749537)\n    `default`:true\n10. `vals.encode` : \n   数据数据\n    `default`:\"utf8\"\n11. `vals.extraParams` : 例子:a=123&b=456"
	},
	"com.qlangtech.tis.plugin.datax.transformer.RecordTransformerRules":{
		"impl":"com.qlangtech.tis.plugin.datax.transformer.RecordTransformerRules",
		"jsonSchema":{
			"schema":{
				"additionalProperties":false,
				"type":"object",
				"properties":{
					"impl":{
						"const":"com.qlangtech.tis.plugin.datax.transformer.RecordTransformerRules",
						"description":"concrete plugin implement class",
						"type":"string"
					},
					"vals":{
						"additionalProperties":false,
						"type":"object",
						"properties":{
							"rules":{
								"description":"",
								"type":"array"
							}
						}
					}
				},
				"required":[
					"impl",
					"vals"
				]
			},
			"name":"RecordTransformerRules",
			"strict":true
		},
		"displayName":"RecordTransformerRules",
		"fieldsDescText":"\n1. `impl` : concrete plugin implement class\n2. `vals.rules`"
	}
}
```
