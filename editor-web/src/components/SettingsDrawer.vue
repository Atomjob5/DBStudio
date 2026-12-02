<template>
  <el-drawer :model-value="modelValue" title="设置" size="420px" class="settings-drawer"
             @update:model-value="$emit('update:modelValue', $event)">
    <el-form label-position="top" class="settings-form">
      <section class="settings-section">
        <div class="section-heading">
          <div><strong>外观</strong><span>当前显示为{{ resolvedTheme === "dark" ? "深色" : "亮色" }}</span></div>
        </div>
        <el-form-item label="界面主题">
          <el-radio-group :model-value="theme" class="theme-options" @update:model-value="themeChanged">
            <el-radio-button value="system"><el-icon><FollowSystemIcon /></el-icon>跟随系统</el-radio-button>
            <el-radio-button value="light"><el-icon><SunIcon /></el-icon>亮色</el-radio-button>
            <el-radio-button value="dark"><el-icon><MoonIcon /></el-icon>深色</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <button type="button" class="navigation-setting-row navigation-setting-row--separated" @click="$emit('openAppearance')">
          <span class="setting-label"><span>配置配色方案</span></span>
          <el-icon class="navigation-setting-arrow" aria-hidden="true"><ChevronRightIcon /></el-icon>
        </button>
      </section>

      <section class="settings-section shortcut-settings">
        <div class="section-heading">
          <div><strong>快捷键</strong><span>按界面区域配置应用操作快捷键</span></div>
        </div>
        <button type="button" class="navigation-setting-row" @click="$emit('openShortcuts')">
          <span class="setting-label"><span>配置快捷键</span></span>
          <el-icon class="navigation-setting-arrow" aria-hidden="true"><ChevronRightIcon /></el-icon>
        </button>
      </section>

      <section class="settings-section mcp-settings">
        <div class="section-heading">
          <div><strong>MCP 服务</strong><span>向本机 AI 客户端暴露受控只读数据库能力</span></div>
        </div>
        <button type="button" class="navigation-setting-row" @click="$emit('openMcp')">
          <span class="setting-label"><span>配置 MCP 服务</span></span>
          <el-icon class="navigation-setting-arrow" aria-hidden="true"><ChevronRightIcon /></el-icon>
        </button>
      </section>

      <section class="settings-section editor-settings">
        <div class="section-heading"><div><strong>编辑器</strong><span>控制 SQL 编辑区域的显示与排版</span></div></div>
        <el-form-item class="compact-setting-row">
          <template #label><div class="setting-label"><span>显示 Minimap</span></div></template>
          <el-switch size="small" aria-label="显示 Minimap" :model-value="minimapEnabled"
                     @update:model-value="$emit('update:minimapEnabled', $event === true)" />
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label><div class="setting-label"><span>自动换行</span></div></template>
          <el-switch size="small" aria-label="自动换行" :model-value="wordWrapEnabled"
                     @update:model-value="$emit('update:wordWrapEnabled', $event === true)" />
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label><div class="setting-label"><span>彩虹括号</span></div></template>
          <el-switch size="small" aria-label="彩虹括号" :model-value="rainbowBracketsEnabled"
                     @update:model-value="$emit('update:rainbowBracketsEnabled', $event === true)" />
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>SQL 实时诊断</span>
              <el-tooltip content="停止输入 400 毫秒后检查语法、对象、字段及安全风险；诊断提示不会阻止执行。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="SQL 实时诊断说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-switch size="small" aria-label="SQL 实时诊断" :model-value="sqlDiagnosticsEnabled"
                     @update:model-value="$emit('update:sqlDiagnosticsEnabled', $event === true)" />
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>高危语句提醒</span>
              <el-tooltip content="对未包含 WHERE 的 UPDATE、DELETE，首次执行时提示再次执行确认。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="高危语句提醒说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-switch size="small" aria-label="高危语句提醒" :model-value="dangerousStatementWarningEnabled"
                     @update:model-value="$emit('update:dangerousStatementWarningEnabled', $event === true)" />
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>报错继续执行</span>
              <el-tooltip content="执行选中的多条 SQL 或整个脚本时，单条 SQL 报错不会阻止后续语句；取消执行仍会停止任务。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="报错继续执行说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-switch size="small" aria-label="报错继续执行" :model-value="continueOnError"
                     @update:model-value="$emit('update:continueOnError', $event === true)" />
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>SQL 执行超时预警</span>
              <el-tooltip content="仅当来源编辑器处于后台时提醒；预警不会自动停止 SQL。删除全部时间即可关闭。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="SQL 执行超时预警说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-select :suffix-icon="ChevronDownIcon" :clear-icon="ClearIcon" v-model="executionWarningSelectValues" class="execution-warning-select" multiple filterable
                     allow-create default-first-option clearable collapse-tags :max-collapse-tags="1"
                     :reserve-keyword="false" placeholder="输入分钟数" aria-label="SQL 执行超时预警时间">
            <el-option v-for="minute in executionWarningOptions" :key="minute" :label="`${minute} 分钟`"
                       :value="String(minute)" />
          </el-select>
        </el-form-item>
      </section>

      <section class="settings-section connection-settings">
        <div class="section-heading"><div><strong>数据库连接</strong><span>控制事务模式、活动会话与空闲回收</span></div></div>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>自动提交事务</span>
              <el-tooltip content="开启后，每条DML成功执行即提交，无法再通过回滚按钮撤销。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="自动提交事务说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-switch size="small" aria-label="自动提交事务" :model-value="autoCommit"
                     @update:model-value="$emit('update:autoCommit', $event === true)" />
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>最大活动链接数</span>
              <el-tooltip content="限制整个DBStudio进程持有的编辑器JDBC会话数量；同一链接的多个标签分别计数，保存配置不计数。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="最大活动链接数说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-input-number class="compact-number" size="small" :model-value="maxActiveSessions" :min="1" :max="100" controls-position="right"
            @update:model-value="$emit('update:maxActiveSessions', $event ?? 10)">
            <template #increase-icon><ChevronUpIcon /></template>
            <template #decrease-icon><ChevronDownIcon /></template>
          </el-input-number>
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>空闲链接回收时间(分钟)</span>
              <el-tooltip content="仅释放未执行查询且没有未提交事务的空闲会话，再次使用时会自动重连。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="空闲链接回收时间说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <div class="number-with-unit"><el-input-number class="compact-number" size="small" :model-value="idleTimeoutMinutes" :min="1" :max="1440" controls-position="right"
            @update:model-value="$emit('update:idleTimeoutMinutes', $event ?? 10)">
            <template #increase-icon><ChevronUpIcon /></template>
            <template #decrease-icon><ChevronDownIcon /></template>
          </el-input-number></div>
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>事务断连回滚时间(分钟)</span>
              <el-tooltip content="浏览器或事件通道断开后，未提交事务会保留原JDBC至该时间；超时后自动回滚。Java进程退出时无法恢复事务。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="事务断连回滚时间说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <div class="number-with-unit"><el-input-number class="compact-number" size="small"
            :model-value="transactionDisconnectRollbackMinutes" :min="1" :max="1440" controls-position="right"
            @update:model-value="$emit('update:transactionDisconnectRollbackMinutes', $event ?? 10)">
            <template #increase-icon><ChevronUpIcon /></template>
            <template #decrease-icon><ChevronDownIcon /></template>
          </el-input-number></div>
        </el-form-item>
      </section>

      <section class="settings-section completion-settings">
        <div class="section-heading"><div><strong>SQL补全</strong><span>上下文建议与浏览器持久缓存</span></div></div>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>精准匹配</span>
              <el-tooltip content="开启后仅匹配以输入内容开头的候选；关闭后表、视图、Schema和字段支持按字符顺序模糊匹配。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="精准匹配说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-switch size="small" aria-label="精准匹配" :model-value="completionPreciseMatchingEnabled"
                     @update:model-value="$emit('update:completionPreciseMatchingEnabled', $event === true)" />
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>补全候选词数量</span>
              <el-tooltip content="每次最多返回给编辑器的候选数量；继续输入会在Worker中重新筛选。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="补全候选词数量说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-input-number class="compact-number" size="small" :model-value="completionCandidateLimit"
            :min="10" :max="1000" :step="10" controls-position="right"
            @update:model-value="$emit('update:completionCandidateLimit', $event ?? 100)">
            <template #increase-icon><ChevronUpIcon /></template>
            <template #decrease-icon><ChevronDownIcon /></template>
          </el-input-number>
        </el-form-item>
        <el-form-item class="compact-setting-row completion-cache-row navigation-setting-predecessor">
          <template #label>
            <div class="setting-label"><span>补全缓存占用</span>
              <el-tooltip content="统计浏览器IndexedDB中的紧凑补全快照；清理会同时清除已加载的对象树，但不会影响连接或查询结果。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="补全缓存占用说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <div class="completion-cache-control">
            <span data-testid="completion-cache-stats">约 {{ completionCacheSize }} · {{ completionCacheEnvironmentCount }}个环境<span v-if="completionCacheLoadingCount"> · {{ completionCacheLoadingCount }}项加载中</span></span>
            <el-button text type="danger" size="small" :icon="ClearCacheIcon" aria-label="清理全部补全缓存"
                       :disabled="!canClearCompletionCaches" @click="$emit('clearCompletionCaches')">清理</el-button>
          </div>
        </el-form-item>
        <button type="button" class="navigation-setting-row" @click="$emit('openCompletionSnippets')">
          <span class="setting-label"><span>管理 SQL 片段</span></span>
          <el-icon class="navigation-setting-arrow" aria-hidden="true"><ChevronRightIcon /></el-icon>
        </button>
      </section>

      <section class="settings-section result-settings">
        <div class="section-heading"><div><strong>结果集</strong><span>数据获取能力、列布局与复制</span></div></div>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>单页展示行数</span>
              <el-tooltip content="限制单次查询结果集返回笔数，完整导出不受影响。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="单页展示行数"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-input-number class="compact-number" size="small" :model-value="maxRows" :min="1" :max="100000" :step="500" controls-position="right"
            @update:model-value="$emit('update:maxRows', $event ?? 1000)">
            <template #increase-icon><ChevronUpIcon /></template>
            <template #decrease-icon><ChevronDownIcon /></template>
          </el-input-number>
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>流式推送行数</span>
              <el-tooltip content="控制每个查询结果事件传输的行数。值越小首屏越快，但事件触发更频繁。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="流式推送行数说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-input-number class="compact-number" size="small" :model-value="streamBatchRows" :min="1" :max="1000" :step="50" controls-position="right"
            @update:model-value="$emit('update:streamBatchRows', $event ?? 100)">
            <template #increase-icon><ChevronUpIcon /></template>
            <template #decrease-icon><ChevronDownIcon /></template>
          </el-input-number>
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>CLOB 长度(字符)</span>
              <el-tooltip content="控制结果集展示时每个 CLOB 最多读取的字符数；提高后会增加内存占用和传输量，完整查看与下载不受影响。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="CLOB 长度说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <div class="number-with-unit"><el-input-number class="compact-number" size="small"
            :model-value="clobMaxCharacters" :min="1" :max="1000000" :step="1000" controls-position="right"
            @update:model-value="$emit('update:clobMaxCharacters', $event ?? 10000)">
            <template #increase-icon><ChevronUpIcon /></template>
            <template #decrease-icon><ChevronDownIcon /></template>
          </el-input-number></div>
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label><div class="setting-label"><span>老年模式默认字号</span></div></template>
          <div class="number-with-unit">
            <el-input-number class="compact-number" size="small" aria-label="老年模式默认字号"
              :model-value="seniorModeFontSize" :min="MIN_SENIOR_MODE_FONT_SIZE" :max="MAX_SENIOR_MODE_FONT_SIZE"
              :step="SENIOR_MODE_FONT_SIZE_STEP" :step-strictly="true" controls-position="right"
              @update:model-value="$emit('update:seniorModeFontSize', normalizeSeniorModeFontSize($event))">
              <template #increase-icon><ChevronUpIcon /></template>
              <template #decrease-icon><ChevronDownIcon /></template>
            </el-input-number>
            <span>px</span>
          </div>
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>可编辑大字段上限(MiB)</span>
              <el-tooltip content="CLOB、BLOB 与 RAW 草稿采用临时文件流式读写；超过上限会在写入数据库前拒绝。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="可编辑大字段上限说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <div class="number-with-unit"><el-input-number class="compact-number" size="small"
            :model-value="Math.round(maxLobBytes / 1048576)" :min="1" :max="1024" :step="16" controls-position="right"
            @update:model-value="$emit('update:maxLobBytes', ($event ?? 256) * 1048576)">
            <template #increase-icon><ChevronUpIcon /></template>
            <template #decrease-icon><ChevronDownIcon /></template>
          </el-input-number></div>
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>预渲染缓冲(屏宽)</span>
              <el-tooltip content="控制可视区域四周最多额外渲染的屏数；宽表会自动收缩缓冲，避免单元格过多导致卡顿。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="预渲染缓冲说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <div class="number-with-unit">
            <el-input-number class="compact-number" size="small" aria-label="预渲染缓冲"
              :model-value="scrollOptimizationBufferScreens"
              :min="0.5" :max="3" :step="0.5" :precision="1" controls-position="right"
              @update:model-value="$emit('update:scrollOptimizationBufferScreens', $event ?? 1)">
              <template #increase-icon><ChevronUpIcon /></template>
              <template #decrease-icon><ChevronDownIcon /></template>
            </el-input-number>
          </div>
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>字段筛选保留范围</span>
              <el-tooltip content="当前结果集始终独立；当前编辑标签下，普通执行会按同一语句位置且字段集合完全一致时继承字段筛选，在新结果集执行时不会继承。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="字段筛选保留范围说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-radio-group size="small" :model-value="columnLayoutScope" @update:model-value="layoutScopeChanged">
            <el-radio-button value="result">当前结果集</el-radio-button>
            <el-radio-button value="editor">当前编辑标签</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label><div class="setting-label"><span>双击表头复制列名</span></div></template>
          <el-switch size="small" :model-value="copyHeaderOnDoubleClick"
                     @update:model-value="copyHeaderToggleChanged" />
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label><div class="setting-label"><span>启用表头排序</span></div></template>
          <el-switch size="small" :model-value="headerSortingEnabled"
                     @update:model-value="$emit('update:headerSortingEnabled', $event === true)" />
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label><div class="setting-label"><span>启用表头筛选</span></div></template>
          <el-switch size="small" :model-value="headerFilteringEnabled"
                     @update:model-value="$emit('update:headerFilteringEnabled', $event === true)" />
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>表头显示字段备注</span>
              <el-tooltip content="字段名下方显示一行字段备注；超长内容会省略，不影响默认列宽。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="表头字段备注说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-switch size="small" :model-value="showColumnRemarksInHeader"
                     @update:model-value="$emit('update:showColumnRemarksInHeader', $event === true)" />
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label><div class="setting-label"><span>斑马纹</span></div></template>
          <el-switch size="small" aria-label="斑马纹" :model-value="zebraStripesEnabled"
                     @update:model-value="$emit('update:zebraStripesEnabled', $event === true)" />
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>多列复制分隔符</span>
              <el-tooltip content="用于复制多列时连接字段；快捷键与常规复制按原文复制，可在右键菜单选择转义复制。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="多列复制分隔符说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-radio-group class="separator-options" size="small" :model-value="copySeparator" @update:model-value="copySeparatorChanged">
            <el-radio-button value="comma" aria-label="逗号分隔符">,</el-radio-button>
            <el-radio-button value="tab" aria-label="Tab分隔符">Tab</el-radio-button>
            <el-radio-button value="semicolon" aria-label="分号分隔符">;</el-radio-button>
            <el-radio-button value="pipe" aria-label="竖线分隔符">|</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>结果集首尾快跳</span>
              <el-tooltip content="连续点击左、右箭头 5 次，可分别跳至首个、末个结果集。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="结果集首尾快跳说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-switch size="small" aria-label="结果集首尾快跳" :model-value="jumpToLastOnFiveClicks"
                     @update:model-value="$emit('update:jumpToLastOnFiveClicks', $event === true)" />
        </el-form-item>
      </section>

      <section class="settings-section performance-settings">
        <div class="section-heading"><div><strong>性能</strong><span>达到指定行数的结果释放后，等待后端空闲再请求 Java 内存回收，可能引起短暂停顿。</span></div></div>
        <el-form-item class="compact-setting-row" label="自动内存回收">
          <el-switch :model-value="autoMemoryReclaimEnabled" @update:model-value="$emit('update:autoMemoryReclaimEnabled', Boolean($event))" />
        </el-form-item>
        <el-form-item class="compact-setting-row" label="内存回收阈值（行）">
          <el-input-number class="compact-number" size="small" :model-value="memoryReclaimThresholdRows" :min="1" :max="10000000" :step="1000" :disabled="!autoMemoryReclaimEnabled" controls-position="right"
            @update:model-value="$emit('update:memoryReclaimThresholdRows', $event ?? 10000)">
            <template #increase-icon><ChevronUpIcon /></template><template #decrease-icon><ChevronDownIcon /></template>
          </el-input-number>
        </el-form-item>
      </section>
      <section class="settings-section status-bar-settings">
        <div class="section-heading"><div><strong>状态栏</strong><span>控制当前结果列的辅助信息</span></div></div>
        <el-form-item class="compact-setting-row">
          <template #label>
            <div class="setting-label"><span>显示选中列字段备注</span>
              <el-tooltip content="点击结果单元格后在状态栏显示字段备注；双击备注可查看和复制完整内容。" placement="top">
                <el-icon class="setting-help" tabindex="0" aria-label="状态栏字段备注说明"><QuestionFilled /></el-icon>
              </el-tooltip>
            </div>
          </template>
          <el-switch size="small" :model-value="showSelectedColumnRemarks"
                     @update:model-value="$emit('update:showSelectedColumnRemarks', $event === true)" />
        </el-form-item>
      </section>
    </el-form>
  </el-drawer>
