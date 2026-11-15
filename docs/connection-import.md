# 连接导入与批量归类

在连接管理的新增/批量操作菜单中选择“批量导入链接”。支持以下文件，每次选择一个主配置文件，合计最大 10 MB、最多 5000 条连接。

| 来源 | 主配置文件 | 密码迁移 |
| --- | --- | --- |
| DBStudio | 使用下载的 `.xlsx` 模板 | Excel 不包含密码，可在连接详情中填写 |
| Navicat | “文件 → 导出连接”生成的 `.ncx` | 导出时包含密码后，尝试恢复已知 Blowfish / AES 格式 |
| DBeaver | 项目 `.dbeaver` 目录中的 `data-sources*.json` | 可附加同目录的 `credentials-config.json`；按来源连接 ID 匹配数据库凭据 |

不支持旧版 DBeaver XML、项目压缩包或自动读取其他应用的本机配置。密码兼容性按已验证的格式处理，不保证所有产品版本或加密模式都可恢复。主密码、系统凭据库或未知格式保护的密码需要手动填写；不会把密文当成密码。

## 批量归类

外部连接默认不分配系统、环境。来源文件夹和原始连接类型只用作筛选线索，不自动套用 DBStudio 分类。

1. 选择文件后进入“整理并导入”。默认显示搜索，点击“筛选”可展开来源文件夹、数据库类型和仅未归类条件；点击摘要中的“更新”或“待处理”也可筛选。
2. 勾选单条或当前页后显示批量操作栏，可选择全部筛选结果、归类或移除。跨页选择保留，改变筛选条件则清空勾选。
3. 点击“归类所选”，或通过“更多 → 归类未归类连接”，选择或输入系统、环境后应用。切换目标系统会清空目标环境。
4. 在同一张四列表格中立即查看目标分类、新增/更新和密码状态。点击“详情”编辑参数、查看完整问题或按需展开密码设置；摘要右侧“更多”中提供可选的批量连接测试和目录刷新。
5. 确认导入后才创建分类、保存连接，成功后关闭窗口并通知新增、更新数量。取消不会写入目录。已有分类的 Excel 可直接确认；返回选择文件不会清空草稿。

“系统 + 环境 + 连接名称”相同的记录将更新已有连接；同一次导入内的重名会阻止提交。目录发生并发变化时提交会失败，可使用“刷新目录并重新校验”，保留分类和密码后重新检查更新目标。

## 密码与兼容性

恢复的密码默认勾选“记住”，持久化到现有系统凭据库，可取消勾选以仅在本次运行中使用。重新归类不会丢失已恢复或手动填写的密码。关闭导入窗口会清理草稿中的密码引用，普通连接配置和 Excel 导出不包含密码。

映射现有 MySQL、Oracle 和明确标识的 OceanBase Oracle 驱动字段。支持 Oracle Service Name / SID 及常见简单 JDBC URL；DBeaver URL 优先于同一配置中的地址字段。不支持的数据库类型保留在预览中，缺失主机/用户名要求补填，不默认为本机/root。

SSH、TLS、代理、特殊认证、TNS/OCI、复杂 URL 或无法等价迁移的 JDBC/会话配置会产生阻塞错误。可以移除此项后继续导入其余连接，不能通过重新归类或普通编辑消除该错误。首期不新增驱动或隧道能力。

## 实现与验证

- `ExternalConnectionParser` 将 NCX/XML 和 DBeaver/JSON 转换为统一草稿；XML 禁用 DTD 和外部实体。
- `ConnectionImportCredentials` 只处理已知格式的读取，不作为新的密码存储机制。
- 复用 `ConnectionWorkbookService` 的校验、目录匹配、版本检查、事务和密码库回滚。预览 multipart 保留 `file`，增加可选 `credentialsFile`；提交行保留来源与结构化问题，由后端重新校验。
- 前端统一列表每页 100 条；单测覆盖 5000 条分页、筛选跨页选择、密码保留、无写入取消和兼容性错误保留。

定向验证命令：

```sh
./mvnw -pl server-app -am test -Dtest=ConnectionWorkbookServiceTest,ExternalConnectionImportTest,ConnectionImportApiTest -Dsurefire.failIfNoSpecifiedTests=false -Dexec.skip=true
npm --prefix editor-web run test -- src/components/ConnectionImportDialog.test.ts src/components/ConnectionImportClassification.test.ts
cd editor-web
npm run test:e2e -- e2e/connection-import.spec.ts
npm run build
```

密码格式参考：[Navicat 原始格式研究和测试向量](https://github.com/HyperSine/how-does-navicat-encrypt-password)、[DBeaver 凭据序列化](https://github.com/dbeaver/dbeaver/blob/24.3.0/plugins/org.jkiss.dbeaver.registry/src/org/jkiss/dbeaver/registry/DataSourceSerializerModern.java)、[DBeaver AES 文件格式](https://github.com/dbeaver/dbeaver/blob/24.3.0/plugins/org.jkiss.dbeaver.model/src/org/jkiss/dbeaver/model/impl/app/DefaultValueEncryptor.java)。测试只使用公开向量和合成凭据，不包含用户配置或真实密码。
