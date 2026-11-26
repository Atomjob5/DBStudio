import releases from "./helpReleases.json";

type Commit = keyof typeof releases.firstRelease;
export const pendingVersion = releases.pending;
export const helpVersions = [...new Set([pendingVersion, ...releases.tags.slice().reverse().map(series)])];

function series(tag: string): string { return tag.split(".").slice(0, 2).join("."); }
function versionOf(commit: Commit): string {
  const release = releases.firstRelease[commit];
  return release ? series(release) : pendingVersion;
}

export interface HelpStep { text: string; commit: Commit; version: string }
export type HelpDemo =
  | { kind: "insert" | "plan" | "binding" | "diagnostic" | "workspace" | "split" | "columns" | "inspect" | "sql" | "paste" | "refresh" | "charts" | "select" }
  | { kind: "context" | "suggest" | "menu" | "editor" | "setting" | "toggle" | "tree" | "detail" | "status" | "move";
      surface: string; target: string; result: string };

export interface HelpTopic {
  title: string;
  version: string;
  commit: Commit;
  summary: string;
  steps: HelpStep[];
  demo: HelpDemo;
}

function added(commit: Commit, text: string): HelpStep {
  return { text, commit, version: versionOf(commit) };
}

function topic(title: string, commit: Commit, summary: string, demo: HelpDemo, ...steps: (string | HelpStep)[]): HelpTopic {
  return { title, commit, version: versionOf(commit), summary, demo,
    steps: steps.map(step => typeof step === "string" ? added(commit, step) : step) };
}