</template>

<script setup lang="ts">
import {
  ChevronDownIcon, ChevronRightIcon, ChevronUpIcon, ClearCacheIcon, ClearIcon, FollowSystemIcon,
  HelpCircleIcon as QuestionFilled, MoonIcon, SunIcon
} from "../icons";
import { computed } from "vue";
import type { ResolvedTheme, ThemePreference } from "../types";
import type { ColumnLayoutScope } from "../columnLayout";
import type { CopySeparator } from "../resultCopy";
import { MAX_SENIOR_MODE_FONT_SIZE, MIN_SENIOR_MODE_FONT_SIZE, normalizeSeniorModeFontSize,
  SENIOR_MODE_FONT_SIZE_STEP } from "../seniorModeFontSize";
import { DEFAULT_EXECUTION_WARNING_MINUTES, MAX_EXECUTION_WARNING_MINUTES,
  MIN_EXECUTION_WARNING_MINUTES,
  normalizeExecutionWarningMinutes } from "../executionWarningSettings";

const props = defineProps<{ modelValue: boolean; theme: ThemePreference; resolvedTheme: ResolvedTheme; maxRows: number;
  autoMemoryReclaimEnabled: boolean; memoryReclaimThresholdRows: number;
  streamBatchRows: number; clobMaxCharacters: number; seniorModeFontSize: number; maxLobBytes: number; columnLayoutScope: ColumnLayoutScope; copyHeaderOnDoubleClick: boolean;
  copySeparator: CopySeparator; maxActiveSessions: number; idleTimeoutMinutes: number;
  jumpToLastOnFiveClicks: boolean;
  headerSortingEnabled: boolean; headerFilteringEnabled: boolean;
  showColumnRemarksInHeader: boolean; zebraStripesEnabled: boolean;
  scrollOptimizationBufferScreens: number; showSelectedColumnRemarks: boolean;
  autoCommit: boolean;
  transactionDisconnectRollbackMinutes: number;
  completionCacheSize: string; completionCacheEnvironmentCount: number; completionCacheLoadingCount: number;
  completionCandidateLimit: number; completionPreciseMatchingEnabled: boolean;
  canClearCompletionCaches: boolean;
  minimapEnabled: boolean; wordWrapEnabled: boolean; rainbowBracketsEnabled: boolean; sqlDiagnosticsEnabled: boolean;
  dangerousStatementWarningEnabled: boolean; continueOnError: boolean;
  executionWarningMinutes: number[] }>();
