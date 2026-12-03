# DBStudio 图标盘点与重绘记录

## 范围与设计约定

本次完整盘点应用图标，重绘范围为图标按钮、按钮内部的选中标记及带图标的操作菜单项。对象树类型图标、输入框搜索/日期装饰、发布说明插画、空状态、Monaco、品牌与加载动效保持原状。无公开定制入口的组件库内部图标保持原状。

业务按钮直接引用 `editor-web/src/icons` 中的语义组件，不建立 Element Plus 图标兼容模块、不设置图标包别名、不修改依赖源码。原图标包继续供未改动部分使用。删除原先未使用的 ChatLineRound、Comment 等导入。

自绘 SVG 使用 24×24 网格、2px 描边、圆形端点/连接处、至少 1px 边缘留白，颜色继承 `currentColor`。参考 [Lucide 设计规范](https://lucide.dev/contribute/icons/specification) 和 [Vue 组件实现](https://github.com/lucide-icons/lucide/blob/main/packages/vue/src/Icon.ts)，图形为项目内绘制的几何节点。

左侧“数据库对象”“连接管理”使用 22×22px 图标，按钮保持 32×32px。其他位置继承现有控件字号，浮窗按钮为 15px、状态栏按钮为 12px。切换按钮显示目标操作；排序图标表示当前状态，提示说明下次动作。

## 自绘图标与实际用途

下表包含全部自绘组件、设计理由和调用位置。图标节点保存在 `editor-web/src/icons/index.ts`，无需动态名称查找或兜底图标。

| 语义组件 | 实际功能与绘制理由 | 引用位置 |
|---|---|---|
| `NewQueryIcon` | **新建查询**：文档轮廓加加号，表示新建 SQL 查询标签。 | [App.vue:25](../editor-web/src/App.vue#L25) |
| `OpenSqlIcon` | **打开 SQL**：文档与打开的文件夹组合，表示从文件载入 SQL。 | [App.vue:28](../editor-web/src/App.vue#L28) |
| `SaveSqlIcon` | **保存 SQL**：存储介质轮廓和写入区域，表示保存当前文档。 | [App.vue:42](../editor-web/src/App.vue#L42) |
| `FormatSqlIcon` | **格式化 SQL**：带星光闪烁的仙女棒（魔法棒），表示一键美化排版 SQL。 | [App.vue:48](../editor-web/src/App.vue#L48) |
| `CompactSqlIcon` | **压缩 SQL**：上下代码向中心单行收拢，表示压缩而非折叠面板。 | [App.vue:52](../editor-web/src/App.vue#L52) |
| `SqlUppercaseIcon` | **转换大写**：用矢量大写 A 直接表达字符大小写转换。 | [App.vue:57](../editor-web/src/App.vue#L57) |
| `SqlLowercaseIcon` | **转换小写**：用矢量小写 a 直接表达字符大小写转换。 | [App.vue:61](../editor-web/src/App.vue#L61) |
| `SqlInIcon` | **转换为 IN 条件**：括号中的多项值，表示将选中内容组成集合条件。 | [App.vue:65](../editor-web/src/App.vue#L65) |
| `LineCommentIcon` | **单行注释**：两个短横组成 SQL 单行注释前缀，配合代码行。 | [App.vue:70](../editor-web/src/App.vue#L70) |
| `BlockCommentIcon` | **块注释**：斜线与星号包围代码行，表示 SQL 块注释。 | [App.vue:74](../editor-web/src/App.vue#L74) |
| `ExecuteSqlIcon` | **执行 SQL**：指向右侧的播放三角，表示开始执行。 | [App.vue:89](../editor-web/src/App.vue#L89) |
| `StopExecutionIcon` | **取消执行**：停止方块表示中止运行，与关闭窗口的叉号区分。 | [App.vue:80](../editor-web/src/App.vue#L80) |
| `CommitTransactionIcon` | **提交事务**：数据库与确认标记组合，表示持久化当前事务。 | [App.vue:104](../editor-web/src/App.vue#L104) |
| `RollbackTransactionIcon` | **回滚事务**：数据库与返回箭头组合，区别于撤销本地草稿。 | [App.vue:109](../editor-web/src/App.vue#L109) |
| `ImportDataIcon` | **导入 CSV / TSV**：箭头进入表格，表示将外部数据导入数据库。 | [App.vue:123](../editor-web/src/App.vue#L123) |
| `ExportDataIcon` | **导出结果**：箭头离开表格，表示导出结果数据。 | [ResultPanel.vue:145](../editor-web/src/components/ResultPanel.vue#L145) |
| `QueryHistoryIcon` | **查询历史**：时钟与记录行组合，表示已执行查询的记录。 | [App.vue:124](../editor-web/src/App.vue#L124) |
| `TaskManagerIcon` | **任务管理器**：带核对项的任务列表，表示查看后台任务。 | [App.vue:125](../editor-web/src/App.vue#L125) |
| `SettingsIcon` | **设置**：围绕中心轴的机械调节轮廓，表示应用设置。 | [App.vue:126](../editor-web/src/App.vue#L126) |
| `ExitAppIcon` | **退出应用**：箭头离开门框，区别于强制断开数据库连接。 | [App.vue:127](../editor-web/src/App.vue#L127) |
| `DatabaseObjectsIcon` | **数据库对象导航**：数据库圆柱与分层数据轮廓，导航栏按 22px 显示。 | [App.vue:139](../editor-web/src/App.vue#L139) |
| `ConnectionManagerIcon` | **连接管理 / 连接筛选**：两个相连端点表达数据库连接，导航栏按 22px 显示。 | [App.vue:141](../editor-web/src/App.vue#L141)<br>[HistoryDrawer.vue:55](../editor-web/src/components/HistoryDrawer.vue#L55) |
| `MoreIcon` | **更多操作**：三个等距圆点，表示展开操作菜单。 | [App.vue:119](../editor-web/src/App.vue#L119)<br>[WorkspaceChooser.vue:30](../editor-web/src/components/WorkspaceChooser.vue#L30) |
| `SunIcon` | **切换亮色主题**：太阳及光线，表示亮色模式。 | [App.vue:132](../editor-web/src/App.vue#L132)<br>[AppearanceColorSchemeDrawer.vue:11](../editor-web/src/components/AppearanceColorSchemeDrawer.vue#L11)<br>[SettingsDrawer.vue:12](../editor-web/src/components/SettingsDrawer.vue#L12) |
| `MoonIcon` | **切换深色主题**：月牙轮廓，表示深色模式。 | [App.vue:132](../editor-web/src/App.vue#L132)<br>[AppearanceColorSchemeDrawer.vue:12](../editor-web/src/components/AppearanceColorSchemeDrawer.vue#L12)<br>[SettingsDrawer.vue:13](../editor-web/src/components/SettingsDrawer.vue#L13) |
| `FollowSystemIcon` | **主题跟随系统**：显示器和支架，表示使用操作系统主题设置。 | [SettingsDrawer.vue:11](../editor-web/src/components/SettingsDrawer.vue#L11) |
| `CloseIcon` | **关闭**：两条交叉线关闭当前面板或对话框，不表示停止执行。 | [App.vue:1052, 1093, 1517, 1556, 1602, 1624, 1638, 1935, 2582, 2631, 2641, 2646, 2862, 2882, 2924, 2974, 2987, 2998, 3385](../editor-web/src/App.vue#L1052)<br>[CsvImportDialog.vue:2](../editor-web/src/components/CsvImportDialog.vue#L2)<br>[ResultValueCompareDialog.vue:2](../editor-web/src/components/ResultValueCompareDialog.vue#L2)<br>[ObjectInspectorHost.vue:38](../editor-web/src/components/ObjectInspectorHost.vue#L38)<br>[ConnectionManagerPanel.vue:152, 169](../editor-web/src/components/ConnectionManagerPanel.vue#L152)<br>[ReleaseNotesDialog.vue:2](../editor-web/src/components/ReleaseNotesDialog.vue#L2)<br>[ResultSummaryFooter.vue:6](../editor-web/src/components/ResultSummaryFooter.vue#L6)<br>[WorkspaceChooser.vue:41](../editor-web/src/components/WorkspaceChooser.vue#L41)<br>[ResultColumnJumpPanel.vue:9](../editor-web/src/components/ResultColumnJumpPanel.vue#L9)<br>[ResultPanel.vue:296](../editor-web/src/components/ResultPanel.vue#L296)<br>[ResultValueDialog.vue:2](../editor-web/src/components/ResultValueDialog.vue#L2)<br>[ConnectionImportDialog.vue:2, 373](../editor-web/src/components/ConnectionImportDialog.vue#L2)<br>[CompletionSchemaDialog.vue:2](../editor-web/src/components/CompletionSchemaDialog.vue#L2)<br>[JdbcTaskManagerDrawer.vue:100, 218, 239](../editor-web/src/components/JdbcTaskManagerDrawer.vue#L100)<br>[ConnectionDialog.vue:2](../editor-web/src/components/ConnectionDialog.vue#L2)<br>[HistoryDetailDialog.vue:2](../editor-web/src/components/HistoryDetailDialog.vue#L2)<br>[ResultLargeValueDialog.vue:2](../editor-web/src/components/ResultLargeValueDialog.vue#L2)<br>[AppStatusBar.vue:75, 222](../editor-web/src/components/AppStatusBar.vue#L75) |
| `ClearIcon` | **清除输入**：圆圈中的叉号，表示清除输入或所选值。 | [App.vue:11](../editor-web/src/App.vue#L11)<br>[CsvImportDialog.vue:18](../editor-web/src/components/CsvImportDialog.vue#L18)<br>[ConnectionManagerPanel.vue:23](../editor-web/src/components/ConnectionManagerPanel.vue#L23)<br>[ObjectExplorer.vue:14](../editor-web/src/components/ObjectExplorer.vue#L14)<br>[ResultHeaderTools.vue:17, 20, 24](../editor-web/src/components/ResultHeaderTools.vue#L17)<br>[ResultColumnJumpPanel.vue:11](../editor-web/src/components/ResultColumnJumpPanel.vue#L11)<br>[SettingsDrawer.vue:90](../editor-web/src/components/SettingsDrawer.vue#L90)<br>[ResultPanel.vue:69](../editor-web/src/components/ResultPanel.vue#L69)<br>[HistoryDrawer.vue:19, 25, 38, 45, 57, 60, 63](../editor-web/src/components/HistoryDrawer.vue#L19)<br>[ConnectionImportDialog.vue:51, 159, 164](../editor-web/src/components/ConnectionImportDialog.vue#L51)<br>[CompletionSchemaDialog.vue:9](../editor-web/src/components/CompletionSchemaDialog.vue#L9)<br>[JdbcTaskManagerDrawer.vue:12](../editor-web/src/components/JdbcTaskManagerDrawer.vue#L12)<br>[ConnectionDialog.vue:10, 15, 28](../editor-web/src/components/ConnectionDialog.vue#L10) |
| `CheckIcon` | **菜单选中状态**：对勾表示当前选项已选中。 | [AppearanceColorSchemeDrawer.vue:28, 107, 116, 126](../editor-web/src/components/AppearanceColorSchemeDrawer.vue#L28)<br>[ResultPanel.vue:121, 124, 127, 130, 133](../editor-web/src/components/ResultPanel.vue#L121)<br>[AppStatusBar.vue:24, 28](../editor-web/src/components/AppStatusBar.vue#L24) |
| `ChevronDownIcon` | **展开选项**：向下折线表示展开菜单或选择列表。 | [App.vue:32](../editor-web/src/App.vue#L32)<br>[CsvImportDialog.vue:18](../editor-web/src/components/CsvImportDialog.vue#L18)<br>[AppearanceColorSchemeDrawer.vue:61, 65, 134](../editor-web/src/components/AppearanceColorSchemeDrawer.vue#L61)<br>[ResultHeaderTools.vue:17, 20](../editor-web/src/components/ResultHeaderTools.vue#L17)<br>[SettingsDrawer.vue:90, 123, 137, 152, 182, 218, 232, 247, 262, 279](../editor-web/src/components/SettingsDrawer.vue#L90)<br>[ResultPanel.vue:69, 116](../editor-web/src/components/ResultPanel.vue#L69)<br>[HistoryDrawer.vue:25, 57, 60, 63](../editor-web/src/components/HistoryDrawer.vue#L25)<br>[ConnectionImportDialog.vue:159, 164](../editor-web/src/components/ConnectionImportDialog.vue#L159)<br>[ConnectionDialog.vue:15, 24, 28](../editor-web/src/components/ConnectionDialog.vue#L15) |
| `ChevronUpIcon` | **增加数值**：向上折线用于上下排列的数值增减按钮。 | [AppearanceColorSchemeDrawer.vue:60, 64, 133](../editor-web/src/components/AppearanceColorSchemeDrawer.vue#L60)<br>[SettingsDrawer.vue:122, 136, 151, 181, 217, 231, 246, 261, 278](../editor-web/src/components/SettingsDrawer.vue#L122)<br>[ConnectionDialog.vue:23](../editor-web/src/components/ConnectionDialog.vue#L23) |
| `ChevronRightIcon` | **下一项 / 展开**：向右折线用于下一条记录、下一页、进入设置和展开树节点。 | [ConnectionManagerPanel.vue:25](../editor-web/src/components/ConnectionManagerPanel.vue#L25)<br>[ObjectExplorer.vue:16](../editor-web/src/components/ObjectExplorer.vue#L16)<br>[WorkspaceChooser.vue:25](../editor-web/src/components/WorkspaceChooser.vue#L25)<br>[SettingsDrawer.vue:18, 28, 201](../editor-web/src/components/SettingsDrawer.vue#L18)<br>[ResultPanel.vue:87](../editor-web/src/components/ResultPanel.vue#L87)<br>[HistoryDrawer.vue:41, 48, 104](../editor-web/src/components/HistoryDrawer.vue#L41)<br>[JdbcTaskManagerDrawer.vue:28](../editor-web/src/components/JdbcTaskManagerDrawer.vue#L28) |
| `ChevronLeftIcon` | **上一项**：向左折线用于上一条记录、上一页或上个月。 | [ResultPanel.vue:83](../editor-web/src/components/ResultPanel.vue#L83)<br>[HistoryDrawer.vue:40, 47, 104](../editor-web/src/components/HistoryDrawer.vue#L40) |
| `DoubleChevronLeftIcon` | **上一年**：双向左折线区别于日期面板的上个月。 | [HistoryDrawer.vue:42, 49](../editor-web/src/components/HistoryDrawer.vue#L42) |
| `DoubleChevronRightIcon` | **下一年**：双向右折线区别于日期面板的下个月。 | [HistoryDrawer.vue:43, 50](../editor-web/src/components/HistoryDrawer.vue#L43) |
| `CopyIcon` | **复制**：叠放的文档表达复制所选内容、备注或完整执行计划。 | [ExecutionPlanToolbar.vue:27](../editor-web/src/components/ExecutionPlanToolbar.vue#L27)<br>[ResultPanel.vue:140](../editor-web/src/components/ResultPanel.vue#L140)<br>[AppStatusBar.vue:84](../editor-web/src/components/AppStatusBar.vue#L84) |
| `RefreshIcon` | **刷新**：双循环箭头表示重新获取当前列表或对象树。 | [ObjectExplorer.vue:9](../editor-web/src/components/ObjectExplorer.vue#L9)<br>[WorkspaceChooser.vue:39](../editor-web/src/components/WorkspaceChooser.vue#L39)<br>[HistoryDrawer.vue:12](../editor-web/src/components/HistoryDrawer.vue#L12)<br>[JdbcTaskManagerDrawer.vue:16](../editor-web/src/components/JdbcTaskManagerDrawer.vue#L16) |
| `FilterIcon` | **筛选**：漏斗表示按条件过滤数据。 | [ResultHeaderTools.vue:11](../editor-web/src/components/ResultHeaderTools.vue#L11)<br>[HistoryDrawer.vue:22](../editor-web/src/components/HistoryDrawer.vue#L22) |
| `ResetFilterIcon` | **重置历史筛选**：漏斗加复位箭头，区别于刷新查询历史。 | [HistoryDrawer.vue:9](../editor-web/src/components/HistoryDrawer.vue#L9) |
| `CalendarIcon` | **按时间筛选**：日期格表示打开历史记录的时间筛选。 | [HistoryDrawer.vue:30](../editor-web/src/components/HistoryDrawer.vue#L30) |
| `SortNoneIcon` | **未排序**：双向排序箭头表示当前没有排序。 | [ResultHeaderTools.vue:50](../editor-web/src/components/ResultHeaderTools.vue#L50) |
| `SortAscendingIcon` | **当前升序**：上箭头与由短到长的数据行表示升序状态。 | [ResultHeaderTools.vue:50](../editor-web/src/components/ResultHeaderTools.vue#L50) |
| `SortDescendingIcon` | **当前降序**：下箭头与由长到短的数据行表示降序状态。 | [ResultHeaderTools.vue:50](../editor-web/src/components/ResultHeaderTools.vue#L50) |
| `ApplyChangesIcon` | **应用结果更改**：表格与确认标记表示执行当前结果草稿。 | [ResultPanel.vue:24](../editor-web/src/components/ResultPanel.vue#L24) |
| `UndoDraftIcon` | **撤销结果草稿**：表格与撤销箭头表示撤销最后一项本地更改。 | [ResultPanel.vue:31](../editor-web/src/components/ResultPanel.vue#L31) |
| `AddRowIcon` | **新增行**：表格行与加号表示新增记录草稿。 | [ResultPanel.vue:37](../editor-web/src/components/ResultPanel.vue#L37) |
| `RemoveRowIcon` | **删除行**：表格行与减号表示标记记录待删除。 | [ResultPanel.vue:44](../editor-web/src/components/ResultPanel.vue#L44) |
| `ChangeListIcon` | **变更清单**：文档中的加减标记表示查看旧值、新值及 SQL。 | [ResultPanel.vue:50](../editor-web/src/components/ResultPanel.vue#L50) |
| `EditResultIcon` | **结果编辑模式**：表格与铅笔表示切换结果编辑模式。 | [ResultPanel.vue:58](../editor-web/src/components/ResultPanel.vue#L58) |
| `RestoreColumnsIcon` | **复原列布局**：表头列与复位箭头表示恢复列布局。 | [ResultPanel.vue:67](../editor-web/src/components/ResultPanel.vue#L67) |
| `JumpColumnIcon` | **跳转列**：突出一列并用箭头指向，表示定位目标字段；功能区按钮与面板标题共用。 | [ResultPanel.vue:93](../editor-web/src/components/ResultPanel.vue#L93)<br>[ResultColumnJumpPanel.vue:4](../editor-web/src/components/ResultColumnJumpPanel.vue#L4) |
| `SingleRecordIcon` | **单个记录查看**：字段名与字段值分区的卡片表示单条记录。 | [ResultPanel.vue:98](../editor-web/src/components/ResultPanel.vue#L98) |
| `ResultTableIcon` | **返回结果表格**：多行多列表格表示从单记录返回表格。 | [ResultPanel.vue:98](../editor-web/src/components/ResultPanel.vue#L98) |
| `CompareRecordsIcon` | **比较记录**：两张并排记录用不同位置的字段线表达差异。 | [ResultPanel.vue:107](../editor-web/src/components/ResultPanel.vue#L107) |
| `AutoRefreshIcon` | **定时刷新**：循环箭头与时钟表示按周期自动刷新。 | [AppStatusBar.vue:15](../editor-web/src/components/AppStatusBar.vue#L15) |
| `LoadNextPageIcon` | **下一页数据**：数据行与下箭头表示追加下一页。 | [AppStatusBar.vue:34](../editor-web/src/components/AppStatusBar.vue#L34) |
| `LoadAllRowsIcon` | **获取全部数据**：多行数据与终点箭头表示加载剩余全部数据。 | [AppStatusBar.vue:38](../editor-web/src/components/AppStatusBar.vue#L38) |
| `PinIcon` | **固定面板**：图钉表示将窗口或面板固定。 | [ObjectInspectorHost.vue:35](../editor-web/src/components/ObjectInspectorHost.vue#L35)<br>[ResultColumnJumpPanel.vue:6](../editor-web/src/components/ResultColumnJumpPanel.vue#L6) |
| `UnpinIcon` | **取消固定**：划线图钉表示解除固定，随状态切换。 | [ObjectInspectorHost.vue:35](../editor-web/src/components/ObjectInspectorHost.vue#L35)<br>[ResultColumnJumpPanel.vue:6](../editor-web/src/components/ResultColumnJumpPanel.vue#L6) |
| `WindowOpacityIcon` | **窗口透明度**：重叠窗口及透叠区域表示不透明度调节。 | [ObjectInspectorHost.vue:22](../editor-web/src/components/ObjectInspectorHost.vue#L22) |
| `NewWorkspaceIcon` | **新建工作空间**：工作区窗口与加号表示创建独立空间。 | [WorkspaceChooser.vue:8](../editor-web/src/components/WorkspaceChooser.vue#L8) |
| `RenameIcon` | **重命名**：名称行与铅笔表示修改名称。 | [WorkspaceChooser.vue:33](../editor-web/src/components/WorkspaceChooser.vue#L33) |
| `DeleteItemIcon` | **删除项目**：带提手的垃圾桶表示删除工作空间或移除待导入连接。 | [WorkspaceChooser.vue:34](../editor-web/src/components/WorkspaceChooser.vue#L34)<br>[ConnectionImportDialog.vue:117](../editor-web/src/components/ConnectionImportDialog.vue#L117) |
| `ClearCacheIcon` | **清理补全缓存**：缓存块与擦除标记表示清理缓存数据。 | [SettingsDrawer.vue:195](../editor-web/src/components/SettingsDrawer.vue#L195) |
| `ClearHistoryIcon` | **清理过期线程数据**：记录列表与擦除标记表示清理过期线程记录。 | [JdbcTaskManagerDrawer.vue:14](../editor-web/src/components/JdbcTaskManagerDrawer.vue#L14) |
| `DownloadTemplateIcon` | **下载导入模板**：表格文件与下载箭头表示获取结构化导入模板。 | [ConnectionImportDialog.vue:16](../editor-web/src/components/ConnectionImportDialog.vue#L16) |
| `ExportConnectionsIcon` | **导出连接配置**：连接端点与输出箭头表示导出所选连接。 | [ConnectionManagerPanel.vue:49](../editor-web/src/components/ConnectionManagerPanel.vue#L49) |
| `TestConnectionIcon` | **测试连通性**：连接端点与确认标记表示检查是否可连接。 | [ConnectionImportDialog.vue:55, 114](../editor-web/src/components/ConnectionImportDialog.vue#L55) |
| `ProbeConnectionIcon` | **线程探活**：连接端点中的脉冲表示探测当前线程是否存活。 | [JdbcTaskManagerDrawer.vue:58](../editor-web/src/components/JdbcTaskManagerDrawer.vue#L58) |
| `DisconnectIcon` | **强制断开线程**：断开的连接端点表示终止数据库连接。 | [JdbcTaskManagerDrawer.vue:63](../editor-web/src/components/JdbcTaskManagerDrawer.vue#L63) |
| `EditConnectionIcon` | **编辑导入信息**：连接端点与铅笔表示修改待导入连接信息。 | [ConnectionImportDialog.vue:112](../editor-web/src/components/ConnectionImportDialog.vue#L112) |
| `AddSnippetIcon` | **新增 SQL 片段**：代码括号与加号表示新建补全片段。 | [SqlSnippetSettingsDrawer.vue:47](../editor-web/src/components/SqlSnippetSettingsDrawer.vue#L47) |
| `ManageConnectionsIcon` | **新增或批量管理连接**：连接目录分组和新增标记表达管理目录菜单入口。 | [ConnectionManagerPanel.vue:7](../editor-web/src/components/ConnectionManagerPanel.vue#L7) |
| `ExpandPlanIcon` | **展开全部计划节点**：树分支与下展开符号表示展开执行计划。 | [ExecutionPlanToolbar.vue:8](../editor-web/src/components/ExecutionPlanToolbar.vue#L8) |
| `CollapsePlanIcon` | **折叠全部计划节点**：树分支与上收拢符号表示折叠执行计划。 | [ExecutionPlanToolbar.vue:13](../editor-web/src/components/ExecutionPlanToolbar.vue#L13) |
| `PlanTextIcon` | **查看计划原始文本**：包含文本行的文档表示切换到原始计划。 | [ExecutionPlanToolbar.vue:20](../editor-web/src/components/ExecutionPlanToolbar.vue#L20) |
| `PlanTreeIcon` | **查看树形计划**：父子节点和分支表示切换到树形计划。 | [ExecutionPlanToolbar.vue:20](../editor-web/src/components/ExecutionPlanToolbar.vue#L20) |
| `ShowPasswordIcon` | **显示密码**：眼睛表示将隐藏的密码显示出来。 | [ConnectionImportDialog.vue:77, 176](../editor-web/src/components/ConnectionImportDialog.vue#L77)<br>[ConnectionDialog.vue:33](../editor-web/src/components/ConnectionDialog.vue#L33) |
| `HidePasswordIcon` | **隐藏密码**：划线眼睛表示将当前明文密码隐藏。 | [ConnectionImportDialog.vue:77, 176](../editor-web/src/components/ConnectionImportDialog.vue#L77)<br>[ConnectionDialog.vue:33](../editor-web/src/components/ConnectionDialog.vue#L33) |
| `WorkspaceIcon` | **打开工作空间**：带侧栏的工作区窗口表示进入该工作空间。 | [WorkspaceChooser.vue:17](../editor-web/src/components/WorkspaceChooser.vue#L17) |
| `StatusSuccessIcon` | **系统状态：成功**：圆圈对勾表示系统通知成功状态。 | [AppStatusBar.vue:183](../editor-web/src/components/AppStatusBar.vue#L183) |
| `StatusWarningIcon` | **系统状态：警告**：三角叹号表示系统通知警告状态。 | [AppStatusBar.vue:181](../editor-web/src/components/AppStatusBar.vue#L181) |
| `StatusErrorIcon` | **系统状态：错误**：八边形叉号区别于警告和普通关闭操作。 | [AppStatusBar.vue:180](../editor-web/src/components/AppStatusBar.vue#L180) |
| `StatusInfoIcon` | **系统状态：信息**：圆圈信息符号表示系统通知普通消息。 | [AppStatusBar.vue:184](../editor-web/src/components/AppStatusBar.vue#L184) |

## 控件公开入口的替换位置

以下包括业务 `icon` 属性、对话框关闭、清除输入、选择列表展开、树展开、分页、密码可见性、日期导航和数值增减。每一项都通过公开属性或插槽接入。

| 位置 | 图标 / 公开入口 |
|---|---|
| [App.vue:11](../editor-web/src/App.vue#L11) | `ClearIcon` |
| [App.vue:25](../editor-web/src/App.vue#L25) | `NewQueryIcon` |
| [App.vue:28](../editor-web/src/App.vue#L28) | `OpenSqlIcon` |
| [App.vue:32](../editor-web/src/App.vue#L32) | `ChevronDownIcon` |
| [App.vue:42](../editor-web/src/App.vue#L42) | `SaveSqlIcon` |
| [App.vue:48](../editor-web/src/App.vue#L48) | `FormatSqlIcon` |
| [App.vue:52](../editor-web/src/App.vue#L52) | `CompactSqlIcon` |
| [App.vue:57](../editor-web/src/App.vue#L57) | `SqlUppercaseIcon` |
| [App.vue:61](../editor-web/src/App.vue#L61) | `SqlLowercaseIcon` |
| [App.vue:65](../editor-web/src/App.vue#L65) | `SqlInIcon` |
| [App.vue:70](../editor-web/src/App.vue#L70) | `LineCommentIcon` |
| [App.vue:74](../editor-web/src/App.vue#L74) | `BlockCommentIcon` |
| [App.vue:80](../editor-web/src/App.vue#L80) | `StopExecutionIcon` |
| [App.vue:104](../editor-web/src/App.vue#L104) | `CommitTransactionIcon` |
| [App.vue:109](../editor-web/src/App.vue#L109) | `RollbackTransactionIcon` |
| [App.vue:119](../editor-web/src/App.vue#L119) | `MoreIcon` |
| [App.vue:123](../editor-web/src/App.vue#L123) | `ImportDataIcon` |
| [App.vue:124](../editor-web/src/App.vue#L124) | `QueryHistoryIcon` |
| [App.vue:125](../editor-web/src/App.vue#L125) | `TaskManagerIcon` |
| [App.vue:126](../editor-web/src/App.vue#L126) | `SettingsIcon` |
| [App.vue:127](../editor-web/src/App.vue#L127) | `ExitAppIcon` |
| [App.vue:132](../editor-web/src/App.vue#L132) | `app.theme === 'dark' ? SunIcon : MoonIcon` |
| [App.vue:139](../editor-web/src/App.vue#L139) | `DatabaseObjectsIcon` |
| [App.vue:141](../editor-web/src/App.vue#L141) | `ConnectionManagerIcon` |
| [CsvImportDialog.vue:2](../editor-web/src/components/CsvImportDialog.vue#L2) | `CloseIcon` |
| [CsvImportDialog.vue:18](../editor-web/src/components/CsvImportDialog.vue#L18) | `ChevronDownIcon, ClearIcon` |
| [ResultValueCompareDialog.vue:2](../editor-web/src/components/ResultValueCompareDialog.vue#L2) | `CloseIcon` |
| [AppearanceColorSchemeDrawer.vue:60](../editor-web/src/components/AppearanceColorSchemeDrawer.vue#L60) | `increase-icon` |
| [AppearanceColorSchemeDrawer.vue:61](../editor-web/src/components/AppearanceColorSchemeDrawer.vue#L61) | `decrease-icon` |
| [AppearanceColorSchemeDrawer.vue:64](../editor-web/src/components/AppearanceColorSchemeDrawer.vue#L64) | `increase-icon` |
| [AppearanceColorSchemeDrawer.vue:65](../editor-web/src/components/AppearanceColorSchemeDrawer.vue#L65) | `decrease-icon` |
| [AppearanceColorSchemeDrawer.vue:133](../editor-web/src/components/AppearanceColorSchemeDrawer.vue#L133) | `increase-icon` |
| [AppearanceColorSchemeDrawer.vue:134](../editor-web/src/components/AppearanceColorSchemeDrawer.vue#L134) | `decrease-icon` |
| [ConnectionManagerPanel.vue:7](../editor-web/src/components/ConnectionManagerPanel.vue#L7) | `ManageConnectionsIcon` |
| [ConnectionManagerPanel.vue:23](../editor-web/src/components/ConnectionManagerPanel.vue#L23) | `ClearIcon` |
| [ConnectionManagerPanel.vue:25](../editor-web/src/components/ConnectionManagerPanel.vue#L25) | `ChevronRightIcon` |
| [ConnectionManagerPanel.vue:49](../editor-web/src/components/ConnectionManagerPanel.vue#L49) | `ExportConnectionsIcon` |
| [ObjectExplorer.vue:9](../editor-web/src/components/ObjectExplorer.vue#L9) | `RefreshIcon` |
| [ObjectExplorer.vue:14](../editor-web/src/components/ObjectExplorer.vue#L14) | `ClearIcon` |
| [ObjectExplorer.vue:16](../editor-web/src/components/ObjectExplorer.vue#L16) | `ChevronRightIcon` |
| [ExecutionPlanToolbar.vue:8](../editor-web/src/components/ExecutionPlanToolbar.vue#L8) | `ExpandPlanIcon` |
| [ExecutionPlanToolbar.vue:13](../editor-web/src/components/ExecutionPlanToolbar.vue#L13) | `CollapsePlanIcon` |
| [ExecutionPlanToolbar.vue:20](../editor-web/src/components/ExecutionPlanToolbar.vue#L20) | `mode === 'tree' ? PlanTextIcon : PlanTreeIcon` |
| [ExecutionPlanToolbar.vue:27](../editor-web/src/components/ExecutionPlanToolbar.vue#L27) | `CopyIcon` |
| [ReleaseNotesDialog.vue:2](../editor-web/src/components/ReleaseNotesDialog.vue#L2) | `CloseIcon` |
| [ResultHeaderTools.vue:4](../editor-web/src/components/ResultHeaderTools.vue#L4) | `sortIcon` |
| [ResultHeaderTools.vue:11](../editor-web/src/components/ResultHeaderTools.vue#L11) | `FilterIcon` |
| [ResultHeaderTools.vue:17](../editor-web/src/components/ResultHeaderTools.vue#L17) | `ChevronDownIcon, ClearIcon` |
| [ResultHeaderTools.vue:20](../editor-web/src/components/ResultHeaderTools.vue#L20) | `ChevronDownIcon, ClearIcon` |
| [ResultHeaderTools.vue:24](../editor-web/src/components/ResultHeaderTools.vue#L24) | `ClearIcon` |
| [WorkspaceChooser.vue:8](../editor-web/src/components/WorkspaceChooser.vue#L8) | `NewWorkspaceIcon` |
| [WorkspaceChooser.vue:30](../editor-web/src/components/WorkspaceChooser.vue#L30) | `MoreIcon` |
| [WorkspaceChooser.vue:33](../editor-web/src/components/WorkspaceChooser.vue#L33) | `RenameIcon` |
| [WorkspaceChooser.vue:34](../editor-web/src/components/WorkspaceChooser.vue#L34) | `DeleteItemIcon` |
| [WorkspaceChooser.vue:39](../editor-web/src/components/WorkspaceChooser.vue#L39) | `RefreshIcon` |
| [WorkspaceChooser.vue:41](../editor-web/src/components/WorkspaceChooser.vue#L41) | `CloseIcon` |
| [ResultColumnJumpPanel.vue:6](../editor-web/src/components/ResultColumnJumpPanel.vue#L6) | `pinned ? UnpinIcon : PinIcon` |
| [ResultColumnJumpPanel.vue:9](../editor-web/src/components/ResultColumnJumpPanel.vue#L9) | `CloseIcon` |
| [ResultColumnJumpPanel.vue:11](../editor-web/src/components/ResultColumnJumpPanel.vue#L11) | `ClearIcon` |
| [SqlSnippetSettingsDrawer.vue:47](../editor-web/src/components/SqlSnippetSettingsDrawer.vue#L47) | `AddSnippetIcon` |
| [HistoryFilterPopover.vue:7](../editor-web/src/components/HistoryFilterPopover.vue#L7) | `icon` |
| [SettingsDrawer.vue:90](../editor-web/src/components/SettingsDrawer.vue#L90) | `ChevronDownIcon, ClearIcon` |
| [SettingsDrawer.vue:122](../editor-web/src/components/SettingsDrawer.vue#L122) | `increase-icon` |
| [SettingsDrawer.vue:123](../editor-web/src/components/SettingsDrawer.vue#L123) | `decrease-icon` |
| [SettingsDrawer.vue:136](../editor-web/src/components/SettingsDrawer.vue#L136) | `increase-icon` |
| [SettingsDrawer.vue:137](../editor-web/src/components/SettingsDrawer.vue#L137) | `decrease-icon` |
| [SettingsDrawer.vue:151](../editor-web/src/components/SettingsDrawer.vue#L151) | `increase-icon` |
| [SettingsDrawer.vue:152](../editor-web/src/components/SettingsDrawer.vue#L152) | `decrease-icon` |
| [SettingsDrawer.vue:181](../editor-web/src/components/SettingsDrawer.vue#L181) | `increase-icon` |
| [SettingsDrawer.vue:182](../editor-web/src/components/SettingsDrawer.vue#L182) | `decrease-icon` |
| [SettingsDrawer.vue:195](../editor-web/src/components/SettingsDrawer.vue#L195) | `ClearCacheIcon` |
| [SettingsDrawer.vue:217](../editor-web/src/components/SettingsDrawer.vue#L217) | `increase-icon` |
| [SettingsDrawer.vue:218](../editor-web/src/components/SettingsDrawer.vue#L218) | `decrease-icon` |
| [SettingsDrawer.vue:231](../editor-web/src/components/SettingsDrawer.vue#L231) | `increase-icon` |
| [SettingsDrawer.vue:232](../editor-web/src/components/SettingsDrawer.vue#L232) | `decrease-icon` |
| [SettingsDrawer.vue:246](../editor-web/src/components/SettingsDrawer.vue#L246) | `increase-icon` |
| [SettingsDrawer.vue:247](../editor-web/src/components/SettingsDrawer.vue#L247) | `decrease-icon` |
| [SettingsDrawer.vue:261](../editor-web/src/components/SettingsDrawer.vue#L261) | `increase-icon` |
| [SettingsDrawer.vue:262](../editor-web/src/components/SettingsDrawer.vue#L262) | `decrease-icon` |
| [SettingsDrawer.vue:278](../editor-web/src/components/SettingsDrawer.vue#L278) | `increase-icon` |
| [SettingsDrawer.vue:279](../editor-web/src/components/SettingsDrawer.vue#L279) | `decrease-icon` |
| [ResultPanel.vue:24](../editor-web/src/components/ResultPanel.vue#L24) | `ApplyChangesIcon` |
| [ResultPanel.vue:31](../editor-web/src/components/ResultPanel.vue#L31) | `UndoDraftIcon` |
| [ResultPanel.vue:37](../editor-web/src/components/ResultPanel.vue#L37) | `AddRowIcon` |
| [ResultPanel.vue:44](../editor-web/src/components/ResultPanel.vue#L44) | `RemoveRowIcon` |
| [ResultPanel.vue:50](../editor-web/src/components/ResultPanel.vue#L50) | `ChangeListIcon` |
| [ResultPanel.vue:58](../editor-web/src/components/ResultPanel.vue#L58) | `EditResultIcon` |
| [ResultPanel.vue:67](../editor-web/src/components/ResultPanel.vue#L67) | `RestoreColumnsIcon` |
| [ResultPanel.vue:69](../editor-web/src/components/ResultPanel.vue#L69) | `ChevronDownIcon, ClearIcon` |
| [ResultPanel.vue:83](../editor-web/src/components/ResultPanel.vue#L83) | `ChevronLeftIcon` |
| [ResultPanel.vue:87](../editor-web/src/components/ResultPanel.vue#L87) | `ChevronRightIcon` |
| [ResultPanel.vue:93](../editor-web/src/components/ResultPanel.vue#L93) | `JumpColumnIcon` |
| [ResultPanel.vue:98](../editor-web/src/components/ResultPanel.vue#L98) | `singleRecordMode ? ResultTableIcon : SingleRecordIcon` |
| [ResultPanel.vue:107](../editor-web/src/components/ResultPanel.vue#L107) | `CompareRecordsIcon` |
| [ResultPanel.vue:116](../editor-web/src/components/ResultPanel.vue#L116) | `ChevronDownIcon` |
| [ResultPanel.vue:140](../editor-web/src/components/ResultPanel.vue#L140) | `CopyIcon` |
| [ResultPanel.vue:145](../editor-web/src/components/ResultPanel.vue#L145) | `ExportDataIcon` |
| [ResultPanel.vue:296](../editor-web/src/components/ResultPanel.vue#L296) | `CloseIcon` |
| [ResultValueDialog.vue:2](../editor-web/src/components/ResultValueDialog.vue#L2) | `CloseIcon` |
| [HistoryDrawer.vue:9](../editor-web/src/components/HistoryDrawer.vue#L9) | `ResetFilterIcon` |
| [HistoryDrawer.vue:12](../editor-web/src/components/HistoryDrawer.vue#L12) | `RefreshIcon` |
| [HistoryDrawer.vue:19](../editor-web/src/components/HistoryDrawer.vue#L19) | `ClearIcon` |
| [HistoryDrawer.vue:22](../editor-web/src/components/HistoryDrawer.vue#L22) | `FilterIcon` |
| [HistoryDrawer.vue:25](../editor-web/src/components/HistoryDrawer.vue#L25) | `ChevronDownIcon, ClearIcon` |
| [HistoryDrawer.vue:30](../editor-web/src/components/HistoryDrawer.vue#L30) | `CalendarIcon` |
| [HistoryDrawer.vue:38](../editor-web/src/components/HistoryDrawer.vue#L38) | `ClearIcon` |
| [HistoryDrawer.vue:40](../editor-web/src/components/HistoryDrawer.vue#L40) | `prev-month` |
| [HistoryDrawer.vue:41](../editor-web/src/components/HistoryDrawer.vue#L41) | `next-month` |
| [HistoryDrawer.vue:42](../editor-web/src/components/HistoryDrawer.vue#L42) | `prev-year` |
| [HistoryDrawer.vue:43](../editor-web/src/components/HistoryDrawer.vue#L43) | `next-year` |
| [HistoryDrawer.vue:45](../editor-web/src/components/HistoryDrawer.vue#L45) | `ClearIcon` |
| [HistoryDrawer.vue:47](../editor-web/src/components/HistoryDrawer.vue#L47) | `prev-month` |
| [HistoryDrawer.vue:48](../editor-web/src/components/HistoryDrawer.vue#L48) | `next-month` |
| [HistoryDrawer.vue:49](../editor-web/src/components/HistoryDrawer.vue#L49) | `prev-year` |
| [HistoryDrawer.vue:50](../editor-web/src/components/HistoryDrawer.vue#L50) | `next-year` |
| [HistoryDrawer.vue:55](../editor-web/src/components/HistoryDrawer.vue#L55) | `ConnectionManagerIcon` |
| [HistoryDrawer.vue:57](../editor-web/src/components/HistoryDrawer.vue#L57) | `ChevronDownIcon, ClearIcon` |
| [HistoryDrawer.vue:60](../editor-web/src/components/HistoryDrawer.vue#L60) | `ChevronDownIcon, ClearIcon` |
| [HistoryDrawer.vue:63](../editor-web/src/components/HistoryDrawer.vue#L63) | `ChevronDownIcon, ClearIcon` |
| [HistoryDrawer.vue:104](../editor-web/src/components/HistoryDrawer.vue#L104) | `ChevronLeftIcon, ChevronRightIcon` |
| [ConnectionImportDialog.vue:2](../editor-web/src/components/ConnectionImportDialog.vue#L2) | `CloseIcon` |
| [ConnectionImportDialog.vue:16](../editor-web/src/components/ConnectionImportDialog.vue#L16) | `DownloadTemplateIcon` |
| [ConnectionImportDialog.vue:51](../editor-web/src/components/ConnectionImportDialog.vue#L51) | `ClearIcon` |
| [ConnectionImportDialog.vue:55](../editor-web/src/components/ConnectionImportDialog.vue#L55) | `TestConnectionIcon` |
| [ConnectionImportDialog.vue:77](../editor-web/src/components/ConnectionImportDialog.vue#L77) | `password-icon` |
| [ConnectionImportDialog.vue:112](../editor-web/src/components/ConnectionImportDialog.vue#L112) | `EditConnectionIcon` |
| [ConnectionImportDialog.vue:114](../editor-web/src/components/ConnectionImportDialog.vue#L114) | `TestConnectionIcon` |
| [ConnectionImportDialog.vue:117](../editor-web/src/components/ConnectionImportDialog.vue#L117) | `DeleteItemIcon` |
| [ConnectionImportDialog.vue:159](../editor-web/src/components/ConnectionImportDialog.vue#L159) | `ChevronDownIcon, ClearIcon` |
| [ConnectionImportDialog.vue:164](../editor-web/src/components/ConnectionImportDialog.vue#L164) | `ChevronDownIcon, ClearIcon` |
| [ConnectionImportDialog.vue:176](../editor-web/src/components/ConnectionImportDialog.vue#L176) | `password-icon` |
| [CompletionSchemaDialog.vue:2](../editor-web/src/components/CompletionSchemaDialog.vue#L2) | `CloseIcon` |
| [CompletionSchemaDialog.vue:9](../editor-web/src/components/CompletionSchemaDialog.vue#L9) | `ClearIcon` |
| [JdbcTaskManagerDrawer.vue:12](../editor-web/src/components/JdbcTaskManagerDrawer.vue#L12) | `ClearIcon` |
| [JdbcTaskManagerDrawer.vue:14](../editor-web/src/components/JdbcTaskManagerDrawer.vue#L14) | `ClearHistoryIcon` |
| [JdbcTaskManagerDrawer.vue:16](../editor-web/src/components/JdbcTaskManagerDrawer.vue#L16) | `RefreshIcon` |
| [JdbcTaskManagerDrawer.vue:58](../editor-web/src/components/JdbcTaskManagerDrawer.vue#L58) | `ProbeConnectionIcon` |
| [JdbcTaskManagerDrawer.vue:63](../editor-web/src/components/JdbcTaskManagerDrawer.vue#L63) | `DisconnectIcon` |
| [JdbcTaskManagerDrawer.vue:100](../editor-web/src/components/JdbcTaskManagerDrawer.vue#L100) | `CloseIcon` |
| [ConnectionDialog.vue:2](../editor-web/src/components/ConnectionDialog.vue#L2) | `CloseIcon` |
| [ConnectionDialog.vue:10](../editor-web/src/components/ConnectionDialog.vue#L10) | `ClearIcon` |
| [ConnectionDialog.vue:15](../editor-web/src/components/ConnectionDialog.vue#L15) | `ChevronDownIcon, ClearIcon` |
| [ConnectionDialog.vue:23](../editor-web/src/components/ConnectionDialog.vue#L23) | `increase-icon` |
| [ConnectionDialog.vue:24](../editor-web/src/components/ConnectionDialog.vue#L24) | `decrease-icon` |
| [ConnectionDialog.vue:28](../editor-web/src/components/ConnectionDialog.vue#L28) | `ChevronDownIcon, ClearIcon` |
| [ConnectionDialog.vue:33](../editor-web/src/components/ConnectionDialog.vue#L33) | `password-icon` |
| [HistoryDetailDialog.vue:2](../editor-web/src/components/HistoryDetailDialog.vue#L2) | `CloseIcon` |
| [ResultLargeValueDialog.vue:2](../editor-web/src/components/ResultLargeValueDialog.vue#L2) | `CloseIcon` |
| [AppStatusBar.vue:15](../editor-web/src/components/AppStatusBar.vue#L15) | `AutoRefreshIcon` |
| [AppStatusBar.vue:34](../editor-web/src/components/AppStatusBar.vue#L34) | `LoadNextPageIcon` |
| [AppStatusBar.vue:38](../editor-web/src/components/AppStatusBar.vue#L38) | `LoadAllRowsIcon` |
| [AppStatusBar.vue:75](../editor-web/src/components/AppStatusBar.vue#L75) | `CloseIcon` |
| [AppStatusBar.vue:84](../editor-web/src/components/AppStatusBar.vue#L84) | `CopyIcon` |

程序式 `ElMessageBox` 的确认、输入和事务决策弹窗均传入 `closeIcon: CloseIcon`；`ElNotification`（包括通过通知回调转发的消息）同样通过 `closeIcon` 替换关闭按钮。其状态插画保持原样。

## 原图标导入审计

原始代码显式导入 64 个名称。下表说明重绘后保留的引用；“无实际引用”表示按钮已改用自绘组件，或原导入本身无用。保留项仅用于非按钮装饰、对象树、发布说明或现有加载效果。

| 原图标名称 | 原导入文件 | 当前保留位置 |
|---|---|---|
| `ArrowDown` | App.vue, ReleaseNotesDialog.vue, ResultPanel.vue, AppStatusBar.vue | [ReleaseNotesDialog.vue:135, 316](../editor-web/src/components/ReleaseNotesDialog.vue#L135) |
| `ArrowLeft` | ResultPanel.vue | 无实际引用；已删除无用导入 |
| `ArrowRight` | SettingsDrawer.vue, ResultPanel.vue, JdbcTaskManagerDrawer.vue | 无实际引用；已删除无用导入 |
| `Bottom` | App.vue | 无实际引用；已删除无用导入 |
| `Calendar` | HistoryDrawer.vue | 无实际引用；已删除无用导入 |
| `ChatDotSquare` | App.vue | 无实际引用；已删除无用导入 |
| `ChatLineRound` | App.vue | 无实际引用；已删除无用导入 |
| `ChatLineSquare` | App.vue | 无实际引用；已删除无用导入 |
| `Check` | AppearanceColorSchemeDrawer.vue, ResultPanel.vue, AppStatusBar.vue | 无实际引用；已删除无用导入 |
| `CircleCheck` | ResultPanel.vue, ConnectionImportDialog.vue | [ConnectionImportDialog.vue:97, 103, 127](../editor-web/src/components/ConnectionImportDialog.vue#L97) |
| `CircleCheckFilled` | ReleaseNotesDialog.vue, ConnectionImportDialog.vue, AppStatusBar.vue | [ReleaseNotesDialog.vue:129](../editor-web/src/components/ReleaseNotesDialog.vue#L129)<br>[ConnectionImportDialog.vue:27](../editor-web/src/components/ConnectionImportDialog.vue#L27)<br>[AppStatusBar.vue:190](../editor-web/src/components/AppStatusBar.vue#L190) |
| `Clock` | App.vue | 无实际引用；已删除无用导入 |
| `Close` | App.vue, ObjectInspectorHost.vue, ResultColumnJumpPanel.vue | 无实际引用；已删除无用导入 |
| `Coin` | App.vue, ConnectionManagerPanel.vue, ObjectExplorer.vue | [App.vue:151](../editor-web/src/App.vue#L151)<br>[ConnectionManagerPanel.vue:97](../editor-web/src/components/ConnectionManagerPanel.vue#L97)<br>[ObjectExplorer.vue:103](../editor-web/src/components/ObjectExplorer.vue#L103) |
| `Collection` | ObjectExplorer.vue | [ObjectExplorer.vue:107](../editor-web/src/components/ObjectExplorer.vue#L107) |
| `Comment` | App.vue | 无实际引用；已删除无用导入 |
| `Connection` | App.vue, ConnectionManagerPanel.vue, HistoryDrawer.vue, ConnectionImportDialog.vue, JdbcTaskManagerDrawer.vue | [ConnectionManagerPanel.vue:53, 97](../editor-web/src/components/ConnectionManagerPanel.vue#L53) |
| `CopyDocument` | ExecutionPlanToolbar.vue, ReleaseNotesDialog.vue, ResultPanel.vue, AppStatusBar.vue | [ReleaseNotesDialog.vue:132](../editor-web/src/components/ReleaseNotesDialog.vue#L132) |
| `DArrowRight` | AppStatusBar.vue | 无实际引用；已删除无用导入 |
| `DataAnalysis` | ReleaseNotesDialog.vue, ResultPanel.vue | [ReleaseNotesDialog.vue:130](../editor-web/src/components/ReleaseNotesDialog.vue#L130)<br>[ResultPanel.vue:260](../editor-web/src/components/ResultPanel.vue#L260) |
| `Delete` | WorkspaceChooser.vue, SettingsDrawer.vue, ConnectionImportDialog.vue, JdbcTaskManagerDrawer.vue | 无实际引用；已删除无用导入 |
| `Document` | App.vue, CsvImportDialog.vue, ObjectExplorer.vue, ExecutionPlanToolbar.vue, ResultPanel.vue, ConnectionImportDialog.vue | [App.vue:221](../editor-web/src/App.vue#L221)<br>[CsvImportDialog.vue:10](../editor-web/src/components/CsvImportDialog.vue#L10)<br>[ObjectExplorer.vue:108](../editor-web/src/components/ObjectExplorer.vue#L108)<br>[ConnectionImportDialog.vue:13](../editor-web/src/components/ConnectionImportDialog.vue#L13) |
| `DocumentChecked` | App.vue, ReleaseNotesDialog.vue | [ReleaseNotesDialog.vue:128, 133](../editor-web/src/components/ReleaseNotesDialog.vue#L128) |
| `Download` | ConnectionManagerPanel.vue, ResultPanel.vue, ConnectionImportDialog.vue | 无实际引用；已删除无用导入 |
| `EditPen` | WorkspaceChooser.vue, ResultPanel.vue, ConnectionImportDialog.vue | 无实际引用；已删除无用导入 |
| `Expand` | ExecutionPlanToolbar.vue | 无实际引用；已删除无用导入 |
| `Filter` | ResultHeaderTools.vue, HistoryDrawer.vue | 无实际引用；已删除无用导入 |
| `Fold` | App.vue, ExecutionPlanToolbar.vue | 无实际引用；已删除无用导入 |
| `Folder` | ConnectionManagerPanel.vue, ObjectExplorer.vue | [ConnectionManagerPanel.vue:97](../editor-web/src/components/ConnectionManagerPanel.vue#L97)<br>[ObjectExplorer.vue:104](../editor-web/src/components/ObjectExplorer.vue#L104) |
| `FolderOpened` | App.vue, ObjectExplorer.vue, WorkspaceChooser.vue | [ObjectExplorer.vue:109](../editor-web/src/components/ObjectExplorer.vue#L109) |
| `Grid` | ObjectExplorer.vue, ExecutionPlanToolbar.vue, ResultColumnJumpPanel.vue, ResultPanel.vue | [ObjectExplorer.vue:106](../editor-web/src/components/ObjectExplorer.vue#L106) |
| `InfoFilled` | AppStatusBar.vue | [AppStatusBar.vue:191](../editor-web/src/components/AppStatusBar.vue#L191) |
| `List` | App.vue | 无实际引用；已删除无用导入 |
| `Loading` | AppStatusBar.vue | [AppStatusBar.vue:6, 182, 189](../editor-web/src/components/AppStatusBar.vue#L6) |
| `Location` | ResultColumnJumpPanel.vue | 无实际引用；已删除无用导入 |
| `LocationFilled` | ObjectInspectorHost.vue | 无实际引用；已删除无用导入 |
| `MagicStick` | App.vue, ReleaseNotesDialog.vue | [ReleaseNotesDialog.vue:131](../editor-web/src/components/ReleaseNotesDialog.vue#L131) |
| `Minus` | ResultPanel.vue | 无实际引用；已删除无用导入 |
| `Monitor` | App.vue, SettingsDrawer.vue | 无实际引用；已删除无用导入 |
| `Moon` | App.vue, AppearanceColorSchemeDrawer.vue, SettingsDrawer.vue | 无实际引用；已删除无用导入 |
| `MoreFilled` | App.vue, WorkspaceChooser.vue | 无实际引用；已删除无用导入 |
| `Plus` | App.vue, ConnectionManagerPanel.vue, WorkspaceChooser.vue, SqlSnippetSettingsDrawer.vue, ResultPanel.vue | 无实际引用；已删除无用导入 |
| `Postcard` | ResultPanel.vue | 无实际引用；已删除无用导入 |
| `QuestionFilled` | SettingsDrawer.vue | [SettingsDrawer.vue:53, 64, 75, 86, 105, 116, 130, 144, 163, 174, 189, 211, 225, 239, 254, 269, 287, 315, 331, 350](../editor-web/src/components/SettingsDrawer.vue#L53) |
| `Refresh` | ObjectExplorer.vue, WorkspaceChooser.vue, HistoryDrawer.vue, JdbcTaskManagerDrawer.vue | 无实际引用；已删除无用导入 |
| `RefreshLeft` | App.vue, ResultPanel.vue, HistoryDrawer.vue | 无实际引用；已删除无用导入 |
| `RefreshRight` | AppStatusBar.vue | 无实际引用；已删除无用导入 |
| `ScaleToOriginal` | ResultPanel.vue | 无实际引用；已删除无用导入 |
| `Search` | ConnectionManagerPanel.vue, ObjectExplorer.vue, ResultColumnJumpPanel.vue, HistoryDrawer.vue, ConnectionImportDialog.vue, JdbcTaskManagerDrawer.vue | [ConnectionManagerPanel.vue:23](../editor-web/src/components/ConnectionManagerPanel.vue#L23)<br>[ObjectExplorer.vue:14](../editor-web/src/components/ObjectExplorer.vue#L14)<br>[ResultColumnJumpPanel.vue:11](../editor-web/src/components/ResultColumnJumpPanel.vue#L11)<br>[HistoryDrawer.vue:19](../editor-web/src/components/HistoryDrawer.vue#L19)<br>[ConnectionImportDialog.vue:51](../editor-web/src/components/ConnectionImportDialog.vue#L51)<br>[JdbcTaskManagerDrawer.vue:12](../editor-web/src/components/JdbcTaskManagerDrawer.vue#L12) |
| `Select` | App.vue | 无实际引用；已删除无用导入 |
| `Setting` | App.vue | 无实际引用；已删除无用导入 |
| `Sort` | ResultHeaderTools.vue | 无实际引用；已删除无用导入 |
| `SortDown` | ResultHeaderTools.vue | 无实际引用；已删除无用导入 |
| `SortUp` | ResultHeaderTools.vue | 无实际引用；已删除无用导入 |
| `Sunny` | App.vue, AppearanceColorSchemeDrawer.vue, SettingsDrawer.vue | 无实际引用；已删除无用导入 |
| `SwitchButton` | App.vue, JdbcTaskManagerDrawer.vue | 无实际引用；已删除无用导入 |
| `Tickets` | ObjectExplorer.vue | [ObjectExplorer.vue:105](../editor-web/src/components/ObjectExplorer.vue#L105) |
| `Timer` | ReleaseNotesDialog.vue | [ReleaseNotesDialog.vue:134](../editor-web/src/components/ReleaseNotesDialog.vue#L134) |
| `Top` | App.vue | 无实际引用；已删除无用导入 |
| `Upload` | App.vue | 无实际引用；已删除无用导入 |
| `UploadFilled` | ConnectionImportDialog.vue | [ConnectionImportDialog.vue:20](../editor-web/src/components/ConnectionImportDialog.vue#L20) |
| `VideoPlay` | App.vue | 无实际引用；已删除无用导入 |
| `View` | ObjectInspectorHost.vue | 无实际引用；已删除无用导入 |
| `WarningFilled` | ConnectionImportDialog.vue, AppStatusBar.vue | [ConnectionImportDialog.vue:95, 104](../editor-web/src/components/ConnectionImportDialog.vue#L95)<br>[AppStatusBar.vue:188](../editor-web/src/components/AppStatusBar.vue#L188) |

## 保留项与边界

| 类型 | 具体位置与原因 |
|---|---|
| 对象树类型 | ObjectExplorer 的 catalog/schema、group、column、TABLE、VIEW 和其他 object 图标；ConnectionManagerPanel 的 system/environment/profile 图标保留。仅树节点的可点击展开箭头通过 `icon` 属性替换。 |
| 输入装饰 | Search 前缀、日期输入 Calendar 前缀保留；清除与密码显示/隐藏按钮通过公开入口替换。JDBC 线程头部的展开按钮已改用 ChevronRightIcon，继续保留原有旋转状态。 |
| 说明与空状态 | CsvImportDialog、ConnectionImportDialog 文件/上传/校验插画；ReleaseNotesDialog 各卡片；App、ResultPanel、ConnectionManagerPanel、WorkspaceChooser 的空状态；步骤条及执行完成状态均保留。 |
| 非按钮提示 | SettingsDrawer 的 QuestionFilled 说明提示；系统通知列表行中的成功/警告/信息标记保留。系统状态汇总按钮使用自绘状态图标，运行中仍保留 Loading。 |
| 字符 | WorkspaceChooser 点击区域内的 `›` 改为 ChevronRightIcon；ResultSummaryFooter 关闭按钮的 `×` 改为 CloseIcon；SqlExecutionTimelineLoader 完成阶段的 `✓` 属于已有加载动效，保留。文案中的“旧值 → 新值”等文字保留。 |
| 无定制入口的组件内部图标 | ElTabs 标签关闭/滚动箭头、ElDropdown 分裂按钮的菜单箭头、ElCascader 展开箭头与勾选状态、ElPagination 页码快跳、ElSplitter 折叠箭头、ElTag 关闭、ElMessage 关闭、ElAlert 默认关闭等保留。 |
| Drawer 关闭 | 当前安装版本 Drawer 的渲染实现直接使用内置 Close，虽然类型继承 Dialog 的属性，但不读取 closeIcon；保留现有按钮，不重建 header 或替换组件。 |
| Monaco 与品牌 | monaco.ts 中的 codicon 字体及修饰样式、应用标识和 favicon 保留。 |
| 加载与 CSS 状态图形 | Loading、v-loading 默认环、PixelOrbitLoader、WavePhysicsLoader、时间线动画及 checkbox/switch 等组件原生 CSS 状态图形保留。 |

## 验收

- `icons.test.ts` 验证颜色、尺寸、SVG 属性、可访问性及真实控件的公开接入方式；业务测试核对 SQL 操作和固定、单记录等状态切换。
- `mock-bridge.spec.ts` 验证导航图标 22px / 按钮 32px，以及工具栏和结果按钮。
- 明暗主题截图与相关场景回归结果见下方验证记录。

### 验证记录

2026-10-16 验证结果：

- `npm run build`：类型检查及生产构建通过。
- `npm test -- --maxWorkers=1`：67 个测试文件通过，592 项测试通过，5 项原有 TODO。
- Playwright：保留的 8 个相关场景已通过，涵盖明暗主题导航、连接导入、JDBC 操作、列跳转、结果草稿与事务、SQL 注释、结构浮窗和外观设置。
- 84 个图标的真实 SVG 几何边界全部满足预留的 1px 描边外留白；导航图标实测 22×22px、按钮 32×32px，并检查水平居中。
- 静态模板审计：业务图标按钮和操作菜单项没有直接渲染 Element Plus 图标（保留的 Loading 动效除外）。
- 更新了结果编辑操作条的预期视觉基线；导入菜单测试使用实际按钮定位，设置测试与现有 27 行设置项同步。

| 截图 | 亮色 | 深色 |
|---|---|---|
| 主工作区与导航 | [亮色](icon-screenshots/icon-workbench-light.png) | [深色](icon-screenshots/icon-workbench-dark.png) |

[连接导入按钮与对话框截图](icon-screenshots/icon-connection-import.png)。