export const helpCatalog = [
  { title: "导航栏", topics: [
    topic("工作空间", "3b9045b", "每个工作空间分别保存查询标签和数据库会话。", { kind: "workspace" },
      "在启动页点「新建空间」，输入名称后创建。已有空间可以直接点击卡片打开。",
      "卡片右侧的「管理工作空间」提供重命名和删除。标为「已在其他窗口打开」的空间需先在原窗口关闭。",
      "若卡片提示有待恢复内容，打开时选择「恢复上次内容」找回 SQL。事务是否可恢复取决于原数据库连接是否仍然有效。"),
    topic("帮助中心", "6bbc4b7", "从更多操作打开帮助，按功能或版本查看操作演示。", { kind: "menu", surface: "更多操作", target: "帮助", result: "帮助中心" },
      "在工具栏打开「更多操作」，选择「帮助」。", "通过左侧目录选择主题，阅读步骤和操作演示。", added("251c7c2", "选择顶部的版本以筛选目录，正文会高亮该版本的步骤。"),
      added("ec07473", "升级到新版本后，点击右下角轻提示「查看新增功能」或「更多操作」中的新版本入口，可直接按当前版本打开帮助。")),
    topic("工作区布局", "b61681e", "侧栏、编辑器和结果面板可以按当前任务分配空间。", { kind: "split" },
      "点击左侧工具图标展开面板，再点当前图标可收起。", "拖动侧栏边缘调整宽度，拖动编辑器与结果之间的分隔线调整高度。"),
  ] },
  { title: "连接管理", topics: [
    topic("系统与环境", "d5c39b6", "按业务系统和环境组织数据库链接。", { kind: "tree", surface: "核心系统", target: "DEV", result: "本地开发库" },
      "在左侧「连接管理」的操作菜单选择「新增系统」，再为该系统新增环境。", "展开环境管理其链接；在筛选框输入系统、环境或链接名称可缩小目录。"),
    topic("连接配置", "b61681e", "保存数据库类型、地址和所属环境，供查询标签选用。", { kind: "detail", surface: "新增链接", target: "保存", result: "本地开发库" },
      "在连接管理选择「新增链接」，指定系统、环境、数据库类型，按表单填写连接参数。", "已有链接可通过菜单编辑、克隆、重命名或删除。保存后在目标编辑标签的连接选择器中选用。"),
    topic("连接导入", "a2c2cf6", "批量导入链接，并按系统和环境归类。", { kind: "setting", surface: "归类所选", target: "应用分类", result: "核心系统 / DEV" },
      "在连接管理中选择「批量导入链接」。使用 Excel 时，先下载模板并填写系统、环境与连接参数，再导入预览。",
      added("4534d10", "也可拖入 Navicat 的 .ncx 或 DBeaver 的 .json，按需附加凭据文件。"),
      added("4534d10", "按来源文件夹、数据库类型或「仅未归类」筛选并勾选链接。点「归类所选」，选择或输入系统和环境，再点「应用分类」。检查单条详情和校验提示后确认导入。")),
    topic("连接导出", "a2c2cf6", "将全部或部分连接配置导出供迁移。", { kind: "menu", surface: "连接管理", target: "导出全部链接", result: "connections.xlsx" },
      "需要部分链接时，从操作菜单进入「选择链接导出」，勾选后点「导出选中」。", "整份目录可直接选择「导出全部链接」，按提示保存文件。"),
  ] },
  { title: "数据库对象", topics: [
    topic("对象树", "b61681e", "按数据库实际支持的类型浏览对象。", { kind: "tree", surface: "数据库对象", target: "表", result: "orders" },
      "为当前标签选择连接，打开左侧「数据库对象」，展开库或 Schema 和对象类型。", "输入名称筛选已加载对象。结构有变化时刷新对应节点或刷新对象树。"),
    topic("表数据", "b61681e", "从对象树直接查看表或视图中的记录。", { kind: "context", surface: "orders", target: "打开表数据", result: "order_id   1001" },
      "展开表或视图列表，在目标对象上打开菜单。", "选择「打开表数据」，在结果区域检查返回的记录。"),
    topic("查询生成", "b61681e", "根据选中的对象生成 SELECT，作为编写查询的起点。", { kind: "context", surface: "orders", target: "生成 SELECT", result: "SELECT * FROM orders" },
      "在对象树找到表或视图，打开其菜单并点「生成 SELECT」。", "在编辑器中补充字段或查询条件，再执行语句。"),
    topic("对象定义", "b61681e", "读取数据库返回的对象定义。", { kind: "context", surface: "orders", target: "查看定义", result: "CREATE TABLE orders" },
      "打开对象菜单，选择「查看定义」。", "在定义窗口阅读 SQL。可用对象类型和定义内容取决于数据库及当前账号权限。"),
    topic("结构检查器", "0eed408", "在同一窗口查看表的字段、索引、分区和对象定义。", { kind: "tree", surface: "分区", target: "p_2026", result: "p_2026_01" },
      "在已连接的编辑器中，按住 ⌘（macOS）或 Ctrl（Windows/Linux）点击表名打开结构窗口。可钉住窗口、调节透明度，或切到「查看 SQL」阅读定义。",
      "「列」页列出类型、长度、精度、默认值、主键和备注。拖动表头边缘调整列宽，双击边缘自动适配。",
      "「索引」页可检查索引名、唯一性和索引字段或表达式。",
      "「分区」页可查看分区方式和边界，展开子分区或点击「继续加载分区」。视图不提供索引和分区页。"),
  ] },
  { title: "文件管理", topics: [
    topic("文件工作区", "0b27f20", "在目录树中管理本地脚本，并按后缀、顺序和颜色整理文件。", { kind: "tree", surface: "文件工作区", target: "scripts", result: "orders.sql" },
      "从「文件管理」添加文件工作区并填写名称。在目录选择器中从常用位置进入，可返回上一级或显示隐藏目录，核对路径后点「选择此目录」。",
      "在工作区设置中多选或输入后缀，清空可显示全部文件。顶部搜索框可筛选已加载的文件和文件夹。",
      "打开「排序」，按名称、修改时间、创建时间或文件类型选择升序或降序。文件夹始终排在文件前面。",
      "在工作区设置中选择根目录颜色；右键子文件夹可单独设置颜色。右键根节点也可更换目录或移除配置，磁盘文件会保留。"),
    topic("文件操作", "0b27f20", "在目录树中管理磁盘文件和文件夹。", { kind: "context", surface: "scripts", target: "新建文件", result: "query.sql" },
      "选择目录后右键新建文件或文件夹；双击可编辑文件，在标签中修改并保存。", "右键节点可重命名、另存或移到系统回收站。用刷新、全部展开和全部折叠整理当前目录。"),
    topic("拖放与移动", "0b27f20", "将文件拖入编辑器打开，或移到目标目录。", { kind: "move", surface: "orders.sql", target: "归档", result: "orders.sql" },
      "把文件树中的脚本拖到编辑区打开；移到其他目录时拖到目标文件夹，或在右键菜单选择「移动到…」。", "若移动意外中断，返回文件管理点「恢复移动」，查看处理结果。"),
    topic("最近打开", "0b27f20", "从文件侧栏再次打开访问过的文件。", { kind: "detail", surface: "最近打开", target: "report.sql", result: "SELECT total …" },
      "在文件管理底部找到「最近打开」，选择需要的脚本。", "拖动该区域上边缘，可在目录树与最近列表之间重新分配空间。"),
    topic("文件冲突与恢复", "0b27f20", "磁盘文件被其他程序修改时，可以保留自己的编辑内容。", { kind: "menu", surface: "磁盘文件已修改", target: "另存为", result: "orders-copy.sql" },
      "看到「冲突」时，选择重新加载磁盘版本、另存草稿或覆盖磁盘文件。取消可暂时保留两边的内容。", "源文件已删除时通过另存为保留标签内容；目录离线时恢复磁盘访问，再刷新文件树。"),
  ] },
  { title: "编辑器", topics: [
    topic("SQL 排版", "a2d77c5", "格式化适合阅读长 SQL，压缩适合将语句整理得更紧凑。", { kind: "editor", surface: "SELECT id FROM orders", target: "格式化 SQL", result: "SELECT id↵FROM orders" },
      "将光标放入目标 SQL，或选中需要处理的内容。", "点击工具栏「格式化 SQL」或「压缩 SQL」，在编辑器中检查结果。"),
    topic("选区转换", "a8f2c8b", "批量调整选中文字的大小写，或从值列表构造查询条件。", { kind: "editor", surface: "select", target: "转换大写", result: "SELECT" },
      "选中目标文字，点击「转换大写」或「转换小写」。", added("5e14a52", "选中一组值后点「转换为in语句」，检查生成的列表并放入查询条件。")),
    topic("SQL 注释", "a8f2c8b", "对选中的 SQL 增删行注释或块注释。", { kind: "editor", surface: "SELECT id", target: "单行注释", result: "-- SELECT id" },
      "选中目标语句，点「单行注释」处理选中行。", "需要包住一整段时，选中该段并点「全部注释」。再次使用对应操作可切换注释状态。"),
    topic("智能补全", "b61681e", "根据光标所在位置建议表、字段、关键字或片段。", { kind: "suggest", surface: "SELECT o.", target: "order_id", result: "SELECT o.order_id" },
      "选择连接并缓存需要的 Schema，在编辑器输入对象名或在别名后输入点号。", "从候选列表选择所需项；需要更宽松的搜索时，在设置中关闭「精准匹配」。"),
    topic("快速查看表结构", "0eed408", "编写 SQL 时，可以直接从表名查看字段和索引。", { kind: "inspect" },
      "在已连接的查询标签中，按住 ⌘（macOS）或 Ctrl（Windows/Linux），将鼠标移到 SQL 引用的表名上。",
      "看到下划线后点击表名，在弹出的结构检查器中查看字段。需要边写 SQL 边对照时，点击图钉保留窗口。"),
    topic("SQL 片段", "02d3716", "用提示词插入自己常用的 SQL 模板。", { kind: "suggest", surface: "sf", target: "sf · 通用查询", result: "SELECT * FROM" },
      "在「设置 → SQL补全 → 管理 SQL 片段」新增提示词和正文，保存。", "在任意编辑标签输入提示词的前缀，从补全列表选中片段插入。"),
    topic("语法诊断", "b0ab0d6", "在执行前发现语法、对象或字段引用问题。", { kind: "diagnostic" },
      "在编辑器设置开启「SQL 实时诊断」，停止输入片刻后查看标记。", "悬停在标记处查看提示，再修改 SQL。",
      added("2f21304", "Oracle 诊断支持识别原生表和同义词，以这些对象解析字段。")),
    topic("INSERT 可视化编辑", "2c4f126", "按字段修改 INSERT 中的值，并将修改写回脚本。", { kind: "insert" },
      "按住 ⌘ 或 Ctrl 点击受支持的 INSERT 关键字，按字段名或注释搜索，双击值编辑。", "切换单行或网格视图检查多条 VALUES，点「应用到 SQL」写回编辑器；需要执行时再点击工具栏「执行」。原文变化后先重新加载。"),
  ] },
  { title: "执行与事务", topics: [
    topic("执行范围", "b61681e", "按需要运行选区、光标处的语句或整个脚本。", { kind: "editor", surface: "SELECT 1;", target: "执行当前语句", result: "结果 1 → 1" },
      "为当前标签选择连接。有选区时点击执行可运行选中的 SQL；无选区时将光标放在目标语句上。", "要运行整个编辑器的内容，从执行按钮下拉菜单选择「执行整个脚本」。"),
    topic("独立结果集", "0fc991d", "保留原查询结果，在新的结果标签查看本次执行。", { kind: "menu", surface: "执行", target: "在新结果集执行当前语句", result: "结果 2" },
      "在执行下拉菜单选择「在新结果集执行当前语句」。", "在下方结果标签间切换以查看两次输出，结束后可关闭临时结果。"),
    topic("超时预警", "3ae3b4d", "后台查询超过指定时间时发出提醒。", { kind: "setting", surface: "设置 · 编辑器", target: "SQL 执行超时预警", result: "5 分钟" },
      "在「设置 → 编辑器」的 SQL 执行超时预警中输入分钟数，可设置多个提醒时间。", "查询标签处于后台时留意提醒并返回查看进度。预警不会自动取消查询，删除全部时间即可关闭。"),
    topic("高危语句提醒", "0fc991d", "为缺少 WHERE 的 UPDATE 或 DELETE 增加执行确认。", { kind: "status", surface: "DELETE FROM orders", target: "执行", result: "高危语句提醒" },
      "在编辑器设置中开启「高危语句提醒」。", "首次执行触发提示时检查影响范围，补充 WHERE，或在确认确实需要后按提示再次执行。"),
    topic("脚本错误处理", "8de03a1", "决定批量脚本遇到单条语句错误后是否继续。", { kind: "toggle", surface: "编辑器", target: "报错继续执行", result: "执行后续语句" },
      "在「设置 → 编辑器」切换「报错继续执行」。", "执行选中的多条 SQL 或整个脚本，在各结果标签查看失败语句与后续结果。"),
    topic("执行摘要", "3f4cc5c", "将批量非查询语句的执行结果汇总到一个标签中检索与排查。", { kind: "detail", surface: "执行摘要", target: "双击语句行", result: "第 3 条语句详情" },
      "执行多条 DML、DDL 或失败语句后，在结果区切换到「执行摘要」标签查看每条语句的状态、影响行与耗时。",
      "在结果栏右侧按「全部 / 成功 / 失败」下拉筛选，或在搜索框输入 SQL 与错误信息关键字。",
      "单击行可在编辑器中高亮定位对应 SQL；双击行或按 Enter 打开详情弹窗，查看完整错误信息与 SQL 并一键复制。"),
    topic("事务控制", "b61681e", "手动提交或回滚当前标签中的数据库变更。", { kind: "status", surface: "未提交事务", target: "提交事务", result: "已提交" },
      "需要核对后再提交时，在数据库连接设置关闭自动提交，再执行数据变更。", "有活动事务时，点击工具栏「提交事务」保存修改，或「回滚事务」放弃修改。自动提交成功的 DML 无法通过回滚按钮撤销。"),
    topic("断线恢复", "3b9045b", "重新连接后检查编辑内容与事务的实际状态。", { kind: "status", surface: "有待恢复内容", target: "恢复上次内容", result: "查询标签已恢复" },
      "事件通道中断后等待恢复，按工作空间提示恢复编辑器内容。", "在保护时间内且原 JDBC 会话仍有效时可继续处理事务；超时或后端进程退出后，核对回滚提示并重新查询。"),
    topic("执行计划", "2a1c8ed", "查看数据库估算的访问路径、索引和行数。", { kind: "plan" },
      "选择可生成计划的语句，从「执行」下拉菜单点「查看执行计划」。", "在计划标签展开算子树，点击节点查看条件和详情；工具栏可展开或折叠全部、切换原始文本、复制完整计划。"),
  ] },
  { title: "结果集", topics: [
    topic("数据选区", "045e677", "按单元格、行或列选择需要操作的数据。", { kind: "select" },
      "拖动单元格框选，点击行号选整行，点击表头选列。Shift 扩展范围，⌘/Ctrl 可追加选择。", "双击左上角的 # 全选当前结果。右键所选区域，菜单随选区类型改变。"),
    topic("列布局", "c37e4e4", "调整列的宽度和顺序，方便查看宽表。", { kind: "columns" },
      "拖动表头边缘调整列宽，双击边缘自动匹配。选中列后再次拖动可改变位置。", "表头右键可将选中列移到最左或最右，结果工具栏「复原列布局」可恢复排列。", added("604dace", "在宽表中拖动列到表格边缘，网格会自动横向滚动，继续拖到目标位置后松开。")),
    topic("列定位", "4cbb235", "在宽表中按列名或备注快速定位字段。", { kind: "setting", surface: "跳转列", target: "amount", result: "amount   120" },
      "点击结果工具栏「跳转列」，输入列名或注释并选择匹配项。", "需要连续查找多个字段时，使用图钉固定面板。"),
    topic("字段显示", "5ba2424", "只展示当前任务需要的字段。", { kind: "setting", surface: "筛选字段", target: "order_id", result: "order_id   1001" },
      "打开结果工具栏「筛选字段」，搜索并选择希望展示的列。", added("16baf8b", "也可选中表头后右键，从「筛选」选择「只展示选中字段」或「不展示选中字段」。")),
    topic("排序与筛选", "045e677", "按字段值排序或筛选结果行。", { kind: "setting", surface: "amount ≥", target: "100", result: "amount   120" },
      "在设置中启用表头排序或筛选，再使用目标列的表头控件。", "选择等于、包含、范围或为空等适用条件，填写值后点「应用」。点「清除」移除条件。"),
    topic("单记录视图", "b7fccc5", "逐字段阅读一条记录，适合列数较多的查询。", { kind: "detail", surface: "结果 1", target: "单个记录查看", result: "order_id   1001" },
      "选中目标记录，在结果工具栏点「单个记录查看」。", "用上一条、下一条切换记录，点击「返回结果表格」恢复网格。"),
    topic("记录比较", "baab9c5", "并排检查两个值或突出记录间相同和不同的部分。", { kind: "setting", surface: "比较记录", target: "高亮显示差异", result: "80 → 120" },
      "选择两个单元格，右键点「比较」查看值差异。", "要比较记录，使用结果工具栏「比较记录」，在选项中指定单列或完整记录，选择高亮相同或差异，并按需区分大小写。"),
    topic("选区统计", "baab9c5", "直接取得所选数值的合计。", { kind: "context", surface: "120 ＋ 80", target: "求和", result: "合计   200" },
      "选中需要汇总的数值单元格，或在表头选中数值列。", "右键选择「求和」，在结果底部读取合计，点关闭可收起。"),
    topic("SQL 生成", "045e677", "根据结果选区生成查询条件或数据变更语句。", { kind: "sql" },
      "选中单元格可复制为 IN 条件。选行时请点击行号，再右键「复制」生成 INSERT；能识别目标表和相应字段时，单元格或整行也可生成 UPDATE、DELETE。",
      added("3476859", "在单元格右键菜单选「复制为 = 语句」生成字段条件。目标表可确定时，「复制为 SELECT 语句」将这些条件放入查询。")),
    topic("结果编辑", "bd4f5e4", "在可编辑结果中逐行修改数据，也可以从剪贴板批量填入草稿。", { kind: "paste" },
      "关闭自动提交，执行受支持的 FOR UPDATE 查询，保持事务活动并开启结果编辑模式。",
      "双击单元格或按 F2 修改，右键可设置为 NULL。使用工具栏新增或删除行，也可右键行号克隆记录。",
      added("e57881d", "批量粘贴时先选目标单元格，右键选择「粘贴」或「按分隔符粘贴…」。选择拆分或原文填充；有表头时勾选「首行为列名」。"),
      added("e57881d", "点「预览」核对列映射和新增行，再点「确认」。需要重来时，通过「撤销结果草稿」整次撤销粘贴。"),
      added("0116621", "单表 FOR UPDATE 查询同时包含显式字段与通配符（如 SELECT a.field, a.*）时也可进入编辑模式，重复显示的同一基表字段会自动同步修改并在值冲突时阻止提交。"),
      "核对草稿后点击「应用更改」，再从主工具栏提交或回滚当前事务。"),
  ] },
  { title: "数据导入与导出", topics: [
    topic("数据导入导出", "b61681e", "将 CSV 或 TSV 导入数据库，也可以把查询结果或选区保存为文件。", { kind: "detail", surface: "orders.csv", target: "预览文件", result: "order_id   amount" },
      "导入时选择数据库连接，从「更多操作 → 导入 CSV / TSV」选择文件，指定编码、分隔符和目标表，再点「预览文件」。",
      "将源字段映射到目标字段，留空可跳过对应列。核对前五行预览，确认列位置和编码后点「开始导入」。",
      "导出时从结果工具栏选择 CSV、Excel 或 SQL 文件。需要导出选区时，右键单元格、行号或表头选择「导出为」。SQL 导出需要能确定目标表。",
      "结果标记为「已截断」时，可选择「导出可见数据」或「导出全部数据」。完整导出期间保持连接。"),
    topic("网格截图", "e90c707", "把选中的网格数据排版为可分享的 PNG。", { kind: "detail", surface: "截图预览", target: "保存 PNG", result: "orders.png" },
      "选择结果数据，从右键「导出为 → 截图」打开预览。", "可修改标题、主题、窗口按钮、转置、字段名、类型和描述、行号、换行及紧凑布局。核对预览后点「保存 PNG」。"),
  ] },
  { title: "状态栏", topics: [
    topic("定时刷新", "a0e5b38", "按指定间隔重新执行当前可刷新的查询。", { kind: "refresh" },
      "在可刷新的查询结果下单击状态栏「定时刷新」开关，再次单击可停止。", "右键同一按钮选择 5、10、30、60 秒，或通过「自定义…」输入周期。切换查询或结果标签后检查开关状态。"),
    topic("字段备注", "9f21c8c", "查看选中字段的完整备注及来源。", { kind: "detail", surface: "字段备注", target: "order_id", result: "订单编号 number(10,0)" },
      "在状态栏设置开启「显示选中列字段备注」，然后点击一个有备注的结果单元格。", "双击底部备注，查看字段、完整路径、类型与备注，点「复制备注」复制全文。", added("b012f05", "选中单元格后，备注后会显示字段类型。字符列可显示 varchar2(32)，数值列可显示 number(10,2)。")),
    topic("通知中心", "41ca88b", "统一收纳应用提醒与系统状态，按时间分组查看并集中处理未读通知。", { kind: "status", surface: "状态栏 · 通知", target: "系统状态和通知", result: "通知抽屉 · 全部已读" },
      "操作反馈与状态提醒会在右下角以卡片浮现，悬停可暂停自动关闭，点击操作按钮或卡片可直接处理。",
      "点击状态栏右侧的铃铛按钮或未读徽标打开「通知」抽屉，按「刚刚」「今天较早」「昨天」「更早」分组查看通知。",
      "在抽屉中可逐条关闭通知，或点击顶部「全部已读」「清空」整理列表。"),
  ] },
  { title: "查询历史", topics: [
    topic("历史查询与复用", "b61681e", "检索历史记录，核对执行详情，并在新查询中复用 SQL。", { kind: "detail", surface: "查询历史详情", target: "载入新查询", result: "SELECT * FROM orders" },
      "从「更多操作 → 查询历史」输入 SQL 片段检索，翻页查看记录，刷新可获取最新执行情况。",
      added("eb8c819", "列表中的执行时间按北京时间展示。"),
      added("4cbb235", "按执行类别、北京时间起止日期或系统／环境／链接筛选，点「应用」生效。可单独清除条件，或重置全部筛选。"),
      added("4cbb235", "点击记录查看完整 SQL、连接上下文、耗时、行数和错误信息。可复制 SQL 或错误信息。"),
      added("4cbb235", "在详情中点击「载入新查询」，核对原链接和数据库上下文后再执行。")),
  ] },
  { title: "任务管理器", topics: [
    topic("JDBC 会话", "5516952", "按连接查看会话与执行记录，检查连通性，并处理失效连接。", { kind: "status", surface: "空闲连接", target: "探活", result: "探活 8 ms" },
      "在「更多操作 → 任务管理器」按线程、连接或编辑器筛选，刷新后核对各会话的占用与事务状态。",
      "展开线程查看执行记录，点「查看 SQL」阅读完整语句。对空闲连接点「探活」可查看响应状态和耗时。",
      "需要强制断开时，先核对所属编辑器、运行中的 SQL 和未提交事务，再点「强制断开」并确认。断开可能终止 SQL 或丢失未提交的修改。",
      added("089e3b3", "「清理过期数据」会清除已完成的执行记录并复位过期空槽位；活动连接和运行中的 SQL 会保留。")),
    topic("JVM 资源", "7b880b9", "查看本地 Java 后端的 CPU 与堆内存使用趋势。", { kind: "charts" },
      "打开任务管理器并展开「Java 后端资源」。", "结合 CPU、堆内存历史和当前活动会话，判断资源消耗是否随查询结束而回落。"),
    topic("内存回收", "7b880b9", "释放大型结果后，可在后端空闲时请求垃圾回收。", { kind: "status", surface: "Java 后端资源", target: "内存回收", result: "冷却倒计时" },
      "在 Java 后端资源面板点击「内存回收」，阅读提示并确认；仍被结果引用的数据会继续占用内存。", "冷却期间通过按钮查看剩余时间；开启自动回收后，面板会显示等待空闲或冷却的状态。"),
  ] },
  { title: "设置", topics: [
    topic("界面外观", "b61681e", "选择工作台使用的明暗主题。", { kind: "setting", surface: "界面主题", target: "深色", result: "深色" },
      "在「更多操作 → 设置 → 外观」选择跟随系统、亮色或深色。", "工具栏右侧的主题按钮可快速切换当前外观。"),
    topic("配色方案", "e30cd74", "分别调整亮色和深色模式的编辑器与结果表格。", { kind: "setting", surface: "配色方案", target: "语法颜色", result: "SELECT" },
      "点击「配置配色方案」，选择模式和预设，再调整字体、字号、行高、语法颜色、粗体或斜体。", "在结果集预览检查表头、选区、斑马纹和比较色，点「保存」应用。", added("60cfe63", "在 Loading 动画中选择 SQL Timeline，可预览执行时间线。")),
    topic("快捷键", "ef43b69", "为常用操作设置适合自己的按键组合。", { kind: "binding" },
      "打开「设置 → 配置快捷键」，找到操作，点击右侧按键开始录制。", "按下组合键；若提示冲突或保留键，改用其他组合。可单独清除绑定，或恢复默认。"),
    topic("编辑器显示", "a2d77c5", "调整长行和长脚本在编辑区中的显示。", { kind: "toggle", surface: "编辑器", target: "自动换行", result: "长行折行" },
      "在设置的编辑器区域切换「显示 Minimap」和「自动换行」。", added("abc6822", "打开「彩虹括号」，用不同颜色区分 SQL 的括号嵌套层级。")),
    topic("执行策略", "fb7654a", "按工作习惯调整诊断、风险提醒和长查询提醒。", { kind: "toggle", surface: "编辑器", target: "高危语句提醒", result: "已开启" },
      "在设置的编辑器区域切换 SQL 实时诊断与高危语句提醒，填写后台超时预警的分钟数。", added("8de03a1", "批量脚本需要跳过失败语句时，打开「报错继续执行」。")),
    topic("连接策略", "f3bf377", "设置事务模式、连接容量和空闲会话的保留时间。", { kind: "setting", surface: "数据库连接", target: "最大活动链接数", result: "8" },
      "在数据库连接设置选择是否自动提交，设置最大活动链接数。同一链接的多个编辑标签分别占用会话。", "设置空闲回收和事务断连回滚时间，分别控制空闲连接释放与断线后的事务保护时长。"),
    topic("补全策略", "e7b9344", "控制 SQL 补全的匹配方式、候选数量和缓存。", { kind: "toggle", surface: "SQL 补全", target: "精准匹配", result: "前缀匹配" },
      added("02d3716", "开启「精准匹配」可按前缀查找，关闭后可按字符顺序模糊匹配对象和字段。"), "调整候选数量，或查看补全缓存占用。清理缓存也会清除已加载的对象树，之后按需重新缓存。"),
    topic("结果集显示", "b61681e", "调整取数、宽表显示、字段筛选和表头行为。", { kind: "toggle", surface: "结果集", target: "表头显示字段备注", result: "订单编号" },
      "在结果集设置调整单页行数、流式推送行数、CLOB 显示长度和预渲染缓冲。", "选择字段筛选保留范围，并按需开启双击表头复制列名、排序、筛选、字段备注和斑马纹。", added("39d7f19", "阅读长值时，可在这里设置「老年模式默认字号」。")),
    topic("复制格式", "b40eaa0", "指定复制多列数据时用于分隔字段的字符。", { kind: "setting", surface: "多列复制分隔符", target: "逗号", result: "1001,120" },
      "在「设置 → 结果集」选择逗号、Tab、分号或竖线。",
      "回到结果集复制多列，粘贴到目标工具检查字段边界。",
      added("0116621", "快捷键与常规复制默认按原文输出；需要转义分隔符、引号或换行符时，右键单元格、行号或表头选择「复制数据（转义）」或「复制列名和数据（转义）」。")),
    topic("性能配置", "7b880b9", "设置大型结果释放后触发自动内存回收的条件。", { kind: "toggle", surface: "性能", target: "自动内存回收", result: "等待后端空闲" },
      "在设置的「性能」区域启用自动内存回收，并指定行数阈值。", "达到阈值的结果释放后，后端会等待空闲再请求回收，可在任务管理器查看等待状态。"),
  ] },
];

export const availableHelpVersions = helpVersions.filter(version => helpCatalog.some(section =>
  section.topics.some(topic => topic.steps.some(step => step.version === version))));

export function resolveHelpVersion(version: string): string {
  const normalized = version.replace(/^v/i, "").trim();
  if (!normalized) return "";
  const seriesVersion = `v${normalized.split(".").slice(0, 2).join(".")}`;
  return availableHelpVersions.includes(seriesVersion) ? seriesVersion : "";
}