const emit = defineEmits<{ "update:modelValue": [value: boolean]; "update:theme": [value: ThemePreference]; "openAppearance": [];
  "update:autoMemoryReclaimEnabled": [value: boolean]; "update:memoryReclaimThresholdRows": [value: number];
  "update:minimapEnabled": [value: boolean]; "update:wordWrapEnabled": [value: boolean]; "update:rainbowBracketsEnabled": [value: boolean];
  "update:sqlDiagnosticsEnabled": [value: boolean];
  "update:dangerousStatementWarningEnabled": [value: boolean];
  "update:continueOnError": [value: boolean];
  "update:maxRows": [value: number]; "update:streamBatchRows": [value: number]; "update:clobMaxCharacters": [value: number];
  "update:seniorModeFontSize": [value: number];
  "update:maxLobBytes": [value: number];
  "update:columnLayoutScope": [value: ColumnLayoutScope]; "update:copyHeaderOnDoubleClick": [value: boolean];
  "update:copySeparator": [value: CopySeparator]; "update:maxActiveSessions": [value: number];
  "update:autoCommit": [value: boolean];
  "update:jumpToLastOnFiveClicks": [value: boolean];
  "update:headerSortingEnabled": [value: boolean]; "update:headerFilteringEnabled": [value: boolean];
  "update:showColumnRemarksInHeader": [value: boolean];
  "update:zebraStripesEnabled": [value: boolean];
  "update:scrollOptimizationBufferScreens": [value: number];
  "update:showSelectedColumnRemarks": [value: boolean];
  "update:idleTimeoutMinutes": [value: number]; "update:transactionDisconnectRollbackMinutes": [value: number];
  "update:completionCandidateLimit": [value: number];
  "update:completionPreciseMatchingEnabled": [value: boolean];
  "update:executionWarningMinutes": [value: number[]];
  clearCompletionCaches: []; openShortcuts: []; openCompletionSnippets: []; openMcp: [] }>();
