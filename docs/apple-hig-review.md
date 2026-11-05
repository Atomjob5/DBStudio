# DBStudio 全界面 Apple HIG 审查

审查日期：2026-10-31。对象：当前工作目录中的 Vue 3、Element Plus、Monaco 浏览器应用。此次没有修改应用代码。

## Summary

**总体评级：Critical issues（存在需要优先修复的可访问性问题）。** 工作台的设计主旨清楚：围绕数据库连接，把 SQL 编辑、对象查看和查询结果放在一个持续工作的空间中。值得保留的特色是安静的工具界面、等宽数据内容，以及明确的连接上下文。

主要问题集中在文字对比度、结果表格的键盘与读屏支持、无名称的值查看对话框，以及弹层中的退出和草稿保护。无需整体重做视觉设计；应先修复这些交互基础。

### 审查方法与限制

- 源码审查涵盖 `App.vue` 和下表列出的页面、抽屉、对话框及辅助界面。
- 在 `http://127.0.0.1:4174/?mock=1` 检查了工作空间创建、工作台、连接管理入口、设置、配色、历史空状态和批量连接导入首屏；检查了可访问性树，并在 1440 × 900、800 × 700、600 × 700 视口下查看布局。
- 补充查看仓库已有的深色工作台、CSV 导入、快捷键截图。已有截图仅是历史视觉证据，不能证明当前构建的交互通过。
- 当前模拟预览出现“事件通道不可用”，数据库连接选择及执行功能不可用。没有实际连接数据库、导入数据、修改磁盘文件或提交事务。结果编辑、数据库对象详情和文件操作主要依据源码判断。
- 没有完成 VoiceOver 实际朗读、Full Keyboard Access 全流程、200% 浏览器缩放、系统 Increase Contrast 和 Reduce Transparency 的实机验收。下文明确区分静态证据与实际界面验证，不将未测项目视为通过。
- DBStudio 是浏览器应用。Apple 关于可访问性、布局、颜色、模态和数据呈现的原则适用；原生 App 菜单、独立设置窗口、系统窗口按钮以及 iPhone 专属导航，不作为本项目的缺陷。

## Critical

### F1 · Critical：默认配色未达到正文文字的对比度要求

**What**：`style.css` 的 `--db-muted: #86868b` 被用于工作空间说明、设置说明、历史详情备注等 11–12 px 常规字重文字；其在白色背景上只有 **3.62:1**，在 `#f5f5f7` 上只有 **3.33:1**。深色 `--db-muted: #7d7d83` 在 `#151517` 上约 **4.46:1**。此外，深色主按钮使用白字配 `#2997ff`，约 **3.02:1**，全局按钮字重为 500，不宜按粗体豁免处理。当前源码未找到 `prefers-contrast` 或 `forced-colors` 的增强配色。

这些数值是按源码中的不透明 sRGB 色值计算的 WCAG 对比度；实际半透明表面的最终比值取决于底层内容，不能用这些数值替代实测。仅白色结果表格上的默认行号颜色，就已足以确认问题。