const executionWarningOptions = computed(() => [...new Set([
  ...DEFAULT_EXECUTION_WARNING_MINUTES,
  ...normalizeExecutionWarningMinutes(props.executionWarningMinutes)
])].sort((left, right) => left - right));
const executionWarningSelectValues = computed<string[]>({
  get: () => normalizeExecutionWarningMinutes(props.executionWarningMinutes).map(String),
  set: (values) => {
    if (!Array.isArray(values)) return;
    const minutes = values.map((value) => String(value).trim());
    if (minutes.some((value) => !/^\d+$/.test(value))) return;
    const numericValues = minutes.map(Number);
    if (numericValues.some((value) => !Number.isSafeInteger(value)
      || value < MIN_EXECUTION_WARNING_MINUTES || value > MAX_EXECUTION_WARNING_MINUTES)) return;
    emit("update:executionWarningMinutes", normalizeExecutionWarningMinutes(numericValues));
  }
});
function themeChanged(value: string | number | boolean | undefined): void {
  if (value === "system" || value === "dark" || value === "light") emit("update:theme", value);
}
function layoutScopeChanged(value: string | number | boolean | undefined): void {
  if (value === "result" || value === "editor") emit("update:columnLayoutScope", value);
}
function copySeparatorChanged(value: string | number | boolean | undefined): void {
  if (value === "comma" || value === "tab" || value === "semicolon" || value === "pipe") {
    emit("update:copySeparator", value);
  }
}
function copyHeaderToggleChanged(value: string | number | boolean): void {
  emit("update:copyHeaderOnDoubleClick", value === true);
}
</script>

<style scoped>
.settings-form { display: flex; flex-direction: column; gap: 16px; }
.settings-section {
  padding: 16px;
  border: 1px solid var(--db-border-soft);
  border-radius: 14px;
  background: var(--db-content);
  background: color-mix(in srgb, var(--db-content) 82%, transparent);
}
.section-heading { margin-bottom: 15px; }
.section-heading div { display: flex; flex-direction: column; gap: 3px; }
.section-heading strong { font-size: 14px; font-weight: 650; }
.section-heading span { color: var(--db-muted); font-size: 11px; }
.theme-options { display: flex; width: 100%; }
.theme-options :deep(.el-radio-button) { flex: 1; }
.theme-options :deep(.el-radio-button__inner) { width: 100%; padding-inline: 8px; }
.theme-options .el-icon { margin-right: 5px; vertical-align: -2px; }
.compact-setting-row,
.navigation-setting-row {
  display: grid;
  grid-template-columns: minmax(142px, 1fr) auto;
  min-height: 40px;
  margin: 0;
  padding: 4px 0;
  align-items: center;
  column-gap: 12px;
  border-bottom: 1px solid var(--db-border-soft);
}
.navigation-setting-row {
  width: 100%;
  box-sizing: border-box;
  border-top: 0;
  border-right: 0;
  border-left: 0;
  border-radius: 0;
  appearance: none;
  background: transparent;
  font-family: inherit;
  text-align: left;
  cursor: pointer;
  transition: background-color 120ms ease, color 120ms ease;
}
.compact-setting-row:last-child,
.navigation-setting-row:last-child { border-bottom: 0; }
.navigation-setting-row--separated { border-top: 1px solid var(--db-border-soft); }
.navigation-setting-row:hover { background: color-mix(in srgb, var(--db-text) 5%, transparent); }
.navigation-setting-row:active { background: color-mix(in srgb, var(--db-text) 9%, transparent); }
.navigation-setting-row:focus-visible {
  border-radius: 6px;
  outline: 2px solid var(--db-accent);
  outline-offset: 2px;
}
.navigation-setting-arrow { color: var(--db-muted); font-size: 14px; }
.navigation-setting-predecessor { margin-bottom: 0 !important; }
.settings-section :deep(.el-form-item:last-of-type) { margin-bottom: 12px; }
.result-settings .section-heading { margin-bottom: 8px; }
.compact-setting-row :deep(.el-form-item__label),
.navigation-setting-row {
  color: var(--db-text);
  font-size: 12px;
  font-weight: 550;
  line-height: 1.25;
}
.compact-setting-row :deep(.el-form-item__label) {
  width: auto !important;
  height: auto;
  margin: 0;
  padding: 0;
  justify-content: flex-start;
  color: var(--db-text);
  line-height: 1.25;
}
.compact-setting-row :deep(.el-form-item__content) {
  min-width: 0;
  margin: 0 !important;
  justify-content: flex-end;
  line-height: normal;
}
.setting-label { display: flex; min-width: 0; align-items: center; gap: 5px; }
.setting-label > span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.setting-help {
  flex: none;
  color: var(--db-muted);
  font-size: 13px;
  cursor: help;
}
.setting-help:hover, .setting-help:focus-visible { color: var(--db-accent); outline: none; }
.compact-number { width: 132px; }
.compact-setting-row :deep(.el-radio-button__inner) { padding-inline: 9px; }
.number-with-unit { display: flex; align-items: center; gap: 6px; color: var(--db-muted); font-size: 11px; }
.execution-warning-select { width: 180px; max-width: 100%; }
.execution-warning-select :deep(.el-select__wrapper) { min-height: 32px; }
.execution-warning-select :deep(.el-select__selection) { min-width: 0; flex-wrap: nowrap; overflow: hidden; }
.execution-warning-select :deep(.el-select__selected-item) { min-width: 0; }
.separator-options :deep(.el-radio-button__inner) { min-width: 38px; padding-inline: 8px; }
.completion-cache-control { display: flex; min-width: 0; align-items: center; justify-content: flex-end; gap: 5px; }
.completion-cache-control > span { max-width: 178px; overflow: hidden; color: var(--db-muted); font-size: 11px; text-overflow: ellipsis; white-space: nowrap; }
.completion-cache-control :deep(.el-button) { margin-left: 0; padding-inline: 5px; }
</style>