**Why**：`accessibility.md › Vision`：“Strive to meet color contrast minimum standards.” 同节对常规小文字给出 4.5:1 的参考值；`color.md › Best practices` 要求配色覆盖亮色、深色和增强对比度环境。[Apple Accessibility](https://developer.apple.com/design/human-interface-guidelines/accessibility)、[Apple Color](https://developer.apple.com/design/human-interface-guidelines/color)。

**Fix**：将阅读用次要文字与装饰性 muted 分开。可先将亮色阅读用次要文字设为 `#59595f`，在白色上为 **6.96:1**，在 `#f5f5f7` 上为 **6.39:1**；深色可复用现有 `#a1a1a6`，在 `#151517` 上为 **7.09:1**。深色主按钮使用更深背景或深色标签，并计算实际搭配。为增强对比度和 forced colors 提供对应 token。

**Evidence**：

- [颜色与按钮 token](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/style.css:28)
- [工作空间辅助文字](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/WorkspaceChooser.vue:100)
- [设置辅助文字](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/SettingsDrawer.vue:468)
- [历史详情说明](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/HistoryDetailDialog.vue:90)

### F2 · Critical：结果表格首次键盘进入及虚拟化语义不完整

**What**：结果容器可以 Tab 聚焦，也已有方向键移动、Enter/F2 编辑等代码。但是 `moveFocusedCell()` 在没有 `focusedCell` 时直接返回，容器没有首次聚焦初始化单元格的处理。新结果没有选择时，仅用键盘进入后无法从该路径开始逐格操作。

虚拟网格渲染了 `table / row / cell` 角色和总行列数，却没有为回收复用的行、列提供 `aria-rowindex`、`aria-colindex`，也没有把视觉活动单元格连接到实际焦点或 `aria-activedescendant`。滚动后的单元格位置和键盘选择变化难以向读屏软件表达。总行数还需要与表头行是否计入保持一致。

**Why**：`accessibility.md › Speech`：“Let people use the keyboard alone to navigate and interact with your app.” `accessibility.md › Vision` 要求描述界面及内容供 VoiceOver 使用。[Apple Accessibility](https://developer.apple.com/design/human-interface-guidelines/accessibility)。具体 ARIA 实现建议属于本次针对 Web 的工程判断，不是 Apple 指定的实现方式。

**Fix**：采用完整的交互网格模型：首次聚焦选择首个可用单元格；以稳定单元格 ID 和 `aria-activedescendant` 或 roving tabindex 表达活动位置；为虚拟行列提供准确索引、选择和排序状态。让方向键滚动进入尚未渲染的区域后仍维持同一逻辑焦点。单记录模式和 INSERT 网格复用同一语义实现。

**Evidence**：静态确认，尚未在可执行结果上完成实测。

- [可聚焦容器](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/ResultPanel.vue:181)
- [首次移动的前置条件](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/ResultPanel.vue:2715)
- [虚拟表格角色](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/ResultVirtualGrid.vue:1)

### F3 · Critical：单值查看对话框没有可访问名称

**What**：`ResultValueDialog` 没有 `title`、标题插槽或 `aria-label`。文本值和 JSON 值打开后，缺少用于说明当前任务的对话框名称；内容也没有字段名或行定位上下文。

**Why**：`accessibility.md › Vision` 要求为 VoiceOver 描述界面；`modality.md › Best practices`：“Make it easy to identify a modal view’s task.” [Apple Modality](https://developer.apple.com/design/human-interface-guidelines/modality)。

**Fix**：增加可见标题，例如“查看字段值”，并由调用处传入列名和行位置作为说明。若有明确的极简设计需求，也至少保留关联的隐藏标题与描述。对比值窗口已经提供隐藏标题“数据差异”，可以沿用该做法。

**Evidence**：[值查看对话框](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/ResultValueDialog.vue:2)。静态确认。

## Improvements

### F4 · High：窄窗口会裁掉关键工具栏操作，部分对话框采用固定宽度

**What**：800 px 宽时工具栏仍完整；600 px 宽时实测“执行”右边界为 x=625，执行下拉为 x=656，“更多操作”为 x=696，主题按钮为 x=731。根容器 `overflow: hidden`，工具栏没有提供可见的横向滚动或替代入口。600 px 也是桌面小窗口和放大后可能出现的 CSS 视口宽度。

连接表单为 720 px、CSV 导入为 820 px、部分文件对话框为 480/520 px，缺少统一的视口宽度约束。与之相比，目录浏览器和结果截图已使用 `min(..., ...vw)`。未实测这些固定宽度对话框的全部溢出状态。

**Why**：`layout.md › Adaptability`：“Design a layout that adapts gracefully and consistently.” [Apple Layout](https://developer.apple.com/design/human-interface-guidelines/layout)。项目尚未声明最小窗口宽度，因此这里评为 High，不声称所有手机尺寸都是支持范围。

**Fix**：保留连接、执行和更多操作；在空间不足时，将 SQL 大小写、注释、压缩等操作收进可访问菜单，折叠侧栏。统一对话框为 `width="min(720px, calc(100vw - 32px))"` 一类约束，表单双列在窄宽度下改为单列；正文允许滚动，操作区保持可达。

**Evidence**：[工具栏及断点](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/App.vue:3567)、[根容器裁切](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/style.css:195)、[连接表单](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/ConnectionDialog.vue:2)、[CSV 弹窗](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/CsvImportDialog.vue:2)。

### F5 · High：全屏更新说明没有可见的立即退出操作

**What**：更新说明占满视口，关闭图标被隐藏，不能点击遮罩退出，模板中没有“关闭”或“开始使用”按钮。虽然代码支持 Esc 和滚动结束退出，但仅使用指针的人必须发现并完成滚动流程。

**Why**：`modality.md › Best practices`：“Always give people an obvious way to dismiss a modal view.” [Apple Modality](https://developer.apple.com/design/human-interface-guidelines/modality)。

**Fix**：始终显示“关闭”或“开始使用”，保留 Esc；更新内容可以继续浏览，但关闭不应依赖看完全部卡片。更适合把更新提示做成可跳过的简短入口，再按需打开完整内容。

**Evidence**：[更新说明模板](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/ReleaseNotesDialog.vue:2)。静态确认。

### F6 · High：关闭草稿编辑界面会直接丢弃尚未保存的内容

**What**：配色抽屉在关闭时直接把 draft 重置为已保存值；SQL 片段抽屉在 `closed` 时调用 `cancelEdit()` 清空草稿。没有 dirty 检查或统一的关闭保护。大字段编辑对话框同样将关闭事件直接发给父组件，没有在本地保护输入内容。应进一步实测外层是否存在补偿机制。

**Why**：`modality.md › Best practices`：“When necessary, help people avoid data loss by getting confirmation before closing a modal view.” [Apple Modality](https://developer.apple.com/design/human-interface-guidelines/modality)。

**Fix**：为有显式“保存”的编辑界面建立 dirty 状态，把 X、Esc、遮罩关闭和取消汇入同一个 `before-close` 流程；有修改时提供“保存 / 放弃 / 继续编辑”，或者保留可恢复草稿。没有修改时直接关闭。即时保存型开关不需要额外确认。

**Evidence**：[配色关闭处理](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/AppearanceColorSchemeDrawer.vue:279)、[片段关闭处理](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/SqlSnippetSettingsDrawer.vue:7)、[大字段编辑](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/ResultLargeValueDialog.vue:2)。静态确认。

### F7 · Medium：设置子页叠加多个模态抽屉

**What**：从设置打开配色后，实际 DOM 中设置和配色两个 `aria-modal="true"` 对话框都处于显示状态。打开配色的事件只将 `appearanceDrawer` 设为 true；快捷键和 SQL 片段也没有关闭设置父抽屉。文件工作区表单还会打开目录选择对话框。

**Why**：`modality.md › Best practices`：“Let people dismiss a modal view before presenting another one.” [Apple Modality](https://developer.apple.com/design/human-interface-guidelines/modality)。

**Fix**：设置使用一个容器，内部切换“通用 / 配色 / 快捷键 / SQL 片段”，保留明确的返回路径及滚动位置。目录选择可以替换当前表单视图，选择完成后返回。必要的确认 alert 可以例外，避免把所有辅助任务继续叠成 modal。

**Evidence**：[设置子界面挂载及打开事件](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/App.vue:332)、[文件目录子任务](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/FileManagerPanel.vue:51)。配色叠层经过实际界面及 DOM 验证。

### F8 · High：CSV 导入中的“取消”实际只关闭界面

**What**：`runImport()` 正在等待任务时，取消按钮仍然执行 `emit('update:modelValue', false)`，没有调用取消任务接口。X 和 Esc 也没有根据 importing 状态改变行为。用户可能认为写入已取消，但前端只是隐藏进度，任务仍可能继续执行。最终后端任务状态没有在本次审查中验证。

**Why**：`modality.md › Best practices` 要求任务简单且退出含义明确；`keyboards.md › Standard keyboard shortcuts` 将 Esc 定义为取消当前操作或过程。[Apple Modality](https://developer.apple.com/design/human-interface-guidelines/modality)、[Apple Keyboards](https://developer.apple.com/design/human-interface-guidelines/keyboards)。这是基于实际按钮行为的产品语义问题，不要求无法安全中断的数据库操作强行取消。

**Fix**：如果后端支持取消，按钮应真正请求取消并呈现确认状态；如果任务需继续运行，改名为“后台继续”，明确说明仍在导入并提供稳定的任务入口。导入中不要继续显示含义模糊的“取消”。三步进度也应进入实际导入阶段，成功后显示结果或可靠的持久任务记录。

**Evidence**：[导入进度与取消按钮](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/CsvImportDialog.vue:37)、[任务调用](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/CsvImportDialog.vue:89)。静态确认。

### F9 · Medium：连接动态字段校验反馈没有落到出错字段

**What**：名称、环境和数据库类型走 Element Plus 的表单规则，但 provider 动态字段的必填校验通过循环弹出 `ElMessage.warning`，随后返回。没有为对应字段设置持久错误、关联错误描述或移动焦点。表单较长时，用户需要自行寻找遗漏项。

**Why**：`accessibility.md › Cognitive`：“Keep actions simple and intuitive.” `layout.md › Visual hierarchy` 强调分组和可理解的信息关系。[Apple Accessibility](https://developer.apple.com/design/human-interface-guidelines/accessibility)、[Apple Layout](https://developer.apple.com/design/human-interface-guidelines/layout)。字段级错误和焦点处理是本次的 Web 实现建议。

**Fix**：为动态字段生成规则和错误映射，将错误显示在对应 `el-form-item`；提交失败后聚焦第一个无效字段，使用关联的 `aria-describedby` 和 `aria-invalid`。连接测试结果的现有持久 `el-alert` 可以保留。

**Evidence**：[动态字段和表单](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/ConnectionDialog.vue:19)、[校验循环](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/ConnectionDialog.vue:89)。静态确认。

## Craft notes

- **High，字号与命中区域**：JVM 图表坐标和 GC 标记为 9 px；INSERT 搜索清除按钮只有 16 × 20 px。Apple 的 `typography.md › Ensuring legibility` 给出桌面默认 13 pt、最低 10 pt 的参考；`accessibility.md › Mobility` 给出桌面默认 28 × 28 pt、最低 20 × 20 pt 的参考。CSS px 与原生 pt 不能在任意缩放下直接等同，但在默认桌面 CSS 比例下，这些值已经明显偏小。建议图表刻度至少 11–12 CSS px，清除按钮的点击区域至少 24 × 24 CSS px；图形本身可以保持小尺寸。来源：[JVM 图表](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/JvmResourceCharts.vue:76)、[清除按钮](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/InsertValuesPanel.vue:325)。
- **Medium，透明度回退覆盖不完整**：全局 Reduce Transparency 规则覆盖 `.glass-surface`、标准弹窗和抽屉，但工作空间 `.workspace-window` 自己设置了 backdrop blur，不在选择器内；对象与 INSERT 浮窗还会对整个容器设置 opacity，连文字一起变淡。建议集中管理透明表面，在系统减少透明度时使用不透明内容底色；浮窗降低背景透明度时保留文字不透明。依据 `liquid-glass.md › Review checklist` 的可访问性状态检查与 `color.md › Best practices`，具体 CSS 方案是工程判断。来源：[工作空间材质](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/WorkspaceChooser.vue:86)、[全局回退](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/style.css:373)、[对象窗口 opacity](/Users/chenzhenkai/dev/codex/dbstudio/editor-web/src/components/ObjectInspectorHost.vue:400)。没有在实机系统设置下验收。
- **Medium，减少装饰竞争（设计判断）**：数据库工具的特色应主要来自连接上下文、SQL 和数据排版。建议首先让工作台保持安静；更新说明的全屏堆叠卡片和持续的连接光谱不应争夺编辑注意力。可优先去掉更新说明的强制浏览过程，保留品牌图标和有意义的连接状态。不能把所有 CSS blur 都视为错误，也不需要为了符合 Apple 风格而加入更多玻璃效果。

## What works

- 系统字体栈配合 SQL 等宽字体，符合长时间编辑和数据扫描的用途。
- 编辑区、结果区和对象导航使用可调整的分栏，主要任务留在同一工作上下文。
- 大多数工具栏图标已有 `aria-label` 和 tooltip；导航按钮表达当前选中状态。
- 已有全局 `:focus-visible`；结果表头支持键盘选择和调整列宽，执行计划行可以通过 Enter 选择。应补齐这些能力，而不是重写所有控件。
- 已有亮色、深色与跟随系统模式；Reduced Motion 不仅有全局 CSS，部分 canvas、加载动画和差异高亮也有单独处理。
- 历史详情明确说明执行上下文是否为快照，以及“提交过的 SQL”不等于“全部执行成功”；这类说明与数据库工作的真实风险相符。
- 文件冲突提供重新加载、另存为和明确的覆盖操作；SQL 标签关闭和未提交事务已有保护流程。
- 目录浏览器有加载、失败重试、不可用位置说明；批量连接导入有预览、校验和结果阶段。它们是其他流程可以复用的模式。

## 逐屏覆盖表

“源码”表示已审查对应模板与相关状态/样式；不等于实际完成该流程，也不等于未列问题的界面已经通过所有可访问性检查。

| 界面 / 状态 | 证据范围 | 结论与关联项 |
| --- | --- | --- |
| 工作空间选择、空状态、创建、重命名入口 | 源码；选择与创建实测 | 下一步明确；F1；透明度回退需补齐 |
| 主工作台、全局工具栏、活动栏、SQL 标签 | 源码；1440/800/600 实测；已有深色截图 | 分区合理；F1、F4 |
| SQL 编辑器、补全、诊断、对象查看入口 | 源码；空编辑器实测 | Monaco 提供基础能力；未完成读屏编辑与数据库补全实测 |
| 连接管理、系统/环境分组、管理菜单 | 源码；入口和菜单实测 | 组织符合领域；标签与上下文较清楚；F1 |
| 新增/编辑连接、密码、连接测试 | 源码 | F4、F6 同类关闭风险、F9；未测试真实连接 |
| 批量连接导入：文件、预览校验、导入结果 | 源码；首屏实测 | 分阶段清楚；预览表的重复密码标签建议补上连接名 |
| 数据库对象树和上下文操作 | 源码 | 需验收键盘打开表数据、定义及上下文菜单的完整路径 |
| 对象结构浮窗：字段、索引、分区、DDL | 源码 | 已有列宽键盘调整；透明度及活动页语义需后续读屏验收 |
| 查询结果网格、选择、编辑、错误与加载 | 源码；已有深色截图 | F1、F2；真实执行和提交未测 |
| 单记录结果视图 | 源码 | 复用虚拟网格；F2 语义问题同时适用 |
| INSERT 字段编辑：单行、网格、草稿 | 源码 | 网格语义、微小清除按钮、浮窗透明度需修复或验收 |
| 结果表头排序、筛选、列跳转、右键菜单、合计 | 源码 | 标签和局部键盘处理已有；完整键盘菜单路径未实测 |
| 单值、JSON 查看 | 源码 | F3 |
| 大字段 RAW/CLOB/BLOB 编辑 | 源码 | 保存草稿的语义明确；F4、F6 |
| 值差异对比 | 源码 | 已有隐藏标题、减少动画分支；左右来源名称需实际读屏核对 |
| 分隔符粘贴与预览 | 源码 | 有命名弹层、源/目标范围及错误反馈；需实测焦点返回 |
| 网格截图与导出配置 | 源码 | 宽度随视口限制、导出中有状态保护；预览不等于图片导出质量已验收 |
| 执行计划：树表、原文、算子详情 | 源码 | 有文本替代、折叠按钮和键盘选择；层级呈现清楚 |
| CSV/TSV 导入：选文件、映射、执行 | 源码；已有深色首屏截图 | F4、F8；未导入真实文件 |
| 查询历史：搜索、分类、时间、归属、分页 | 源码；空状态实测 | 筛选有局部操作；F1 |
| 历史详情、完整 SQL、错误、载入新查询 | 源码 | 来源说明较好；F1；详情叠在历史抽屉上涉及 F7 |
| 任务管理器：连接线程、执行历史、完整 SQL | 源码 | 状态有文字、危险操作明确；详情模态层级涉及 F7 |
| JVM CPU/内存图表、GC 与运行环境 | 源码 | 有当前值及实线/虚线说明；9 px 刻度需改善；历史趋势的非视觉读取未验收 |
| 通用设置、快捷键录制 | 源码；设置实测；已有快捷键深色截图 | 基础标签良好；F1、F7；长表可增加分区导航 |
| 配色方案：预设、实时预览、编辑器与结果 token | 源码；界面、弹层实测 | 自定义能力强；F1、F6、F7；建议显示对比度提示 |
| SQL 片段：列表、新增、编辑、删除 | 源码 | F6、F7；删除后建议提供撤销（设计判断） |
| 文件管理：树、最近打开、移动、颜色、工作区配置 | 源码 | F4、F7；模拟模式不访问磁盘，未完成实际文件流程 |
| 目录浏览、常用位置、隐藏目录、失败重试 | 源码 | 宽度适应、错误和状态明确；实机目录与键盘路径未测 |
| 文件冲突、另存为 | 源码 | 操作名称清楚、覆盖单独表达；F4 |
| 状态栏、字段备注、通知、自动刷新菜单 | 源码；空工作台状态实测 | 状态有文字；避免把唯一的重要错误信息仅保留在轮换底栏（设计判断） |
| 更新说明 | 源码 | F5 |
| 加载器、计时、连接光谱、工作空间背景 | 源码 | 多处有减少动画支持；装饰性内容大多对读屏隐藏；仍需系统设置验收 |

## 修复顺序与验收

1. **先修 F1–F3**：默认配色满足目标对比度；新查询结果无需鼠标即可进入、选择、编辑和复制；读屏能识别值查看任务及虚拟表格中的行列位置。
2. **再修 F4–F8**：声明并测试最小视口；可见退出；保护草稿；设置只保留一个模态容器；明确导入取消与后台继续的区别。
3. **再修 F9 和细节**：动态字段错误就地呈现；增大图表刻度与小按钮区域；补齐透明度回退、重复标签和浮窗活动页语义。
4. **完成真实流程验收**：在隔离的测试数据库和临时文件目录中，走完连接、查询、结果编辑、提交/回滚、导入、历史恢复、文件冲突；配合 VoiceOver、键盘、200% 缩放和系统可访问性设置验收。

本报告属于设计与实现审查，不是 App Store 审核结论。Apple 官方网页已尝试核对，但其正文需要 JavaScript，Markdown 入口未能被检索工具读取；具体条文依据项目所附的 HIG 文本，保留原文件名和章节便于复核。

参考文件：`accessibility.md`、`layout.md`、`typography.md`、`color.md`、`designing-for-macos.md`、`windows.md`、`keyboards.md`、`settings.md`、`modality.md`、`lists-and-tables.md`、`liquid-glass.md`，以及该技能的跨平台和源码审查说明。位置：`.agents/skills/apple-design/references/`。
