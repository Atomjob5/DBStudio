<template>
  <WorkspaceChooser v-if="!workspaceOpened" :workspaces="workspaceCatalog" :loading="workspaceLoading"
                    @open="openWorkspace" @create="createWorkspace" @rename="renameWorkspace"
                    @delete="deleteWorkspace" @refresh="refreshWorkspaces" />
  <el-container v-else class="app-shell fill" v-loading="app.loading">
    <el-header class="app-toolbar glass-surface" height="48px" aria-label="应用工具栏">
      <el-tooltip :content="activeConnectionTooltip" placement="bottom" :disabled="connectionCascaderOpen" :show-after="600">
        <div class="connection-pill-wrap" :class="{ connected: ['ready','active'].includes(editors.active?.connectionState ?? ''), suspended: editors.active?.connectionState === 'suspended', stale: editors.active?.connection?.stale || editors.active?.connection?.unavailable }">
          <ConnectionSpectrum :enabled="['ready', 'active'].includes(editors.active?.connectionState ?? '')
            && !editors.active?.connection?.stale && !editors.active?.connection?.unavailable" />
          <el-cascader :clear-icon="ClearIcon" ref="connectionCascader" class="connection-pill" :model-value="activeConnectionValue"
                       :options="connections.cascaderOptions" :props="connectionCascaderProps"
                       :show-all-levels="false" filterable clearable :disabled="!editors.active || activeDatabaseBusy || app.transportState !== 'ready'"
                       :placeholder="activeConnectionDisplay" aria-label="当前编辑标签的数据库链接"
                       @change="connectionSelectionChanged" @visible-change="connectionCascaderOpen = $event">
            <template #default="{ data }">
              <span>{{ data.menuLabel ?? data.label }}</span>
            </template>
          </el-cascader>
        </div>
      </el-tooltip>

      <div class="toolbar-cluster file-actions" aria-label="文件操作">
        <IconTooltip :content="actionTooltip('新建查询', 'file.newQuery')" placement="bottom">
          <el-button text :icon="NewQueryIcon" aria-label="新建查询" @click="newEditor()" />
        </IconTooltip>
        <IconTooltip :content="actionTooltip('打开 SQL', 'file.openSql')" placement="bottom">
          <el-button text :icon="OpenSqlIcon" aria-label="打开 SQL 文件" @click="openFile" />
        </IconTooltip>
        <el-dropdown trigger="click" @command="openRecent">
          <IconTooltip content="最近打开的 SQL 文件" placement="bottom">
            <el-button text :icon="ChevronDownIcon" aria-label="最近打开的 SQL 文件" />
          </IconTooltip>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item v-if="!settings.recentFiles.length" disabled>没有最近文件</el-dropdown-item>
              <el-dropdown-item v-for="path in settings.recentFiles" :key="path" :command="path">{{ path }}</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <IconTooltip :content="actionTooltip('保存', 'file.saveSql')" placement="bottom">
          <el-button text :icon="SaveSqlIcon" aria-label="保存 SQL" :disabled="!editors.active" @click="saveActive(false)" />
        </IconTooltip>
      </div>

      <div class="toolbar-cluster editor-actions" aria-label="SQL 编辑操作">
        <IconTooltip :content="actionTooltip('格式化 SQL', 'editor.format')" placement="bottom">
          <el-button text :icon="FormatSqlIcon" aria-label="格式化 SQL" :disabled="!canTransformSql"
                     @click="requestSqlTransform('format')" />
        </IconTooltip>
        <IconTooltip :content="actionTooltip('压缩 SQL', 'editor.compact')" placement="bottom">
          <el-button text :icon="CompactSqlIcon" aria-label="压缩 SQL" :disabled="!canTransformSql"
                     @click="requestSqlTransform('compact')" />
        </IconTooltip>
        <el-divider direction="vertical" />
        <IconTooltip :content="actionTooltip('转换大写', 'editor.uppercase')" placement="bottom">
          <el-button text :icon="SqlUppercaseIcon" aria-label="转换大写" :disabled="!canEditSelection"
                     @click="runEditorSelectionAction('uppercase')" />
        </IconTooltip>
        <IconTooltip :content="actionTooltip('转换小写', 'editor.lowercase')" placement="bottom">
          <el-button text :icon="SqlLowercaseIcon" aria-label="转换小写" :disabled="!canEditSelection"
                     @click="runEditorSelectionAction('lowercase')" />
        </IconTooltip>
        <IconTooltip :content="actionTooltip('转换为in语句', 'editor.toInClause')" placement="bottom">
          <el-button text :icon="SqlInIcon" aria-label="转换为in语句" :disabled="!canEditSelection"
                     @click="runEditorSelectionAction('toInClause')" />
        </IconTooltip>
        <el-divider direction="vertical" />
        <IconTooltip :content="actionTooltip('单行注释', 'editor.toggleLineComment')" placement="bottom">
          <el-button text :icon="LineCommentIcon" aria-label="单行注释" :disabled="!canEditSelection"
                     @click="runEditorSelectionAction('lineComment')" />
        </IconTooltip>
        <IconTooltip :content="actionTooltip('全部注释', 'editor.toggleBlockComment')" placement="bottom">
          <el-button text :icon="BlockCommentIcon" aria-label="全部注释" :disabled="!canEditSelection"
                     @click="runEditorSelectionAction('blockComment')" />
        </IconTooltip>
      </div>

      <el-tooltip v-if="activeExecutionRunning" :content="cancelExecutionTooltip" placement="bottom">
        <el-button class="execute-control cancel-execution-control"
                   :class="{ 'is-force-abort': isForceAbortPhase }"
                   :type="isForceAbortPhase ? 'danger' : 'warning'"
                   :icon="isForceAbortPhase ? DisconnectIcon : StopExecutionIcon"
                   :aria-label="isForceAbortPhase ? '强制断开' : '取消执行'"
                   :loading="activeCancellationPhase === 'cancelling' || activeCancellationPhase === 'aborting'"
                   :disabled="!canCancelExecution" @click="cancelActive">
          {{ cancelButtonLabel }}
        </el-button>
      </el-tooltip>
      <el-tooltip v-else :content="actionTooltip('执行当前语句', 'query.executeCurrent')" placement="bottom">
        <el-dropdown class="execute-control" split-button type="primary" :disabled="!canExecute"
                     @click="triggerEditorExecution('current')" @command="executeCommand">
          <el-icon class="execute-start-icon"><ExecuteSqlIcon /></el-icon><span>执行</span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="current"><span>执行当前语句</span><kbd v-if="settings.shortcuts['query.executeCurrent']">{{ displayShortcut(settings.shortcuts["query.executeCurrent"]) }}</kbd></el-dropdown-item>
              <el-dropdown-item command="current-new-tab"><span>在新结果集执行当前语句</span><kbd v-if="settings.shortcuts['query.executeCurrentNewTab']">{{ displayShortcut(settings.shortcuts["query.executeCurrentNewTab"]) }}</kbd></el-dropdown-item>
              <el-dropdown-item command="script"><span>执行整个脚本</span><kbd v-if="settings.shortcuts['query.executeAll']">{{ displayShortcut(settings.shortcuts["query.executeAll"]) }}</kbd></el-dropdown-item>
              <el-dropdown-item command="explain" divided :disabled="!canExplain"><span>查看执行计划</span><kbd v-if="settings.shortcuts['query.explain']">{{ displayShortcut(settings.shortcuts['query.explain']) }}</kbd></el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </el-tooltip>

      <Transition name="transaction-actions">
        <div v-if="hasActiveTransaction" class="transaction-actions-shell">
          <div class="query-actions" role="group" aria-label="事务操作">
            <IconTooltip :content="actionTooltip('提交事务', 'transaction.commit')" placement="bottom">
              <el-button type="success" :icon="CommitTransactionIcon" aria-label="提交事务"
                         :loading="editors.active?.transactionOperation === 'committing'"
                         :disabled="!canOperateTransaction" @click="commitActive" />
            </IconTooltip>
            <IconTooltip :content="actionTooltip('回滚事务', 'transaction.rollback')" placement="bottom">
              <el-button type="danger" :icon="RollbackTransactionIcon" aria-label="回滚事务"
                         :loading="editors.active?.transactionOperation === 'rolling-back'"
                         :disabled="!canOperateTransaction" @click="rollbackActive" />
            </IconTooltip>
          </div>
        </div>
      </Transition>

      <span class="toolbar-spacer" />
      <el-dropdown @command="dataCommand">
        <IconTooltip :content="upgradeNotice ? `更多操作 · 已更新至 v${upgradeNotice.version}` : '更多操作'" placement="bottom">
          <el-button ref="moreButton" text circle :icon="MoreIcon" aria-label="更多操作"
                     :class="{ 'has-upgrade-dot': Boolean(upgradeNotice) }" />
        </IconTooltip>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item command="import" :icon="ImportDataIcon" :disabled="!activeConnected || app.transportState !== 'ready'"><span>导入 CSV / TSV</span><kbd v-if="settings.shortcuts['data.import']">{{ displayShortcut(settings.shortcuts["data.import"]) }}</kbd></el-dropdown-item>
            <el-dropdown-item command="history" :icon="QueryHistoryIcon"><span>查询历史</span><kbd v-if="settings.shortcuts['history.open']">{{ displayShortcut(settings.shortcuts["history.open"]) }}</kbd></el-dropdown-item>
            <el-dropdown-item command="tasks" :icon="TaskManagerIcon"><span>任务管理器</span></el-dropdown-item>
            <el-dropdown-item divided command="settings" :icon="SettingsIcon"><span>设置</span><kbd v-if="settings.shortcuts['settings.open']">{{ displayShortcut(settings.shortcuts["settings.open"]) }}</kbd></el-dropdown-item>
            <el-dropdown-item v-if="upgradeNotice" command="whats-new" :icon="HelpIcon" class="whats-new-menu-item">
              <span>v{{ upgradeNotice.version }} 新增功能</span>
              <span class="whats-new-pill">新</span>
            </el-dropdown-item>
            <el-dropdown-item command="help" :icon="HelpIcon"><span>帮助</span></el-dropdown-item>
            <el-dropdown-item divided command="exit" :icon="ExitAppIcon"><span>退出 DBStudio</span><kbd v-if="settings.shortcuts['app.exit']">{{ displayShortcut(settings.shortcuts["app.exit"]) }}</kbd></el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
      <IconTooltip :content="actionTooltip(app.theme === 'dark' ? '切换亮色主题' : '切换深色主题', 'ui.toggleTheme')" placement="bottom">
        <el-button text circle :icon="app.theme === 'dark' ? SunIcon : MoonIcon" aria-label="切换界面主题"
                   @click="updateTheme(app.theme === 'dark' ? 'light' : 'dark')" />
      </IconTooltip>
    </el-header>

    <el-main class="workspace">
      <nav class="activity-bar" aria-label="工作区工具导航">
        <IconTooltip :content="actionTooltip('数据库对象', 'workspace.objects')" placement="right"><el-button text :icon="DatabaseObjectsIcon" aria-label="数据库对象"
          :class="{ active: activeTool === 'objects' && panelVisible }" :aria-pressed="activeTool === 'objects' && panelVisible" @click="selectTool('objects')" /></IconTooltip>
        <IconTooltip :content="actionTooltip('连接管理', 'workspace.connections')" placement="right"><el-button text :icon="ConnectionManagerIcon" aria-label="连接管理"
          :class="{ active: activeTool === 'connections' && panelVisible }" :aria-pressed="activeTool === 'connections' && panelVisible" @click="selectTool('connections')" /></IconTooltip>
        <IconTooltip content="文件管理" placement="right"><el-button text :icon="FolderIcon" aria-label="文件管理"
          :class="{ active: activeTool === 'files' && panelVisible }" :aria-pressed="activeTool === 'files' && panelVisible" @click="selectTool('files')" /></IconTooltip>
      </nav>
      <el-splitter class="workbench" lazy>
        <el-splitter-panel v-model:size="sidebarSize" :min="panelOpen ? 210 : 0" :max="420" collapsible>
          <ObjectExplorer v-if="panelOpen && activeTool === 'objects' && activeConnected && editors.active?.connection" ref="objectExplorer"
                          :editor-id="editors.active.id" :tree-cache-key="activeObjectTreeKey"
                          :connection-name="editors.active.connection.name" :completion-loading="activeCompletionLoading"
                          @open="openObject" @definition="openDefinition" @refresh="refreshCompletionFromObjectExplorer" />
          <el-empty v-else-if="panelOpen && activeTool === 'objects'" class="workspace-empty" description="当前编辑标签尚未选择数据库链接">
            <template #image><el-icon><DatabaseObjectsIcon /></el-icon></template>
            <el-button type="primary" round @click="openConnectionManager">打开连接管理</el-button>
          </el-empty>
          <FileManagerPanel v-if="filesPanelMounted" v-show="activeTool === 'files' && panelVisible" :key="fileStore.generation" :active="activeTool === 'files' && panelVisible" :rpc="rpc" :before-delete="fileEditors.beforeDelete" :before-directory-change="closeFileWorkspaceEditors"
                            @open="openManagedFile" @save-as="saveManagedFileAs" @deleted="fileEditors.deleted" @task="fileEditors.taskStarted" @refreshed="fileEditors.checkActive" />
          <ConnectionManagerPanel v-if="panelOpen && activeTool === 'connections'" :providers="connections.providers" :systems="connections.systems" :environments="connections.environments"
                                  :profiles="connections.profiles" @changed="refreshConnectionCatalog"
                                  @create-profile="openCreateProfile" @edit-profile="openEditProfile" />
        </el-splitter-panel>
        <el-splitter-panel :min="500">
          <div ref="resultContentPanel" class="result-content-panel">
            <el-splitter class="result-content-splitter" :class="{ 'is-diff-tab-active': Boolean(editors.active?.mcpDiff) }" layout="vertical" lazy>
              <el-splitter-panel class="editor-splitter-panel" v-model:size="editorHeight" :min="220">
                <section class="editor-area fill" :class="{ 'editor-file-drop-active': editorFileDrop.label.value }"
                  @dragenter.capture="editorFileDrop.dragOver" @dragover.capture="editorFileDrop.dragOver"
                  @dragleave="editorFileDrop.leave" @drop.capture="editorFileDrop.drop">
                  <div v-if="editorFileDrop.label.value" class="editor-file-drop-hint" role="status">{{ editorFileDrop.label.value }}</div>
                  <el-tabs v-if="editors.tabs.length" v-model="editors.activeId" closable class="editor-tabs"
                           @tab-remove="(name) => closeTab(String(name))">
                    <el-tab-pane v-for="tab in editors.tabs" :key="tab.id" :name="tab.id">
                      <template #label>
                        <el-dropdown trigger="contextmenu" :disabled="editorTabMenuBusy"
                                     :class="{
                            'editor-tab-dragging': editorDrag?.sourceId === tab.id,
                            'editor-tab-drop-before': editorDrag?.targetId === tab.id && editorDrag.position === 'before',
                            'editor-tab-drop-after': editorDrag?.targetId === tab.id && editorDrag.position === 'after'
                          }" draggable="true"
                                @dragstart="startEditorTabDrag($event, tab.id)"
                                @dragover="dragOverEditorTab($event, tab.id)"
                                @drop="dropEditorTab($event, tab.id)"
                                @dragend="endEditorTabDrag"
                                     @command="(command) => handleEditorTabCommand(String(command), tab.id)">
                          <span class="editor-tab-label" :title="tab.mcpDiff ? `${tab.mcpDiff.sourceTitle} · MCP 变更对比` : (tab.fileReference?.identity || tab.filePath)">
                            <svg v-if="tab.mcpDiff" class="editor-tab-diff-icon" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5" aria-hidden="true">
                              <rect x="2" y="2.5" width="5" height="11" rx="1" />
                              <rect x="9" y="2.5" width="5" height="11" rx="1" />
                              <path d="M10.5 6.5h2M11.5 5.5v2M3.5 9.5h2" />
                            </svg>
                            <i v-else-if="editorTabIndicator(tab)" class="dirty-dot"
                               :class="`editor-tab-status-${editorTabIndicator(tab)}`"
                               :aria-label="editorTabIndicatorLabel(tab)"
                               :title="editorTabIndicatorLabel(tab)" />
                            <span class="editor-tab-title">{{ tab.title }}</span>
                            <span v-if="!tab.mcpDiff && tab.fileMissing" class="file-tab-warning" title="源文件已删除，可另存为">已删除</span>
                            <span v-else-if="!tab.mcpDiff && tab.fileConflict" class="file-tab-warning" title="磁盘版本与编辑内容冲突">冲突</span>
                          </span>
                          <template #dropdown>
                            <el-dropdown-menu>
                              <el-dropdown-item command="close" :disabled="editorTabMenuBusy">关闭窗口</el-dropdown-item>
                              <el-dropdown-item command="close-others"
                                                :disabled="editorTabMenuBusy || editors.tabs.length <= 1">关闭其它窗口</el-dropdown-item>
                              <el-dropdown-item command="close-all" :disabled="editorTabMenuBusy">关闭所有窗口</el-dropdown-item>
                              <el-dropdown-item command="duplicate" divided :disabled="editorTabMenuBusy">复制窗口</el-dropdown-item>
                              <el-dropdown-item command="rename" :disabled="editorTabMenuBusy">重命名</el-dropdown-item>
                            </el-dropdown-menu>
                          </template>
                        </el-dropdown>
                      </template>
                    </el-tab-pane>
                  </el-tabs>
                  <div
                    v-if="editors.active && !editors.active.mcpDiff && editors.active.mcpDiffTabId"
                    class="mcp-source-banner"
                    data-testid="mcp-source-diff-banner"
                  >
                    <span class="mcp-source-banner-text">已由 MCP 更新（未执行）</span>
                    <div class="mcp-source-banner-actions">
                      <button
                        type="button"
                        class="mcp-source-banner-btn"
                        data-testid="mcp-source-open-diff"
                        @click="focusMcpDiffTab(editors.active.mcpDiffTabId)"
                      >
                        查看对比
                      </button>
                      <button
                        type="button"
                        class="mcp-source-banner-btn"
                        data-testid="mcp-source-revert"
                        @click="revertMcpDiff(editors.active.mcpDiffTabId)"
                      >
                        恢复原稿
                      </button>
                    </div>
                  </div>
                  <McpSqlDiffPane
                    v-if="editors.active?.mcpDiff"
                    :diff="editors.active.mcpDiff"
                    :theme="app.theme"
                    @goto-source="focusMcpDiffSource(editors.active.id)"
                    @revert="revertMcpDiff(editors.active.id)"
                    @accept="acceptMcpDiff(editors.active.id)"
                    @close="closeTab(editors.active.id)"
                    @update:modified-sql="updateMcpDiffModifiedSql(editors.active.id, $event)"
                  />
                  <MonacoEditor v-if="activeSqlTab" v-show="!editors.active?.mcpDiff" ref="monacoEditor" class="editor-widget" :model-key="activeSqlTab.id"
                                :initial-value="activeSqlTab.content" :theme="app.theme" :appearance="activeColorScheme"
                                :completion-key="activeCompletionKey" :provider-id="activeSqlTab.connection?.providerId || 'generic'"
                                :completion-revision="activeCompletionRevision"
                                :completion-metadata-ready="activeCompletionMetadataReady"
                                :completion-candidate-limit="settings.completionCandidateLimit"
                                :completion-precise-matching-enabled="settings.completionPreciseMatchingEnabled"
                                :completion-snippets="settings.completionSnippets"
                                :minimap-enabled="settings.minimapEnabled"
                                :word-wrap-enabled="settings.wordWrapEnabled"
                                :rainbow-brackets-enabled="settings.rainbowBracketsEnabled"
                                :diagnostics-enabled="settings.sqlDiagnosticsEnabled"
                                :dangerous-statement-warning-enabled="settings.dangerousStatementWarningEnabled"
                                :editor-id="activeSqlTab.id" :connection-display="activeConnectionDisplay"
                                :default-catalog="activeSqlTab.connection?.providerId === 'sqlite' ? 'main' : (activeSqlTab.connection?.settings.database || activeSqlTab.connection?.settings.catalog)"
                                :default-schema="activeSqlTab.connection?.settings.schema"
                                :object-inspector-opacity="settings.objectInspectorOpacity"
                                @dirty="markEditorDirty" @execute="executeFromEditor"
                                @selection-change="editorHasSelection = $event"
                                @update:object-inspector-opacity="settings.objectInspectorOpacity = $event"
                                @save-object-inspector-opacity="updateObjectInspectorOpacity" />
                  <el-empty v-if="!editors.active" class="workspace-empty" description="新建 SQL 标签开始查询">
                    <template #image><el-icon><FileIcon /></el-icon></template>
                    <el-button round @click="newEditor()">新建查询</el-button>
                  </el-empty>
                </section>
              </el-splitter-panel>
              <el-splitter-panel class="result-splitter-panel" :min="150" collapsible>
                <ResultPanel v-show="!editors.active?.mcpDiff" ref="resultPanel" v-model:active-result-index="activeResultIndex" :executions="activeExecutions"
                             :executing="editors.active?.busy === true"
                             :execution-started-at="editors.active?.executionStartedAt"
                             :execution-timeline-stage="editors.active?.executionTimelineStage"
                             :show-result-edit-actions="showResultEditActions"
                             :result-edit-unlocked="resultEditUnlocked"
                             :can-toggle-result-edit="canToggleResultEdit"
                             :result-edit-tooltip="resultEditTooltip"
                             :can-apply-result-changes="canPostResultChanges"
                             :apply-result-changes-tooltip="postResultChangesTooltip"
                             @export-result="exportResult" @close-result="closeTemporaryResult"
                             @result-tab-click="handleResultTabClick"
                             @select-summary-result="handleSummaryResultSelect"
                             @tabs-wheel="handleResultTabsWheel"
                             @toggle-result-edit="toggleResultEdit" @apply-result-changes="postActiveResultChanges"
                             @selected-column="selectedResultColumn = $event"
                             @selected-row-count="selectedResultRowCount = $event"
                             @selected-status-text="selectedResultStatusText = $event"
                             @update-compare-highlight-mode="updateCompareHighlightMode"
                             @update-compare-scope="updateCompareScope"
                             @update-compare-case-sensitive="updateCompareCaseSensitive"
                             @update-column-jump-panel-pinned="updateColumnJumpPanelPinned" />
              </el-splitter-panel>
            </el-splitter>
          </div>
        </el-splitter-panel>
      </el-splitter>
    </el-main>

    <AppStatusBar :execution-text="activeExecutionText" :busy="activeDatabaseBusy"
                  :plan-active="activeExecution?.displayType === 'execution-plan'"
                  :selected-row-count="selectedResultRowCount" :result-content-offset="resultContentOffset"
                  :selected-status-text="selectedResultStatusText"
                  :selected-column="selectedResultColumn"
                  :show-selected-column-remarks="settings.showSelectedColumnRemarks" :system-items="systemStatusItems"
                  :notification-unread-count="unreadNotificationCount"
                  :notification-unread-severity="highestUnreadNotificationSeverity"
                  :notification-drawer-open="notificationDrawerOpen"
                  :can-load-more="canLoadMore" :loading-mode="activeResultLoading?.mode"
                  :can-auto-refresh="canToggleAutoRefresh" :auto-refresh-enabled="autoRefreshEnabled"
                  :auto-refresh-interval-seconds="settings.autoRefreshIntervalSeconds"
                  :auto-refresh-tooltip="autoRefreshTooltip"
                  :next-page-tooltip="nextPageTooltip" :all-rows-tooltip="allRowsTooltip"
                  @toggle-auto-refresh="toggleAutoRefresh"
                  @update-auto-refresh-interval="updateAutoRefreshInterval"
                  @load-next="loadNextResultPage" @load-all="loadAllResultRows"
                  @toggle-notifications="notificationDrawerOpen = !notificationDrawerOpen" />
  </el-container>

  <ConnectionDialog v-model="connectionDialog" :providers="connections.providers" :systems="connections.systems"
                    :environments="connections.environments" :profile="editingProfile" :initial-environment-id="profileEnvironmentId"
                    @saved="profileSaved" />
  <HistoryDrawer v-model="historyDrawer" :load-query="openHistory"
                 :current-profile-id="editors.active?.connection?.id || ''"
                 :current-profile-name="editors.active?.connection?.name || ''" />
  <JdbcTaskManagerDrawer v-model="jdbcTaskManagerDrawer" />
  <SettingsDrawer v-model="settingsDrawer" :theme="app.themePreference" :resolved-theme="app.theme" :max-rows="settings.maxResultRows"
                  :auto-memory-reclaim-enabled="settings.autoMemoryReclaimEnabled" :memory-reclaim-threshold-rows="settings.memoryReclaimThresholdRows"
                  @update:auto-memory-reclaim-enabled="updateAutoMemoryReclaimEnabled" @update:memory-reclaim-threshold-rows="updateMemoryReclaimThresholdRows"
                  :stream-batch-rows="settings.streamBatchRows" :clob-max-characters="settings.clobMaxCharacters"
                  :senior-mode-font-size="settings.seniorModeFontSize"
                  :max-lob-bytes="settings.maxResultLobBytes"
                  :column-layout-scope="settings.columnLayoutScope"
                  :copy-header-on-double-click="settings.copyHeaderOnDoubleClick" :copy-separator="settings.copySeparator"
                  :jump-to-last-on-five-clicks="settings.jumpToLastOnFiveClicks"
                  :header-sorting-enabled="settings.headerSortingEnabled" :header-filtering-enabled="settings.headerFilteringEnabled"
                  :show-column-remarks-in-header="settings.showColumnRemarksInHeader"
                  :zebra-stripes-enabled="settings.zebraStripesEnabled"
                  :scroll-optimization-buffer-screens="settings.scrollOptimizationBufferScreens"
                  :show-selected-column-remarks="settings.showSelectedColumnRemarks"
                  :max-active-sessions="settings.maxActiveSessions" :auto-commit="settings.autoCommit"
                  :idle-timeout-minutes="settings.idleTimeoutMinutes"
                  :transaction-disconnect-rollback-minutes="settings.transactionDisconnectRollbackMinutes"
                  :completion-candidate-limit="settings.completionCandidateLimit"
                  :completion-precise-matching-enabled="settings.completionPreciseMatchingEnabled"
                  :minimap-enabled="settings.minimapEnabled" :word-wrap-enabled="settings.wordWrapEnabled"
                  :rainbow-brackets-enabled="settings.rainbowBracketsEnabled"
                  :sql-diagnostics-enabled="settings.sqlDiagnosticsEnabled"
                  :dangerous-statement-warning-enabled="settings.dangerousStatementWarningEnabled"
                  :continue-on-error="settings.continueOnError"
                  :execution-warning-minutes="settings.executionWarningMinutes"
                  :completion-cache-size="completionCacheSize" :completion-cache-environment-count="metadata.completionStats.environmentCount"
                  :completion-cache-loading-count="metadata.completionStats.loadingCount" :can-clear-completion-caches="metadata.canClearCompletions"
                  @update:theme="updateTheme" @update:max-rows="updateMaxRows" @update:max-lob-bytes="updateMaxLobBytes"
                  @update:stream-batch-rows="updateStreamBatchRows" @update:clob-max-characters="updateClobMaxCharacters"
                  @update:senior-mode-font-size="updateSeniorModeFontSize"
                  @update:column-layout-scope="updateColumnLayoutScope"
                  @update:copy-header-on-double-click="updateCopyHeaderOnDoubleClick"
                  @update:jump-to-last-on-five-clicks="updateJumpToLastOnFiveClicks"
                  @update:header-sorting-enabled="updateHeaderSortingEnabled"
                  @update:header-filtering-enabled="updateHeaderFilteringEnabled"
                  @update:show-column-remarks-in-header="updateShowColumnRemarksInHeader"
                  @update:zebra-stripes-enabled="updateZebraStripesEnabled"
                  @update:scroll-optimization-buffer-screens="updateScrollOptimizationBufferScreens"
                  @update:show-selected-column-remarks="updateShowSelectedColumnRemarks"
                  @update:copy-separator="updateCopySeparator" @update:max-active-sessions="updateMaxActiveSessions"
                  @update:auto-commit="updateAutoCommit"
                  @update:idle-timeout-minutes="updateIdleTimeoutMinutes"
                  @update:transaction-disconnect-rollback-minutes="updateTransactionDisconnectRollbackMinutes"
                  @update:completion-candidate-limit="updateCompletionCandidateLimit"
                  @update:completion-precise-matching-enabled="updateCompletionPreciseMatchingEnabled"
                  @update:minimap-enabled="updateMinimapEnabled"
                  @update:word-wrap-enabled="updateWordWrapEnabled"
                  @update:rainbow-brackets-enabled="updateRainbowBracketsEnabled"
                  @update:sql-diagnostics-enabled="updateSqlDiagnosticsEnabled"
                  @update:dangerous-statement-warning-enabled="updateDangerousStatementWarningEnabled"
                  @update:continue-on-error="updateContinueOnError"
                  @update:execution-warning-minutes="updateExecutionWarningMinutes"
                  @clear-completion-caches="clearCompletionCaches" @open-shortcuts="openShortcutSettings"
                  @open-appearance="appearanceDrawer = true"
                  @open-completion-snippets="openCompletionSnippetSettings"
                  @open-mcp="mcpDrawer = true" />
  <AppearanceColorSchemeDrawer v-model="appearanceDrawer" :schemes="settings.colorSchemes" :active-mode="app.theme"
                               :saving="appearanceSaving"
                               @save="saveColorSchemes" />
  <ShortcutSettingsDrawer v-model="shortcutDrawer" :bindings="settings.shortcuts" :saving="shortcutSaving"
                          @update-binding="updateShortcutBinding" @reset-defaults="resetShortcutBindings"
                          @recording="settings.shortcutRecordingActive = $event" />
  <SqlSnippetSettingsDrawer v-model="completionSnippetDrawer" :snippets="settings.completionSnippets"
                            :saving="completionSnippetSaving" @update-snippets="updateCompletionSnippets" />
  <McpSettingsDrawer v-model="mcpDrawer" :systems="connections.systems" :environments="connections.environments"
                     :profiles="connections.profiles" :providers="connections.providers" />
  <CompletionSchemaDialog v-model="completionSchemaDialog" :namespaces="completionSchemaNamespaces"
                          :initial-selected-keys="completionSchemaInitialKeys" :refresh="completionSchemaRefresh"
                          @confirm="completeSchemaSelection" @cancel="cancelSchemaSelection" />
  <CsvImportDialog v-model="csvDialog" :editor-id="editors.active?.id" />
  <HelpDialog v-if="helpMounted" v-model="helpVisible" :initial-version="helpInitialVersion"
              @closed="handleHelpDialogClosed" />
  <AppNotificationStack />
  <NotificationCenterDrawer v-model="notificationDrawerOpen" />
  <FileEditorDialogs ref="fileEditorDialogs" :roots="fileStore.roots" />
</template>

<script setup lang="ts">
import {
  BlockCommentIcon, ChevronDownIcon, ClearIcon, CloseIcon, CommitTransactionIcon, CompactSqlIcon,
  DisconnectIcon, FileIcon, FolderIcon, ConnectionManagerIcon, DatabaseObjectsIcon, ExecuteSqlIcon, ExitAppIcon, FormatSqlIcon, HelpCircleIcon as HelpIcon, ImportDataIcon,
  LineCommentIcon, MoonIcon, MoreIcon, NewQueryIcon, OpenSqlIcon, QueryHistoryIcon,
  RollbackTransactionIcon, SaveSqlIcon, SettingsIcon, SqlInIcon, SqlLowercaseIcon, SqlUppercaseIcon,
  StopExecutionIcon, SunIcon, TaskManagerIcon
} from "./icons";
import { computed, defineAsyncComponent, h, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { ElButton, ElMessageBox } from "element-plus";
import ConnectionSpectrum from "./components/ConnectionSpectrum.vue";
import type { CascaderProps } from "element-plus";
import { rpc } from "./bridge/rpc";
import ConnectionDialog from "./components/ConnectionDialog.vue";
import FileManagerPanel from "./components/FileManagerPanel.vue";
import FileEditorDialogs from "./components/FileEditorDialogs.vue";
import { useEditorFileDrop } from "./files/useEditorFileDrop";
import { useFileEditors } from "./files/useFileEditors";
import { parseFileReference, type FileEntry } from "./files/workspaceFiles";
import { useFileStore } from "./stores/files";
import ConnectionManagerPanel from "./components/ConnectionManagerPanel.vue";
import CompletionSchemaDialog from "./components/CompletionSchemaDialog.vue";
import CsvImportDialog from "./components/CsvImportDialog.vue";
import AppearanceColorSchemeDrawer from "./components/AppearanceColorSchemeDrawer.vue";
import HistoryDrawer from "./components/HistoryDrawer.vue";
import IconTooltip from "./components/IconTooltip.vue";
import JdbcTaskManagerDrawer from "./components/JdbcTaskManagerDrawer.vue";
import McpSqlDiffPane from "./components/McpSqlDiffPane.vue";
import MonacoEditor from "./components/MonacoEditor.vue";
import ObjectExplorer from "./components/ObjectExplorer.vue";
import ResultPanel from "./components/ResultPanel.vue";
import SettingsDrawer from "./components/SettingsDrawer.vue";
import ShortcutSettingsDrawer from "./components/ShortcutSettingsDrawer.vue";
import SqlSnippetSettingsDrawer from "./components/SqlSnippetSettingsDrawer.vue";
import McpSettingsDrawer from "./components/McpSettingsDrawer.vue";
import AppNotificationStack from "./components/AppNotificationStack.vue";
import AppStatusBar from "./components/AppStatusBar.vue";
import NotificationCenterDrawer from "./components/NotificationCenterDrawer.vue";
import WorkspaceChooser from "./components/WorkspaceChooser.vue";
import { useAppStore } from "./stores/app";
import { useConnectionStore } from "./stores/connection";
import { useEditorStore } from "./stores/editor";
import { useExecutionAttentionStore, type ExecutionAttentionOutcome } from "./stores/executionAttention";
import { formatCompletionBytes, useMetadataStore } from "./stores/metadata";
import { useQueryStore } from "./stores/query";
import { useResultEditStore, type ResultEditSession } from "./stores/resultEdits";
import { useSettingsStore } from "./stores/settings";
import {
  formatExportBadge,
  formatExportBytes,
  formatExportDuration,
  formatExportRows,
  useExportTasksStore,
  type ExportTaskItem
} from "./stores/exportTasks";
import { useStatusBarStore } from "./stores/statusBar";
import type {
  ResultExportTaskCancelledEvent,
  ResultExportTaskCompletedEvent,
  ResultExportTaskFailedEvent,
  ResultExportTaskProgressEvent,
  ResultExportTaskStartResponse
} from "./types";
import type { ColumnLayoutScope } from "./columnLayout";
import type { CopySeparator } from "./resultCopy";
import type { ResultCompareHighlightMode, ResultCompareScope } from "./resultCompare";
import { applyColorSchemeCss, cloneColorSchemes, serializeColorSchemeSettings, type ColorSchemeSettings } from "./appearance";
import { applyDocumentTheme } from "./theme";
import { openRecentSql, openSqlFile, recentSqlFiles, saveSqlFile } from "./files/browserFiles";
import { completionClient } from "./completion/client";
import { initialCompletionNamespaceKeys } from "./completion/schemaSelection";
import { serializeSqlCompletionSnippets } from "./completion/snippets";
import { createExecutionNotificationScheduler } from "./executionNotifications";
import { QueryEventBatcher } from "./resultEventBatcher";
import { normalizeExecutionWarningMinutes, serializeExecutionWarningMinutes } from "./executionWarningSettings";
import { extractCurrentSqlStatement } from "./mcp";
import { markVersionSeen, resolveUpgradeNotice, type UpgradeNotice } from "./versionNotice";
import {
  dismissNotificationToast,
  highestUnreadNotificationSeverity,
  notify,
  setNotificationDrawerOpen,
  unreadNotificationCount
} from "./notifications";
import {
  DEFAULT_SHORTCUT_BINDINGS,
  actionForShortcut,
  displayShortcut,
  isDangerousLegacyShortcut,
  serializeShortcutBindings,
  shortcutFromKeyboardEvent,
  shortcutTooltip,
  type ShortcutActionId,
  type ShortcutBinding,
  type ShortcutBindings,
} from "./shortcuts";
import type { BootstrapResponse, CompletionCache, CompletionNamespaceDescriptor, CompletionNamespacesResponse, CompletionProgress, ConnectionCatalog, EditorConnectionBinding, EditorConnectionState, EditorTab, ExecutionTimelineStage, HistoryEntry, MetadataNode, QueryExecutionSource, QueryResult, RecoveredEditor, ResultExportRequest, SavedProfile, SelectedResultColumn, SqlCompletionSnippet, SqlEditorSelectionAction, SqlTransformApplyResult, SqlTransformTarget, StatusBarSystemItem, ThemePreference, TransportState, WorkspaceOpenResponse, WorkspaceSummary } from "./types";

const app = useAppStore(); const connections = useConnectionStore(); const metadata = useMetadataStore();
const editors = useEditorStore(); const executionAttention = useExecutionAttentionStore();
const queries = useQueryStore(); const settings = useSettingsStore();
const resultEdits = useResultEditStore();
async function flushResultTokenCleanup(): Promise<void> {
  await Promise.all(resultEdits.drainCleanup().map(item => rpc.deleteResultLargeValueDraft(
    item.editorId, item.executionId, item.resultIndex, item.columnIndex, item.token).catch(() => undefined)));
}
watch(() => resultEdits.cleanupQueue.length, () => { void flushResultTokenCleanup(); });
const statusBar = useStatusBarStore();
const exportTasks = useExportTasksStore();
const connectionDialog = ref(false); const historyDrawer = ref(false); const jdbcTaskManagerDrawer = ref(false);
const settingsDrawer = ref(false);
const appearanceDrawer = ref(false); const appearanceSaving = ref(false);
const HelpDialog = defineAsyncComponent(() => import("./components/HelpDialog.vue"));
const helpMounted = ref(false);
const helpVisible = ref(false);
const helpInitialVersion = ref("");
const moreButton = ref<{ $el: HTMLButtonElement }>();
const shortcutDrawer = ref(false); const shortcutSaving = ref(false); const csvDialog = ref(false);
const completionSnippetDrawer = ref(false); const completionSnippetSaving = ref(false);
const mcpDrawer = ref(false);
const editorTabMenuBusy = ref(false);
const leftWidth = ref<string | number>(248); const lastLeftWidth = ref(248); const editorHeight = ref("62%");
const activeTool = ref<"objects" | "connections" | "files">("connections"); const panelOpen = ref(true);
const filesPanelMounted = ref(false);
watch(activeTool, tool => { if (tool === 'files') filesPanelMounted.value = true; });
const sidebarSize = computed({
  get: () => panelOpen.value ? leftWidth.value : 0,
  set: (value: string | number) => { if (panelOpen.value) leftWidth.value = value; },
});
const editingProfile = ref<SavedProfile>(); const profileEnvironmentId = ref("");
const connectionCascader = ref();
const connectionCascaderOpen = ref(false);
const objectExplorer = ref<InstanceType<typeof ObjectExplorer>>();
const monacoEditor = ref<{
  getValue(key?: string): string | undefined;
  setValue(value: string, key?: string): void;
  replaceValueUndoable(value: string, key?: string): boolean;
  triggerExecute(scope: "current" | "script" | "current-new-tab" | "explain"): void;
  triggerCompletion(): void;
  runSelectionAction(action: SqlEditorSelectionAction): boolean;
  captureSqlTransformTarget(key?: string): SqlTransformTarget | undefined;
  applySqlTransform(target: SqlTransformTarget, replacement: string): SqlTransformApplyResult;
  captureEditorContext(key?: string): { fullSql: string; selectedSql: string; cursorOffset: number } | undefined;
  registerExecutionSources(executionId: string, sources: QueryExecutionSource[], key?: string): void;
  releaseExecutionSources(executionId: string): void;
  releaseEditorSources(key?: string): void;
  releaseModel(key: string): void;
  highlightExecutionSource(executionId: string, sql: string, startOffset?: number, endOffset?: number,
                            options?: { reveal?: boolean }): "highlighted" | "stale" | "missing";
  clearResultHighlight(): void;
}>();
const editorHasSelection = ref(false);
const activeSqlTab = computed(() => {
  const current = editors.active;
  if (!current) return undefined;
  if (!current.mcpDiff) return current;
  return editors.tabs.find((item) => item.id === current.mcpDiff?.sourceEditorId && !item.mcpDiff)
    ?? editors.tabs.find((item) => !item.mcpDiff);
});
const activeColorScheme = computed(() => settings.colorSchemes[app.theme]);
const editorDrag = ref<{ sourceId: string; targetId?: string; position: "before" | "after" }>();
const resultPanel = ref<{
  restoreLayout(): void;
  toggleSingleRecordView(): void;
  toggleRecordComparison(): void;
  copyCurrentSelection(): Promise<void>;
}>();
const resultContentPanel = ref<HTMLElement>();
const resultContentOffset = ref(0);
const recentHandles = new Map<string, FileSystemFileHandle>();
const workspaceOpened = ref(false);
const workspaceCatalog = ref<WorkspaceSummary[]>([]);
const workspaceLoading = ref(false);
const currentWorkspace = ref<WorkspaceSummary>();
const upgradeNotice = ref<UpgradeNotice>();
const upgradeDismissedInSession = new Set<string>();
const notificationDrawerOpen = ref(false);
const completionSchemaDialog = ref(false);
const completionSchemaNamespaces = ref<CompletionNamespaceDescriptor[]>([]);
const completionSchemaInitialKeys = ref<string[]>([]);
const completionSchemaRefresh = ref(false);
const resultExecutionDecisionPending = ref(false);
interface SchemaSelectionRequest {
  namespaces: CompletionNamespaceDescriptor[];
  initialKeys: string[];
  refresh: boolean;
  resolve: (value: CompletionNamespaceDescriptor[] | undefined) => void;
}
const schemaSelectionQueue: SchemaSelectionRequest[] = [];
let activeSchemaSelection: SchemaSelectionRequest | undefined;
const completionLoads = new Map<string, Promise<void>>();
const draftSaveTimers = new Map<string, number>();
const draftSaveQueues = new Map<string, Promise<boolean>>();
const draftPendingEditors = new Set<string>();
const draftGenerations = new Map<string, number>();
let draftWorkspaceEpoch = 0;
const EXECUTION_TIMELINE_STAGE_DURATION_MS = 400;
const executionTimelineStageTimers = new Map<string, number>();
interface ExecutionTimelineSession {
  attemptId: number;
  executionId?: string;
  resultMetaReceived?: boolean;
  stageEnteredAt: number;
  pendingStages: Array<"planning" | "preparing-result">;
}
const executionTimelineSessions = new Map<string, ExecutionTimelineSession>();
let nextExecutionTimelineAttemptId = 0;
const activeExecutions = computed(() => editors.activeId ? queries.executionList(editors.activeId) : []);
const activeResultIndex = computed<string | number>({
  get: () => queries.activeResultKeys[editors.activeId] ?? 0,
  set: value => { if (editors.activeId) queries.activeResultKeys[editors.activeId] = value; }
});
const canExplain = computed(() => canExecute.value && Boolean(connections.providers.find(
  provider => provider.id === editors.active?.connection?.providerId)?.capabilities.includes("EXPLAIN_PLAN")));
const activeExecution = computed(() => {
  const key = String(activeResultIndex.value);
  return activeExecutions.value.find((execution) => execution.executionId === key
    || key.startsWith(`${execution.executionId}:`))
    ?? queries.executions[editors.activeId ?? ""];
});
const activeResult = computed(() => {
  const execution = activeExecution.value;
  if (!execution) return undefined;
  const key = String(activeResultIndex.value);
  if (key === `${execution.executionId}:summary`) return undefined;
  if (key === execution.executionId) return execution.results[0];
  if (key.startsWith(`${execution.executionId}:`)) {
    const rawIndex = Number(key.slice(execution.executionId.length + 1));
    if (Number.isInteger(rawIndex)) {
      const direct = execution.results[rawIndex];
      if (direct?.resultIndex === rawIndex) return direct;
      return execution.results.find((result) => result.resultIndex === rawIndex);
    }
  }
  if (activeExecutions.value.length === 1 && typeof activeResultIndex.value === "number") {
    const direct = execution.results[activeResultIndex.value];
    if (direct?.resultIndex === activeResultIndex.value) return direct;
    return execution.results.find((result) => result.resultIndex === activeResultIndex.value);
  }
  return execution.results[0];
});

type EditorTabIndicator = "dirty" | "running" | ExecutionAttentionOutcome;

const executionTimelineRank: Record<ExecutionTimelineStage, number> = {
  thinking: 0, planning: 1, "preparing-result": 2, success: 3
};

function clearExecutionTimelineStageTimer(editorId: string): void {
  const timer = executionTimelineStageTimers.get(editorId);
  if (timer !== undefined) window.clearTimeout(timer);
  executionTimelineStageTimers.delete(editorId);
}

function beginExecutionTimeline(editorId: string): ExecutionTimelineSession {
  clearExecutionTimelineStageTimer(editorId);
  const session = {
    attemptId: ++nextExecutionTimelineAttemptId,
    stageEnteredAt: Date.now(),
    pendingStages: [] as Array<"planning" | "preparing-result">
  };
  executionTimelineSessions.set(editorId, session);
  return session;
}

function clearExecutionTimelineSession(editorId: string, attemptId?: number): void {
  const session = executionTimelineSessions.get(editorId);
  if (session && attemptId !== undefined && session.attemptId !== attemptId) return;
  executionTimelineSessions.delete(editorId);
  clearExecutionTimelineStageTimer(editorId);
}

function bindExecutionTimelineExecution(editorId: string, attemptId: number, executionId: string): boolean {
  const session = executionTimelineSessions.get(editorId);
  if (!session || session.attemptId !== attemptId) return false;
  if (session.executionId && session.executionId !== executionId) {
    return false;
  }
  session.executionId = executionId;
  return true;
}

function matchExecutionTimelineEvent(editorId: string, executionId?: string): boolean {
  if (!executionId) return true;
  const session = executionTimelineSessions.get(editorId);
  return !session?.executionId || session.executionId === executionId;
}

function restoreExecutionTimelineSession(editorId: string, executionId?: string): void {
  const previous = executionTimelineSessions.get(editorId);
  if (previous?.executionId && executionId && previous.executionId !== executionId) {
    clearExecutionTimelineStageTimer(editorId);
    executionTimelineSessions.set(editorId, {
      attemptId: ++nextExecutionTimelineAttemptId,
      executionId,
      stageEnteredAt: Date.now(),
      pendingStages: []
    });
    editors.patch(editorId, { executionTimelineStage: "preparing-result" });
    return;
  }
  const session = previous ?? {
    attemptId: ++nextExecutionTimelineAttemptId,
    stageEnteredAt: Date.now(),
    pendingStages: []
  };
  if (executionId) session.executionId = executionId;
  executionTimelineSessions.set(editorId, session);
}

function executionTimelineUsesPacing(): boolean {
  return typeof window.matchMedia !== "function"
    || !window.matchMedia("(prefers-reduced-motion: reduce)").matches;
}

function advanceExecutionTimeline(editorId: string, stage: ExecutionTimelineStage, executionId?: string): boolean {
  const tab = editors.tabs.find((item) => item.id === editorId);
  if (!tab || (executionId && tab.activeExecutionId && tab.activeExecutionId !== executionId)
      || !matchExecutionTimelineEvent(editorId, executionId)) return false;
  const current = tab.executionTimelineStage;
  if (current && executionTimelineRank[stage] <= executionTimelineRank[current]) return false;
  editors.patch(editorId, { executionTimelineStage: stage });
  return true;
}

function advanceExecutionTimelineQueue(editorId: string, attemptId: number, executionId: string): void {
  const session = executionTimelineSessions.get(editorId);
  const tab = editors.tabs.find((item) => item.id === editorId);
  if (!session || session.attemptId !== attemptId || session.resultMetaReceived
      || !tab || (tab.activeExecutionId && tab.activeExecutionId !== executionId)) {
    clearExecutionTimelineStageTimer(editorId);
    return;
  }
  if (session.executionId && session.executionId !== executionId) return;
  const nextStage = session.pendingStages[0];
  if (!nextStage) {
    clearExecutionTimelineStageTimer(editorId);
    return;
  }
  const current = tab.executionTimelineStage;
  if (current && executionTimelineRank[nextStage] <= executionTimelineRank[current]) {
    session.pendingStages.shift();
    advanceExecutionTimelineQueue(editorId, attemptId, executionId);
    return;
  }

  const elapsed = Math.max(0, Date.now() - session.stageEnteredAt);
  const requiredDuration = executionTimelineUsesPacing() ? EXECUTION_TIMELINE_STAGE_DURATION_MS : 0;
  const remaining = Math.max(0, requiredDuration - elapsed);
  if (remaining > 0) {
    clearExecutionTimelineStageTimer(editorId);
    let timer: number;
    timer = window.setTimeout(() => {
      if (executionTimelineStageTimers.get(editorId) === timer) executionTimelineStageTimers.delete(editorId);
      advanceExecutionTimelineQueue(editorId, attemptId, executionId);
    }, remaining);
    executionTimelineStageTimers.set(editorId, timer);
    return;
  }

  clearExecutionTimelineStageTimer(editorId);
  session.pendingStages.shift();
  editors.patch(editorId, { executionTimelineStage: nextStage });
  session.stageEnteredAt = Date.now();
  if (requiredDuration === 0) {
    void nextTick().then(() => advanceExecutionTimelineQueue(editorId, attemptId, executionId));
    return;
  }
  advanceExecutionTimelineQueue(editorId, attemptId, executionId);
}

function queueExecutionTimelineStages(editorId: string, executionId: string, attemptId: number): void {
  const session = executionTimelineSessions.get(editorId);
  if (!session || session.attemptId !== attemptId || session.resultMetaReceived
      || (session.executionId && session.executionId !== executionId)) return;
  session.executionId = executionId;
  for (const stage of ["planning", "preparing-result"] as const) {
    if (!session.pendingStages.includes(stage)) session.pendingStages.push(stage);
  }
  advanceExecutionTimelineQueue(editorId, attemptId, executionId);
}

function executionRequestFailureKey(editorId: string): string {
  return `request:${editorId}`;
}

function editorTabIndicator(tab: EditorTab): EditorTabIndicator | undefined {
  if (tab.busy || tab.executionPhase !== "idle") return "running";
  const outcome = executionAttention.outcome(tab.id);
  if (outcome) return outcome;
  return tab.dirty ? "dirty" : undefined;
}

function editorTabIndicatorLabel(tab: EditorTab): string {
  switch (editorTabIndicator(tab)) {
    case "running": return "SQL 正在执行";
    case "success": return "SQL 执行成功，待查看";
    case "error": return "SQL 执行失败，待查看";
    case "dirty": return "未保存";
    default: return "";
  }
}

function syncResultHighlight(mode: "passive" | "explicit" = "passive"): void {
  const editorId = editors.activeId;
  const execution = activeExecution.value;
  const result = activeResult.value;
  if (!editorId || !execution || execution.editorId !== editorId || !result) {
    monacoEditor.value?.clearResultHighlight?.();
    return;
  }
  const reveal = mode === "explicit";
  const outcome = monacoEditor.value?.highlightExecutionSource?.(execution.executionId, result.sql,
    result.sourceStartOffset, result.sourceEndOffset, { reveal });
  if (outcome === "highlighted" || mode !== "explicit") return;
  const sourceWasProvided = result.sourceStartOffset !== undefined && result.sourceEndOffset !== undefined;
  if (outcome !== "stale" && !(outcome === "missing" && sourceWasProvided)) return;
  notify.toastWarning("执行后 SQL 已修改，无法定位原语句");
}

function handleResultTabClick(tabKey: string | number): void {
  activeResultIndex.value = tabKey;
  void nextTick().then(() => syncResultHighlight("explicit"));
}

function handleSummaryResultSelect(payload: { executionId: string; result: QueryResult }): void {
  const editorId = editors.activeId;
  const execution = queries.execution(editorId, payload.executionId);
  if (!editorId || !execution || execution.editorId !== editorId) return;
  const { result } = payload;
  const outcome = monacoEditor.value?.highlightExecutionSource?.(execution.executionId, result.sql,
    result.sourceStartOffset, result.sourceEndOffset, { reveal: true });
  if (outcome === "highlighted") return;
  const sourceWasProvided = result.sourceStartOffset !== undefined && result.sourceEndOffset !== undefined;
  if (outcome !== "stale" && !(outcome === "missing" && sourceWasProvided)) return;
  notify.toastWarning("执行后 SQL 已修改，无法定位原语句");
}

function openExecutionResult(editorId: string, executionId: string): void {
  if (!editors.tabs.some((tab) => tab.id === editorId)) return;
  editors.activeId = editorId;
  void nextTick().then(() => {
    if (!editors.tabs.some((tab) => tab.id === editorId)
        || !queries.execution(editorId, executionId)) return;
    activeResultIndex.value = executionId;
    return nextTick().then(() => syncResultHighlight("explicit"));
  });
}
type CancellationPhase = EditorTab["executionPhase"];
type ActiveCancellationPhase = Exclude<CancellationPhase, "idle">;

interface QueryCancelResponse {
  cancelled?: boolean;
  aborted?: boolean;
  alreadyCompleted?: boolean;
  requiresForceAbort?: boolean;
  transactionDirty?: boolean;
  message?: string;
  reason?: string;
}

function isCancellationOrAbortPhase(phase?: CancellationPhase): boolean {
  return phase === "cancelling" || phase === "force-abort-required" || phase === "aborting";
}

interface ResultLoadingState {
  editorId: string;
  resultIndex: number;
  resultExecutionId: string;
  mode: "next" | "all";
  executionId: string;
  phase: ActiveCancellationPhase;
  cancelRequested: boolean;
}
const seenPageBatches = new Map<string, Set<number>>();
const pendingLoadAll = new Map<string, { resolve: () => void; reject: (error: unknown) => void }>();
const resultReloadRequired = new Set<string>();
const resolvedRemarkKeys = new Set<string>();
const MAX_ENRICH_QUERIES_PER_EXECUTION = 50;
const LARGE_BATCH_RESULT_THRESHOLD = 50;
const queryEventBatcher = new QueryEventBatcher({
  applyBatch: (editorId, executionId, operations) => {
    queries.applyExecutionBatch(editorId, executionId, operations);
  }
});
interface AutoRefreshState {
  editorId: string;
  executionId: string;
  resultIndex: number;
  sql: string;
  sourceStartOffset: number;
  refreshing: boolean;
  epoch: number;
}
const resultLoading = ref<ResultLoadingState>();
const autoRefreshState = ref<AutoRefreshState>();
let autoRefreshTimer: number | undefined;
let autoRefreshEpoch = 0;
const selectedResultColumn = ref<SelectedResultColumn>();
const selectedResultRowCount = ref(0);
const selectedResultStatusText = ref("");

function pendingResultKey(editorId: string, operationId: string, resultIndex?: number): string {
  return `${editorId}:${operationId}:${resultIndex === undefined ? "*" : resultIndex}`;
}

function resultReloadKey(editorId: string, resultExecutionId: string, resultIndex: number): string {
  return `${editorId}:${resultExecutionId}:${resultIndex}`;
}

function activeResultReloadKey(): string | undefined {
  const tab = editors.active;
  const execution = activeExecution.value;
  const result = activeResult.value;
  return tab && execution && result ? resultReloadKey(tab.id, execution.executionId, result.resultIndex) : undefined;
}

function clearResolvedRemarks(editorId?: string, executionId?: string): void {
  if (editorId === undefined) { resolvedRemarkKeys.clear(); return; }
  const prefix = executionId ? `${editorId}:${executionId}:` : `${editorId}:`;
  for (const key of [...resolvedRemarkKeys]) {
    if (key.startsWith(prefix)) resolvedRemarkKeys.delete(key);
  }
}

function enqueueResultRows(editorId: string, resultIndex: number, rows: Array<Array<string | null>>,
                           rowIds: string[] | undefined, _operationId: string,
                           resultExecutionId: string, offset?: number, publishImmediately = false): void {
  if (!rows.length) return;
  const resolvedExecutionId = resultExecutionId || queries.executions[editorId]?.executionId;
  const execution = queries.execution(editorId, resolvedExecutionId);
  const direct = execution?.results[resultIndex];
  const result = direct?.resultIndex === resultIndex
    ? direct : execution?.results.find((item) => item.resultIndex === resultIndex);
  const hasPending = queryEventBatcher.hasPending(editorId, resolvedExecutionId);
  // Publish the first visible batch immediately so the result panel can render
  // while later batches are coalesced into one frame.
  const immediate = !hasPending && Boolean(result)
    && (publishImmediately || (offset === undefined && (result?.rows.length ?? 0) === 0));
  const throttled = (execution?.results.length ?? 0) >= LARGE_BATCH_RESULT_THRESHOLD
    || (execution?.statementCount ?? 0) >= LARGE_BATCH_RESULT_THRESHOLD;
  queryEventBatcher.enqueue(editorId, resolvedExecutionId, {
    kind: "rows", resultIndex, rows, rowIds
  }, { immediate, throttled });
}

function flushPendingResultBatches(editorId?: string, executionId?: string): void {
  queryEventBatcher.flush(editorId, executionId);
}

function clearPendingResultBatches(editorId?: string, operationId?: string, resultIndex?: number): void {
  queryEventBatcher.clear(editorId, operationId || undefined);
  for (const key of [...seenPageBatches.keys()]) {
    const matchesEditor = editorId === undefined || key.startsWith(`${editorId}:`);
    const matchesOperation = operationId === undefined || key.includes(`:${operationId}:`);
    const matchesResult = resultIndex === undefined || key.endsWith(`:${resultIndex}`);
    if (matchesEditor && matchesOperation && matchesResult) seenPageBatches.delete(key);
  }
}

function rejectPendingLoadAll(editorId: string, executionId?: string, error?: Error): void {
  for (const [id, pending] of [...pendingLoadAll]) {
    if (!executionId || id === executionId) {
      pendingLoadAll.delete(id);
      pending.reject(error ?? new Error("结果加载已结束"));
    }
  }
  clearPendingResultBatches(editorId, executionId);
}
const activeResultLoading = computed(() => {
  const loading = resultLoading.value;
  return loading && loading.editorId === editors.activeId ? loading : undefined;
});
const canLoadMore = computed(() => Boolean(activeResult.value?.columns.length && activeResult.value.complete
  && activeResult.value.truncated && !activeExecution.value?.busy && !activeExecution.value?.historical
  && !resultLoading.value && !resultReloadRequired.has(activeResultReloadKey() ?? "")
  && app.transportState === "ready"
  && !(editors.active && (resultEdits.hasChanges(editors.active.id)
    || editors.active.resultChangesDirty))));
const nextPageTooltip = computed(() => actionTooltip(resultLoadTooltip("next"), "result.loadNext"));
const allRowsTooltip = computed(() => actionTooltip(resultLoadTooltip("all"), "result.loadAll"));
const activeConnected = computed(() => Boolean(editors.active?.connection && editors.active.connectionState !== "unbound"));
const autoRefreshEnabled = computed(() => Boolean(autoRefreshState.value));
const canStartAutoRefresh = computed(() => Boolean(activeResult.value?.columns.length && activeResult.value.complete
  && !activeResult.value.errorMessage && !activeExecution.value?.failed
  && !activeExecution.value?.busy && !activeExecution.value?.historical && !resultLoading.value
  && app.transportState === "ready" && activeConnected.value
  && editors.active?.connectionState !== "credentials-required"
  && editors.active?.connectionState !== "unavailable"
  && !(editors.active && (resultEdits.hasChanges(editors.active.id) || editors.active.resultChangesDirty))));
const canToggleAutoRefresh = computed(() => autoRefreshEnabled.value || canStartAutoRefresh.value);
const autoRefreshTooltip = computed(() => {
  const seconds = settings.autoRefreshIntervalSeconds;
  if (autoRefreshEnabled.value) return `定时刷新已开启 · 每 ${seconds} 秒；左键关闭，右键设置周期`;
  if (!activeResult.value?.columns.length) return `当前没有可定时刷新的查询结果；右键设置周期（${seconds} 秒）`;
  if (activeExecution.value?.historical) return `断线前结果不能定时刷新；右键设置周期（${seconds} 秒）`;
  if (editors.active && (resultEdits.hasChanges(editors.active.id) || editors.active.resultChangesDirty)) {
    return `请先应用或撤销结果修改；右键设置周期（${seconds} 秒）`;
  }
  if (app.transportState !== "ready" || !activeConnected.value
      || editors.active?.connectionState === "credentials-required"
      || editors.active?.connectionState === "unavailable") {
    return `数据库连接可用后才能定时刷新；右键设置周期（${seconds} 秒）`;
  }
  if (activeDatabaseBusy.value) return `数据库正忙；右键设置周期（${seconds} 秒）`;
  return `定时刷新已关闭 · 每 ${seconds} 秒；左键开启，右键设置周期`;
});
const activeCompletionContext = computed(() => connections.completionContext(editors.active?.connection));
const activeCompletionKey = computed(() => activeCompletionContext.value?.key ?? "unbound");
const activeCompletionRevision = computed(() => {
  const cache = metadata.completionFor(activeCompletionKey.value);
  const coverage = cache?.summary?.coverage;
  return [cache?.state ?? "empty", cache?.generatedAt ?? "", cache?.summary?.objectCount ?? 0,
    cache?.summary?.columnCount ?? 0, cache?.summary?.warning ?? "", coverage?.objects ?? "unknown",
    coverage?.columns ?? "unknown", coverage?.synonyms ?? "unknown"].join(":");
});
const activeCompletionMetadataReady = computed(() => {
  const cache = metadata.completionFor(activeCompletionKey.value);
  // Semantic diagnostics inspect per-domain coverage on the worker index. A
  // warning for one optional dictionary (for example synonyms) must not hide
  // valid object and column diagnostics from a completed snapshot.
  return cache?.state === "ready";
});
const activeObjectTreeKey = computed(() => {
  const environmentId = editors.active?.connection?.environmentId;
  const systemId = connections.environments.find((item) => item.id === environmentId)?.systemId;
  return systemId && environmentId ? `${systemId}:${environmentId}` : "unbound";
});
const activeCompletionLoading = computed(() => metadata.completionFor(activeCompletionKey.value)?.state === "loading");
const completionCacheSize = computed(() => formatCompletionBytes(metadata.completionStats.estimatedBytes));
const activeConnectionValue = computed(() => editors.active?.connection ? `${editors.active.connection.id}@${editors.active.connection.revision}` : undefined);
const activeConnectionPath = computed(() => connections.pathFor(editors.active?.connection));
const activeConnectionDisplay = computed(() => {
  const connection = editors.active?.connection;
  if (!connection) return "选择数据库链接";
  const environment = connections.environments.find((item) => item.id === connection.environmentId);
  return [environment?.name, connection.name].filter(Boolean).join(" / ");
});
const activeConnectionTooltip = computed(() => `${activeConnectionPath.value}${editors.active?.connection?.stale
  ? " · 配置已更新，重新选择后生效" : editors.active?.connection?.unavailable ? " · 配置已删除，当前会话仍可继续使用" : ""}`);
const connectionCascaderProps: CascaderProps = { emitPath: false };
const activeDatabaseBusy = computed(() => Boolean(editors.active?.busy || activeResultLoading.value));
const canExecute = computed(() => Boolean(activeConnected.value && !activeDatabaseBusy.value
  && !resultExecutionDecisionPending.value && app.transportState === "ready"));
const canTransformSql = computed(() => Boolean(activeConnected.value && !activeDatabaseBusy.value
  && app.transportState === "ready"));
const canEditSelection = computed(() => Boolean(editors.active && editorHasSelection.value));
const activeExecutionRunning = computed(() => Boolean(activeDatabaseBusy.value
  || (editors.active?.executionPhase && editors.active.executionPhase !== "idle")));
const activeCancellationPhase = computed(() => activeResultLoading.value?.phase
  ?? editors.active?.executionPhase ?? "idle");
const isForceAbortPhase = computed(() =>
  activeCancellationPhase.value === "force-abort-required" || activeCancellationPhase.value === "aborting");
const cancelButtonLabel = computed(() => {
  switch (activeCancellationPhase.value) {
    case "cancelling": return "正在取消…";
    case "force-abort-required": return "强制断开";
    case "aborting": return "正在断开…";
    default: return "取消执行";
  }
});
const canCancelExecution = computed(() => app.transportState === "ready"
  && (activeResultLoading.value
    ? activeResultLoading.value.phase === "running"
      || activeResultLoading.value.phase === "force-abort-required"
    : Boolean(editors.active?.busy && editors.active.activeExecutionId
      && (editors.active.executionPhase === "running"
        || editors.active.executionPhase === "force-abort-required"))));
const cancelExecutionTooltip = computed(() => actionTooltip(activeCancellationPhase.value === "starting"
  ? "正在启动执行，获取执行编号后即可取消"
  : activeCancellationPhase.value === "cancelling" ? "已发送取消请求，正在等待数据库响应"
    : activeCancellationPhase.value === "force-abort-required" ? "常规取消失败且存在未提交事务；点击强制断开连接并中止执行"
      : activeCancellationPhase.value === "aborting" ? "已发送强制断开请求，正在等待连接中止"
        : app.transportState !== "ready" ? "事件通道恢复后可取消执行" : "取消执行", "query.cancel"));
const hasActiveTransaction = computed(() => Boolean(editors.active?.transactionDirty
  && editors.active.transactionState === "active"));
const canOperateTransaction = computed(() => Boolean(hasActiveTransaction.value && !activeDatabaseBusy.value
  && editors.active?.executionPhase === "idle" && editors.active.transactionOperation === "idle"
  && activeConnected.value && app.transportState === "ready"));
const showResultEditActions = computed(() => Boolean(activeResult.value?.mutationTarget));
const activeResultEditSession = computed(() => {
  const tab = editors.active;
  const execution = activeExecution.value;
  const result = activeResult.value;
  return tab && execution && result
    ? resultEdits.session(tab.id, execution.executionId, result.resultIndex)
    : undefined;
});
const resultEditUnlocked = computed(() => !activeExecution.value?.historical && activeResultEditSession.value?.unlocked === true);
const canToggleResultEdit = computed(() => Boolean(showResultEditActions.value
  && (activeResult.value?.mutationTarget?.mode === "editable"
    || activeResult.value?.mutationTarget?.editableForUpdate === true)
  && !settings.autoCommit && canOperateTransaction.value
  && !activeExecution.value?.historical));
const resultEditTooltip = computed(() => {
  const label = activeResult.value?.mutationTarget?.reasonCode === "FOR_UPDATE_UNSUPPORTED"
    ? activeResult.value?.mutationTarget?.reason || "当前数据库不支持结果集编辑"
    : settings.autoCommit
      ? "请关闭自动提交后重新执行 FOR UPDATE"
      : activeExecution.value?.historical ? "断线前结果不可编辑"
        : activeResult.value?.mutationTarget?.mode !== "editable"
          && activeResult.value?.mutationTarget?.editableForUpdate !== true
          ? activeResult.value?.mutationTarget?.reason || "当前查询形态不支持编辑"
          : !hasActiveTransaction.value ? "事务已结束，请重新执行 FOR UPDATE"
            : resultEditUnlocked.value ? "退出编辑模式（不会提交或释放数据库锁）" : "进入结果编辑模式";
  return actionTooltip(label, "result.toggleEditMode");
});
const canPostResultChanges = computed(() => Boolean(editors.active && canOperateTransaction.value
  && !activeExecution.value?.historical
  && activeResultEditSession.value && resultEdits.operations(activeResultEditSession.value).length > 0));
const postResultChangesTooltip = computed(() => canPostResultChanges.value
  ? "应用当前结果的草稿更改到未提交事务" : "没有待应用的本地草稿");
const transportStatusText = computed(() => app.transportState === "recovering" ? "正在恢复浏览器工作区…"
  : app.transportState === "connecting" ? "正在建立事件通道…"
    : app.transportState === "offline" ? "事件通道不可用" : "事件通道重连中…");
const activeExecutionText = computed(() => {
  const execution = activeExecution.value;
  if (activeResultLoading.value?.phase === "cancelling") return "正在取消…";
  if (activeResultLoading.value?.phase === "force-abort-required") return "取消失败，可强制断开";
  if (activeResultLoading.value?.phase === "aborting") return "正在断开…";
  if (activeResultLoading.value) return activeResultLoading.value.mode === "next"
    ? "正在加载下一页数据…" : "正在获取全部数据…";
  if (editors.active?.executionPhase === "cancelling") return "正在取消…";
  if (editors.active?.executionPhase === "force-abort-required") return "取消失败，可强制断开";
  if (editors.active?.executionPhase === "aborting") return "正在断开…";
  if (editors.active?.busy || execution?.busy) return "正在执行…";
  if (!execution) return "尚未执行 SQL";
  return `${execution.cancelled ? "执行已取消" : execution.failed ? "执行失败" : "执行完成"} · ${execution.durationMs} ms`;
});
const systemStatusItems = computed<StatusBarSystemItem[]>(() => {
  if (!workspaceOpened.value) return [];
  const values: StatusBarSystemItem[] = [];
  const connectionState = editors.active?.connectionState;
  if (connectionState === "unbound" && editors.active?.connection) {
    values.push({ id: "system:session", label: "数据库会话", message: "链接配置不可用",
      tone: "error", updatedAt: 0 });
  } else if (connectionState === "credentials-required") {
    values.push({ id: "system:session", label: "数据库会话", message: "需要重新输入密码",
      tone: "warning", updatedAt: 0 });
  }
  if (editors.active?.transactionState === "disconnected-protected") {
    values.push({ id: "system:transaction", label: "事务状态", message: "事务断连保护中",
      tone: "warning", updatedAt: 1 });
  }
  for (const task of exportTasks.activeTasks) {
    const badge = formatExportBadge(task.format, task.filename);
    const summary = task.phase === "packing"
      ? `打包 ${badge}${task.percent >= 0 ? ` · ${task.percent}%` : "…"}`
      : `导出 ${badge} · ${formatExportRows(task.rows)} 行${task.sheetCount > 1 ? `（Sheet ${task.sheetCount}）` : ""}`;
    values.push({
      id: `export:${task.taskId}`,
      label: `导出 ${badge}`,
      message: summary,
      tone: "running",
      updatedAt: task.updatedAt,
      dismissible: false
    });
  }
  for (const task of Object.values(statusBar.tasks)) {
    values.push({ id: task.id, label: task.label, message: task.message, tone: task.state,
      updatedAt: task.updatedAt, dismissible: task.dismissible });
  }
  for (const cache of Object.values(metadata.completionCaches)) {
    if (!cache.notice) continue;
    values.push({ id: `completion:${cache.key}`, label: `${cache.label} SQL补全`,
      message: cache.error || completionMessage(cache),
      tone: cache.state === "loading" ? "running" : cache.state === "error" ? "error" : "success",
      updatedAt: cache.startedAt ?? 0, dismissible: cache.state === "error" });
  }
  if (app.transportState !== "ready") values.push({ id: "system:transport", label: "事件通道",
    message: transportStatusText.value, tone: app.transportState === "offline" ? "error" : "running",
    updatedAt: Number.MAX_SAFE_INTEGER });
  return values;
});
const panelVisible = computed(() => panelOpen.value && numericPanelWidth(leftWidth.value) > 0);
const disposers: Array<() => void> = [];
const colorSchemeQuery = window.matchMedia?.("(prefers-color-scheme: dark)");
let layoutSaveTimer: number | undefined;
let resultContentResizeObserver: ResizeObserver | undefined;
const completionNoticeTimers = new Map<string, number>();
const trackedCompletionNotificationIds = new Set<string>();
const executionNotifications = createExecutionNotificationScheduler({
  now: () => Date.now(),
  setTimeout: (callback, delayMs) => window.setTimeout(callback, delayMs),
  clearTimeout: (timer) => window.clearTimeout(timer),
  getThresholds: () => settings.executionWarningMinutes,
  isBackground: (editorId) => editors.activeId !== editorId,
  isRunning: (editorId, executionId) => {
    const tab = editors.tabs.find((item) => item.id === editorId);
    return Boolean(tab?.busy && tab.activeExecutionId === executionId);
  },
  getEditorTitle: (editorId) => editors.tabs.find((item) => item.id === editorId)?.title,
  notify: (request) => {
    const id = notify.push({
      title: request.title,
      message: request.message,
      tone: request.type,
      priority: "important",
      persist: true,
      read: false,
      toast: true,
      durationMs: 0,
      onClick: request.onClick,
      action: {
        label: "查看",
        onClick: request.onClick
      }
    });
    return { close: () => dismissNotificationToast(id) };
  },
  openExecution: openExecutionResult
});
let confirmedShortcutBindings: ShortcutBindings = { ...DEFAULT_SHORTCUT_BINDINGS };
let shortcutSaveQueue: Promise<void> = Promise.resolve();
let shortcutSaveEpoch = 0;
let shortcutSaveCount = 0;
let confirmedCompletionPreciseMatchingEnabled = false;
let completionPreciseMatchingSaveQueue: Promise<void> = Promise.resolve();
let confirmedCompletionSnippets: SqlCompletionSnippet[] = [];
let completionSnippetSaveQueue: Promise<void> = Promise.resolve();
let completionSnippetSaveEpoch = 0;
let completionSnippetSaveCount = 0;
let confirmedExecutionWarningMinutes = [...settings.executionWarningMinutes];
let executionWarningSaveQueue: Promise<void> = Promise.resolve();
let executionWarningSaveEpoch = 0;

watch(leftWidth, (value) => {
  const width = numericPanelWidth(value);
  if (width > 0) lastLeftWidth.value = width;
});
watch(notificationDrawerOpen, (open) => {
  setNotificationDrawerOpen(open);
}, { immediate: true });
watch(systemStatusItems, (items) => {
  notify.syncStatuses(items
    .filter((item) => !item.id.startsWith("export:") && !item.id.startsWith("completion:"))
    .map((item) => ({
      ...item,
      onDismiss: item.dismissible ? () => dismissStatusTask(item.id) : undefined
    })));
}, { immediate: true });
watch([workspaceOpened, () => metadata.completionCaches], ([opened, caches]) => {
  syncCompletionTaskNotifications(opened ? caches : {});
}, { immediate: true });
watch(() => exportTasks.allTasks, (tasks) => {
  syncExportTaskNotifications(tasks);
}, { immediate: true });
watch([workspaceOpened, upgradeNotice], ([opened, notice]) => {
  if (!opened || !notice) {
    notify.remove("system:upgrade");
    return;
  }
  notify.upsertStatus({
    id: "system:upgrade",
    title: "版本更新",
    label: "版本更新",
    message: `已更新至 v${notice.version}`,
    tone: "info",
    priority: "important",
    read: false,
    toast: true,
    durationMs: 0,
    dismissOnToastClose: true,
    action: {
      label: "查看新增功能",
      onClick: openUpgradeHelp,
      removeOnClick: true
    },
    onDismiss: dismissUpgradeNotice
  });
}, { immediate: true });
watch(resultContentPanel, async () => {
  await nextTick();
  observeResultContentPanel();
}, { flush: "post" });

const fileStore = useFileStore();
const fileEditorDialogs = ref<InstanceType<typeof FileEditorDialogs>>();
const fileEditors = useFileEditors({ rpc, dialogs: fileEditorDialogs, getContent: editorContent,
  setContent: (tab, content) => { monacoEditor.value?.setValue(content, tab.id); editors.patch(tab.id, { content }); },
  newEditor: (content, path, title) => newEditor(content, path, title),
  persist: persistDraftById, report: reportError,
});
const editorFileDrop = useEditorFileDrop(rpc, node => openManagedFile(node));
async function openManagedFile(node: FileEntry): Promise<void> {
  try { await fileEditors.open(node); } catch (error) { reportError(error); }
}
async function saveManagedFileAs(node: FileEntry): Promise<void> {
  try { const tab = await fileEditors.open(node); if (tab) await fileEditors.save(tab, true); }
  catch (error) { reportError(error); }
}

onMounted(async () => {
  window.addEventListener("keydown", handleShortcut, true);
  if (typeof ResizeObserver !== "undefined") {
    resultContentResizeObserver = new ResizeObserver(measureResultContentOffset);
  }
  observeResultContentPanel();
  app.setSystemTheme(colorSchemeQuery?.matches ? "dark" : "light");
  colorSchemeQuery?.addEventListener?.("change", systemThemeChanged);
  installEventHandlers();
  workspaceLoading.value = true;
  try {
    await rpc.ready();
    await refreshWorkspaces();
  } catch (error) {
    app.status = "启动失败";
    notify.error(message(error), { title: "DBStudio 启动失败" });
  } finally { workspaceLoading.value = false; }
  window.addEventListener("pagehide", flushDrafts);
  window.addEventListener("resize", measureResultContentOffset);
});
onBeforeUnmount(() => {
  disposers.forEach((dispose) => dispose());
  resultContentResizeObserver?.disconnect();
  colorSchemeQuery?.removeEventListener?.("change", systemThemeChanged);
  window.removeEventListener("keydown", handleShortcut, true);
  window.removeEventListener("pagehide", flushDrafts);
  window.removeEventListener("resize", measureResultContentOffset);
  if (layoutSaveTimer !== undefined) window.clearTimeout(layoutSaveTimer);
  clearAutoRefreshTimer();
  clearPendingResultBatches();
  queryEventBatcher.dispose();
  clearResolvedRemarks();
  resultReloadRequired.clear();
  for (const pending of pendingLoadAll.values()) pending.reject(new Error("结果加载已结束"));
  pendingLoadAll.clear();
  executionNotifications.clear();
  executionAttention.clear();
  completionNoticeTimers.forEach((timer) => window.clearTimeout(timer));
  draftSaveTimers.forEach((timer) => window.clearTimeout(timer));
  draftSaveTimers.clear();
  draftWorkspaceEpoch += 1;
  draftPendingEditors.clear();
  draftGenerations.clear();
  draftSaveQueues.clear();
  executionTimelineStageTimers.forEach((timer) => window.clearTimeout(timer));
  executionTimelineStageTimers.clear();
  executionTimelineSessions.clear();
});

watch(() => app.theme, (theme) => applyDocumentTheme(theme), { immediate: true });
watch([() => app.theme, () => settings.colorSchemes], ([theme, schemes]) => {
  applyColorSchemeCss(theme, schemes[theme], schemes.uiFontFamily);
}, { deep: true, immediate: true });
watch(activeExecutions, (items) => {
  const key = String(activeResultIndex.value);
  const selectedExists = items.some((execution) => execution.executionId === key
    || key === `${execution.executionId}:summary`
    || (key.startsWith(`${execution.executionId}:`) && execution.results.some((result) =>
      `${execution.executionId}:${result.resultIndex}` === key)));
  if (!selectedExists) activeResultIndex.value = items.length ? items[items.length - 1].executionId : 0;
  selectedResultColumn.value = undefined;
  selectedResultRowCount.value = 0;
  selectedResultStatusText.value = "";
});
watch(() => [editors.activeId, activeExecution.value?.executionId, activeResult.value?.resultIndex] as const,
  ([editorId, executionId, resultIndex]) => {
    if (!editorId || !executionId || resultIndex === undefined) return;
    const result = activeResult.value;
    if (!result || !result.columnDetails?.length) return;
    void resolveResultColumnRemarks(editorId, executionId, resultIndex, result.sql, result.columnDetails);
  });
watch(() => [editors.activeId, activeObjectTreeKey.value, activeCompletionKey.value] as const, () => {
  metadata.activate(activeObjectTreeKey.value, activeCompletionKey.value);
});
watch(() => editors.activeId, (current, previous) => {
  if (current) executionAttention.markViewed(current);
  if (autoRefreshState.value && current !== autoRefreshState.value.editorId) {
    stopAutoRefresh("已切换查询标签", true);
  }
  editorHasSelection.value = false;
  selectedResultColumn.value = undefined;
  selectedResultRowCount.value = 0;
  selectedResultStatusText.value = "";
  if (previous) void persistDraftById(previous, true);
  if (current) scheduleDraft(current);
  void nextTick().then(() => syncResultHighlight());
});
watch(activeResultIndex, () => {
  if (autoRefreshState.value && !autoRefreshMatchesActiveResult()) {
    stopAutoRefresh("已切换结果页签", true);
  }
  selectedResultColumn.value = undefined;
  selectedResultRowCount.value = 0;
  selectedResultStatusText.value = "";
  void nextTick().then(() => syncResultHighlight());
});
watch(() => [activeExecution.value?.executionId, activeResult.value?.resultIndex,
  activeResult.value?.sourceStartOffset, activeResult.value?.sourceEndOffset,
  activeResult.value?.sql] as const, () => void nextTick().then(() => syncResultHighlight()));
watch(() => settings.showSelectedColumnRemarks, (enabled) => {
  if (!enabled) selectedResultColumn.value = undefined;
});
watch(() => settings.executionWarningMinutes, () => executionNotifications.reschedule(), { deep: true });
watch(() => {
  const state = autoRefreshState.value;
  if (!state) return undefined;
  const tab = editors.tabs.find((item) => item.id === state.editorId);
  return [app.transportState, tab?.connectionState, tab?.resultChangesDirty,
    resultEdits.hasChanges(state.editorId)] as const;
}, (status) => {
  if (!autoRefreshState.value || !status) return;
  const [transport, connectionState, resultChangesDirty, pendingChanges] = status;
  if (resultChangesDirty || pendingChanges) stopAutoRefresh("结果存在待应用的修改", true);
  else if (transport !== "ready" || connectionState === "unbound" || connectionState === "unavailable"
      || connectionState === "credentials-required") stopAutoRefresh("数据库连接已不可用", true);
});
watch(settingsDrawer, (open) => {
  if (!open) {
    shortcutDrawer.value = false;
    completionSnippetDrawer.value = false;
    appearanceDrawer.value = false;
  }
});

function systemThemeChanged(event: MediaQueryListEvent): void {
  app.setSystemTheme(event.matches ? "dark" : "light");
}

function resultContentElement(): HTMLElement | undefined {
  return resultContentPanel.value;
}

function observeResultContentPanel(): void {
  resultContentResizeObserver?.disconnect();
  const element = resultContentElement();
  if (!element) {
    resultContentOffset.value = 0;
    return;
  }
  resultContentResizeObserver?.observe(element);
  measureResultContentOffset();
}

function measureResultContentOffset(): void {
  const element = resultContentElement();
  resultContentOffset.value = element ? Math.max(0, Math.round(element.getBoundingClientRect().left)) : 0;
}

watch([leftWidth, editorHeight], () => {
  if (!app.initialized) return;
  if (layoutSaveTimer !== undefined) window.clearTimeout(layoutSaveTimer);
  layoutSaveTimer = window.setTimeout(() => {
    void Promise.all([
      rpc.request("settings.update", { key: "layout.leftWidth", value: String(leftWidth.value) }),
      rpc.request("settings.update", { key: "layout.editorHeight", value: String(editorHeight.value) })
    ]).catch((error) => notify.error(message(error)));
  }, 400);
});

function installEventHandlers(): void {
  app.setTransportState(rpc.transportState);
  disposers.push(rpc.on("transport.state", (raw) => {
    const state = (raw as { state: TransportState }).state;
    const previous = app.transportState;
    app.setTransportState(state);
    let interruptedResultLoad = false;
    if (state !== "ready" && resultLoading.value?.mode === "all") {
      const loading = resultLoading.value;
      resultLoading.value = { ...loading, phase: "cancelling", cancelRequested: true };
      resultReloadRequired.add(resultReloadKey(loading.editorId, loading.resultExecutionId, loading.resultIndex));
      rejectPendingLoadAll(loading.editorId, loading.executionId,
        new Error("事件通道已断开，请重新执行查询"));
      interruptedResultLoad = true;
    }
    if (interruptedResultLoad) app.status = "事件通道已断开，本次获取已停止，请重新执行查询";
    else if (state === "reconnecting") app.status = "事件通道重连中…";
    else if (state === "recovering") app.status = "正在恢复浏览器工作区…";
    else if (state === "offline") app.status = "事件通道暂时不可用";
    else if (state === "ready" && previous === "reconnecting") app.status = "事件通道已恢复";
  }));
  disposers.push(rpc.on("workspace.ready", (raw) => {
    const data = raw as { editors?: Array<{ editorId: string; busy: boolean; transactionDirty: boolean;
      resultChangesDirty?: boolean;
      retainedExecutionIds?: string[];
      transactionState: EditorTab["transactionState"]; connectionState: EditorConnectionState;
      activeExecutionId?: string | null }> };
    for (const state of data.editors ?? []) {
      const tab = editors.tabs.find((item) => item.id === state.editorId); if (!tab) continue;
      if (state.retainedExecutionIds) {
        const retained = new Set(state.retainedExecutionIds);
        for (const execution of queries.executionList(tab.id)) {
          if (!execution.historical && !retained.has(execution.executionId) && execution.executionId !== state.activeExecutionId) {
            queries.markHistorical(tab.id, execution.executionId);
            if (autoRefreshState.value?.editorId === tab.id
                && autoRefreshState.value.executionId === execution.executionId) stopAutoRefresh();
            app.status = "原查询结果已释放，当前为只读快照，请重新执行查询";
          }
        }
      }
      const previousExecutionId = tab.activeExecutionId;
      if (tab.busy && !state.busy) queries.markHistorical(tab.id);
      if (state.busy) restoreExecutionTimelineSession(tab.id, state.activeExecutionId ?? undefined);
      else clearExecutionTimelineSession(tab.id);
      editors.patch(tab.id, { busy: state.busy, transactionDirty: state.transactionDirty,
        resultChangesDirty: state.resultChangesDirty,
        transactionState: state.transactionState, connectionState: state.connectionState,
        activeExecutionId: state.activeExecutionId ?? undefined,
        executionPhase: state.busy && state.activeExecutionId ? "running" : state.busy ? "starting" : "idle",
        executionStartedAt: state.busy ? tab.executionStartedAt ?? Date.now() : undefined,
        executionTimelineStage: state.busy
          ? tab.executionTimelineStage ?? (state.activeExecutionId ? "preparing-result" : "thinking")
          : undefined,
        transactionOperation: "idle" });
      if (state.busy && state.activeExecutionId) {
        executionNotifications.start({ editorId: tab.id, executionId: state.activeExecutionId,
          startedAt: tab.executionStartedAt, editorTitle: tab.title });
      } else if (previousExecutionId) {
        executionNotifications.clearExecution(previousExecutionId);
      }
    }
  }));
  disposers.push(rpc.on("query.started", (raw) => {
    const data = raw as { editorId: string; executionId: string; resultPresentation?: "replace" | "append";
      statementCount?: number; statements?: QueryExecutionSource[]; displayType?: "data" | "execution-plan" };
    const tab = editors.tabs.find((item) => item.id === data.editorId);
    if (tab?.activeExecutionId && tab.activeExecutionId !== data.executionId) return;
    const timelineSession = executionTimelineSessions.get(data.editorId);
    if (tab?.busy && !isCancellationOrAbortPhase(tab.executionPhase) && timelineSession) {
      if (timelineSession.executionId && timelineSession.executionId !== data.executionId) return;
      if (!timelineSession.executionId && !tab.activeExecutionId
          && queries.execution(data.editorId, data.executionId)) return;
      timelineSession.executionId = data.executionId;
    }
    executionAttention.clearExecution(data.editorId, executionRequestFailureKey(data.editorId));
    executionAttention.clearExecution(data.editorId, data.executionId);
    const presentation = data.resultPresentation ?? "replace";
    const pendingLoading = resultLoading.value;
    if (pendingLoading?.editorId === data.editorId) {
      rejectPendingLoadAll(data.editorId, pendingLoading.executionId,
        new Error("结果执行已被替换"));
      resultLoading.value = undefined;
    }
    for (const key of [...resultReloadRequired]) if (key.startsWith(`${data.editorId}:`)) resultReloadRequired.delete(key);
    if (presentation === "replace") {
      clearPendingResultBatches(data.editorId);
      clearResolvedRemarks(data.editorId);
    } else {
      clearPendingResultBatches(data.editorId, data.executionId);
      clearResolvedRemarks(data.editorId, data.executionId);
    }
    const autoRefresh = autoRefreshState.value;
    if (autoRefresh?.refreshing && autoRefresh.editorId === data.editorId && presentation === "replace") {
      autoRefresh.executionId = data.executionId;
      autoRefresh.resultIndex = 0;
    }
    if (presentation === "replace") {
      resultEdits.finishEditor(data.editorId);
      for (const execution of queries.executionList(data.editorId)) {
        monacoEditor.value?.releaseExecutionSources?.(execution.executionId);
      }
    }
    queries.start(data.editorId, data.executionId, presentation, data.displayType, data.statementCount);
    if (editors.activeId === data.editorId) activeResultIndex.value = data.executionId;
    if (data.statements !== undefined || (data.statementCount ?? 0) > 0) {
      monacoEditor.value?.registerExecutionSources?.(data.executionId, data.statements ?? [], data.editorId);
    }
    if (tab) {
      executionNotifications.start({ editorId: data.editorId, executionId: data.executionId,
        startedAt: tab.executionStartedAt, editorTitle: tab.title });
    }
    if (tab?.busy && !isCancellationOrAbortPhase(tab.executionPhase)) {
      editors.patch(data.editorId, { activeExecutionId: data.executionId,
        executionStartedAt: tab.executionStartedAt ?? Date.now(), executionPhase: "running",
        resultChangesDirty: presentation === "replace" ? false : tab.resultChangesDirty,
        transactionState: presentation === "replace" ? "none" : tab.transactionState });
    }
  }));
  disposers.push(rpc.on("query.pageStarted", (raw) => {
    const data = raw as { editorId: string; executionId: string; resultExecutionId?: string; resultIndex: number };
    const loading = resultLoading.value;
    if (!loading || loading.editorId !== data.editorId || loading.executionId !== data.executionId
      || loading.resultIndex !== data.resultIndex
      || (data.resultExecutionId && loading.resultExecutionId !== data.resultExecutionId)) return;
    if (loading.phase === "cancelling") {
      void rpc.request("query.cancel", { editorId: loading.editorId, executionId: loading.executionId }).catch(() => { });
      return;
    }
    if (isCancellationOrAbortPhase(loading.phase)) return;
    resultLoading.value = { ...loading, phase: "running" };
  }));
  disposers.push(rpc.on("query.pageRows", (raw) => {
    const data = raw as { editorId: string; executionId: string; resultExecutionId: string;
      resultIndex: number; offset: number; rows: Array<Array<string | null>>; rowIds?: string[] };
    const loading = resultLoading.value;
    if (!loading || loading.editorId !== data.editorId || loading.executionId !== data.executionId
      || loading.resultIndex !== data.resultIndex || loading.resultExecutionId !== data.resultExecutionId) return;
    if (loading.phase === "cancelling"
        && resultReloadRequired.has(resultReloadKey(loading.editorId, loading.resultExecutionId, loading.resultIndex))) return;
    if (!queries.execution(data.editorId, data.resultExecutionId)) return;
    const key = pendingResultKey(data.editorId, data.executionId, data.resultIndex);
    const seen = seenPageBatches.get(key) ?? new Set<number>();
    if (seen.has(data.offset)) return;
    const currentRows = queries.execution(data.editorId, data.resultExecutionId)?.results
      .find((result) => result.resultIndex === data.resultIndex)?.rows.length ?? 0;
    const expected = currentRows + queryEventBatcher.pendingRowCount(data.editorId, data.resultExecutionId, data.resultIndex);
    if (data.offset !== expected) {
      resultReloadRequired.add(resultReloadKey(loading.editorId, loading.resultExecutionId, loading.resultIndex));
      resultLoading.value = { ...loading, phase: "cancelling", cancelRequested: true };
      rejectPendingLoadAll(data.editorId, data.executionId,
        new Error("结果加载位置已变化，请重新执行查询"));
      void rpc.request("query.cancel", { editorId: data.editorId, executionId: data.executionId }).catch(() => { });
      notify.toastWarning("结果加载位置已变化，请重新执行查询");
      return;
    }
    const publishImmediately = seen.size === 0;
    seen.add(data.offset); seenPageBatches.set(key, seen);
    enqueueResultRows(data.editorId, data.resultIndex, data.rows, data.rowIds,
      data.executionId, data.resultExecutionId, data.offset, publishImmediately);
  }));
  disposers.push(rpc.on("query.pageComplete", (raw) => {
    const data = raw as { editorId: string; executionId: string; resultExecutionId: string;
      resultIndex: number; nextOffset: number; complete?: boolean; cancelled?: boolean; errorMessage?: string };
    const loading = resultLoading.value;
    if (!loading || loading.editorId !== data.editorId || loading.executionId !== data.executionId
      || loading.resultIndex !== data.resultIndex || loading.resultExecutionId !== data.resultExecutionId) return;
    const reloadKey = resultReloadKey(loading.editorId, loading.resultExecutionId, loading.resultIndex);
    if (loading.phase === "cancelling" && resultReloadRequired.has(reloadKey)) {
      clearPendingResultBatches(data.editorId, data.resultExecutionId, data.resultIndex);
      seenPageBatches.delete(pendingResultKey(data.editorId, data.executionId, data.resultIndex));
      resultLoading.value = undefined;
      return;
    }
    if (!queries.execution(data.editorId, data.resultExecutionId)) {
      rejectPendingLoadAll(data.editorId, data.executionId,
        new Error("查询结果已关闭，请重新执行查询"));
      resultLoading.value = undefined;
      return;
    }
    flushPendingResultBatches(data.editorId, data.resultExecutionId);
    seenPageBatches.delete(pendingResultKey(data.editorId, data.executionId, data.resultIndex));
    const hasMore = Boolean(data.cancelled || data.errorMessage || data.complete === false);
    if (!hasMore) resultReloadRequired.delete(reloadKey);
    queries.completeResult(data.editorId, data.resultIndex, { truncated: hasMore }, data.resultExecutionId);
    resultLoading.value = undefined;
    const pending = pendingLoadAll.get(data.executionId);
    if (pending) {
      pendingLoadAll.delete(data.executionId);
      if (data.errorMessage) pending.reject(new Error(data.errorMessage)); else pending.resolve();
    }
    app.status = data.errorMessage ? `获取全部结果失败：${data.errorMessage}`
      : data.cancelled ? `数据加载已取消 · 已保留 ${data.nextOffset} 行`
        : `已获取全部 ${data.nextOffset} 行`;
  }));
  disposers.push(rpc.on("query.resultMeta", (raw) => {
    const data = raw as QueryResult & { editorId: string; executionId?: string };
    const resolvedExecutionId = data.executionId ?? queries.executions[data.editorId]?.executionId;
    const execution = queries.execution(data.editorId, resolvedExecutionId);
    if (data.executionId && !execution) return;
    const tab = editors.tabs.find((item) => item.id === data.editorId);
    if (data.executionId && tab?.activeExecutionId && tab.activeExecutionId !== data.executionId) return;
    const timelineSession = executionTimelineSessions.get(data.editorId);
    if (tab?.busy && data.executionId && !matchExecutionTimelineEvent(data.editorId, data.executionId)) return;
    if (tab?.busy && data.executionId && timelineSession && !timelineSession.executionId && !tab.activeExecutionId) return;
    if (tab?.busy && timelineSession && data.executionId) {
      timelineSession.executionId ??= data.executionId;
    }
    if (tab?.busy && !isCancellationOrAbortPhase(tab.executionPhase)
        && (!data.executionId || tab.activeExecutionId === data.executionId)) {
      const firstResultMeta = !timelineSession?.resultMetaReceived;
      if (timelineSession) {
        timelineSession.resultMetaReceived = true;
        timelineSession.pendingStages = [];
      }
      clearExecutionTimelineStageTimer(data.editorId);
      if (firstResultMeta) advanceExecutionTimeline(data.editorId, "success", data.executionId);
    }
    const existingCount = execution?.results.length ?? 0;
    const immediate = existingCount === 0 && !queryEventBatcher.hasPending(data.editorId, resolvedExecutionId);
    const throttled = existingCount >= LARGE_BATCH_RESULT_THRESHOLD
      || (execution?.statementCount ?? 0) >= LARGE_BATCH_RESULT_THRESHOLD;
    queryEventBatcher.enqueue(data.editorId, resolvedExecutionId, {
      kind: "meta",
      result: { ...data, rows: [], rowIds: [], complete: false }
    }, { immediate, throttled });
    if (immediate && editors.activeId === data.editorId && data.columnDetails?.length) {
      void resolveResultColumnRemarks(data.editorId, resolvedExecutionId, data.resultIndex, data.sql, data.columnDetails);
    }
  }));
  disposers.push(rpc.on("query.rows", (raw) => {
    const data = raw as { editorId: string; executionId?: string; resultIndex: number;
      rows: Array<Array<string | null>>; rowIds?: string[] };
    const resolvedExecutionId = data.executionId ?? queries.executions[data.editorId]?.executionId;
    if (data.executionId && !queries.execution(data.editorId, data.executionId)) return;
    const tab = editors.tabs.find((item) => item.id === data.editorId);
    if (data.executionId && tab?.busy && tab.activeExecutionId && tab.activeExecutionId !== data.executionId) return;
    enqueueResultRows(data.editorId, data.resultIndex, data.rows, data.rowIds,
      resolvedExecutionId ?? "", resolvedExecutionId ?? "");
  }));
  disposers.push(rpc.on("query.resultComplete", (raw) => {
    const data = raw as { editorId: string; executionId?: string; resultIndex: number } & Partial<QueryResult>;
    const resolvedExecutionId = data.executionId ?? queries.executions[data.editorId]?.executionId;
    const execution = queries.execution(data.editorId, resolvedExecutionId);
    if (data.executionId && !execution) return;
    const tab = editors.tabs.find((item) => item.id === data.editorId);
    if (data.executionId && tab?.busy && tab.activeExecutionId && tab.activeExecutionId !== data.executionId) return;
    if (data.errorMessage) {
      clearExecutionTimelineSession(data.editorId);
      if (tab?.executionTimelineStage === "success") editors.patch(data.editorId, { executionTimelineStage: undefined });
    }
    const existingCount = execution?.results.length ?? 0;
    const hasPending = queryEventBatcher.hasPending(data.editorId, resolvedExecutionId);
    const immediate = !hasPending && existingCount <= 1 && data.resultIndex === 0;
    const throttled = existingCount >= LARGE_BATCH_RESULT_THRESHOLD
      || (execution?.statementCount ?? 0) >= LARGE_BATCH_RESULT_THRESHOLD;
    queryEventBatcher.enqueue(data.editorId, resolvedExecutionId, {
      kind: "complete", resultIndex: data.resultIndex, values: data
    }, { immediate, throttled });
  }));
  disposers.push(rpc.on("query.executionComplete", (raw) => {
    const data = raw as { editorId: string; executionId: string; cancelled: boolean; failed: boolean;
      durationMs: number; transactionDirty: boolean; resultChangesDirty?: boolean; terminationReason?: string;
      terminationMessage?: string };
    flushPendingResultBatches(data.editorId, data.executionId);
    const tab = editors.tabs.find((item) => item.id === data.editorId);
    executionNotifications.complete(data);
    if (!tab || tab.activeExecutionId !== data.executionId) return;
    const outcome: ExecutionAttentionOutcome = data.cancelled || data.failed
      || data.terminationReason === "connection-aborted" ? "error" : "success";
    if (editors.activeId === data.editorId) executionAttention.clearExecution(data.editorId, data.executionId);
    else executionAttention.markUnread(data.editorId, data.executionId, outcome);
    const completedResults = queries.execution(data.editorId, data.executionId)?.results
      .filter((result) => result.complete && !result.errorMessage) ?? [];
    clearExecutionTimelineStageTimer(data.editorId);
    const timelineSession = executionTimelineSessions.get(data.editorId);
    if (!timelineSession || !timelineSession.executionId || timelineSession.executionId === data.executionId) {
      executionTimelineSessions.delete(data.editorId);
    }
    queries.complete(data.editorId, data, data.executionId);
    if (data.terminationReason === "connection-aborted") queries.markHistorical(data.editorId, data.executionId);
    editors.patch(data.editorId, {
      busy: false, transactionDirty: data.transactionDirty, resultChangesDirty: data.resultChangesDirty,
      transactionState: data.transactionDirty ? "active" : "none",
      activeExecutionId: undefined, executionStartedAt: undefined, executionPhase: "idle",
      executionTimelineStage: undefined
    });
    if (!data.cancelled && !data.failed) {
      void enrichExecutionCompletionStructures(data.editorId, completedResults);
    }
    scheduleDraft(data.editorId);
    app.status = data.terminationReason === "connection-aborted"
      ? (data.terminationMessage || "连接已被任务管理器强制断开")
      : `${data.cancelled ? "执行已取消" : data.failed ? "执行失败" : "执行完成"} · ${data.durationMs} ms`;
    const autoRefresh = autoRefreshState.value;
    if (autoRefresh?.refreshing && autoRefresh.editorId === data.editorId
        && autoRefresh.executionId === data.executionId) {
      const queryResult = completedResults.find((result) => result.columns.length > 0);
      if (data.cancelled || data.failed || data.terminationReason === "connection-aborted" || !queryResult) {
        stopAutoRefresh(data.cancelled ? "执行已取消"
          : data.terminationReason === "connection-aborted" ? "数据库连接已断开" : "执行失败", true);
      } else {
        autoRefresh.resultIndex = queryResult.resultIndex;
        autoRefresh.refreshing = false;
        scheduleAutoRefresh();
      }
    }
  }));
  disposers.push(rpc.on("jdbc.connectionAborted", (raw) => {
    const data = raw as { editorId: string; executionId?: string; transactionLost?: boolean;
      resultChangesLost?: boolean; source?: "task-manager" | "cancel-fallback" | "editor-force-abort"; message?: string };
    const abortedExecutionId = data.executionId
      ?? editors.tabs.find((item) => item.id === data.editorId)?.activeExecutionId;
    const tab = editors.tabs.find((item) => item.id === data.editorId);
    if (abortedExecutionId) executionNotifications.abort(data.editorId, abortedExecutionId);
    if (abortedExecutionId && tab) {
      if (editors.activeId === data.editorId) executionAttention.clearExecution(data.editorId, abortedExecutionId);
      else executionAttention.markUnread(data.editorId, abortedExecutionId, "error");
    }
    if (autoRefreshState.value?.editorId === data.editorId) stopAutoRefresh("数据库连接已断开", true);
    resultEdits.finishEditor(data.editorId);
    queries.markHistorical(data.editorId);
    const loading = resultLoading.value?.editorId === data.editorId ? resultLoading.value : undefined;
    if (loading) resultReloadRequired.add(resultReloadKey(loading.editorId, loading.resultExecutionId, loading.resultIndex));
    if (loading) resultLoading.value = undefined;
    rejectPendingLoadAll(data.editorId, undefined, new Error(data.message ?? "数据库连接已断开"));
    clearExecutionTimelineSession(data.editorId);
    editors.patch(data.editorId, { busy: false, activeExecutionId: undefined, executionStartedAt: undefined,
      executionPhase: "idle",
      executionTimelineStage: undefined,
      transactionOperation: "idle", transactionDirty: false, resultChangesDirty: false,
      transactionState: data.transactionLost ? "lost" : "none", connectionState: "ready" });
    scheduleDraft(data.editorId);
    notify.warning(data.message ?? "旧连接已丢弃，下次执行时将建立新连接",
      data.source === "cancel-fallback"
        ? { title: "已通过断开连接取消执行", priority: "normal" }
        : { title: "JDBC 连接已强制断开", priority: "important" });
  }));
  disposers.push(rpc.on("transaction.status", (raw) => {
    const data = raw as { editorId: string; dirty: boolean; resultChangesDirty?: boolean; message: string };
    editors.patch(data.editorId, { transactionDirty: data.dirty, resultChangesDirty: data.resultChangesDirty,
      transactionState: data.dirty ? "active" : "none" });
    scheduleDraft(data.editorId); app.status = data.message;
  }));
  disposers.push(rpc.on("task.started", (raw) => {
    const data = raw as { taskId: string; kind: string; message?: string };
    if (data.taskId) statusBar.start(data.taskId, data.kind || "background", data.message);
  }));
  disposers.push(rpc.on("task.progress", (raw) => {
    const data = raw as { taskId: string; kind?: string; message?: string; rows?: number; completed?: number; total?: number };
    if (data.taskId) statusBar.progress(data.taskId, data.kind || "background", data.message || "正在处理…",
      data.completed ?? data.rows, data.total);
  }));
  disposers.push(rpc.on("task.completed", (raw) => {
    const data = raw as { taskId: string; kind: string; result?: { rows?: number }; error?: { message?: string } };
    if (!data.taskId) return;
    const success = data.result?.rows === undefined ? undefined : `已处理 ${data.result.rows} 行`;
    statusBar.complete(data.taskId, data.kind || "background", data.error?.message, success);
  }));
  disposers.push(rpc.on("export.started", (raw) => {
    const data = raw as ResultExportTaskStartResponse;
    if (!data.taskId) return;
    exportTasks.registerStarted(data);
  }));
  disposers.push(rpc.on("export.progress", (raw) => {
    const data = raw as ResultExportTaskProgressEvent;
    if (!data.taskId) return;
    exportTasks.updateProgress(data);
  }));
  disposers.push(rpc.on("export.completed", (raw) => {
    const data = raw as ResultExportTaskCompletedEvent;
    if (!data.taskId) return;
    const item = exportTasks.markCompleted(data);
    if (data.downloadUrl) {
      rpc.triggerExportFileDownload(data.downloadUrl, data.filename);
    }
    const badge = formatExportBadge(item.format, item.filename);
    const sizeText = formatExportBytes(item.fileSize);
    notify.success(
      `${item.filename}（${formatExportRows(item.rows)} 行${sizeText ? ` · ${sizeText}` : ""}）已开始流式下载。`,
      {
        title: `${badge} 导出完成`,
        priority: "normal",
        persist: false,
        toast: true,
        action: data.downloadUrl
          ? {
              label: "重新下载",
              variant: "primary",
              closeOnClick: false,
              onClick: () => rpc.triggerExportFileDownload(data.downloadUrl, data.filename)
            }
          : undefined
      }
    );
  }));
  disposers.push(rpc.on("export.cancelled", (raw) => {
    const data = raw as ResultExportTaskCancelledEvent;
    if (!data.taskId) return;
    const item = exportTasks.markCancelled(data);
    const badge = formatExportBadge(item.format, item.filename);
    notify.warning("数据库查询已中断，临时文件已自动清理。", {
      title: `已取消 ${badge} 导出`,
      priority: "normal",
      persist: false,
      toast: true
    });
  }));
  disposers.push(rpc.on("export.failed", (raw) => {
    const data = raw as ResultExportTaskFailedEvent;
    if (!data.taskId) return;
    const item = exportTasks.markFailed(data);
    const badge = formatExportBadge(item.format, item.filename);
    notify.error(item.errorMessage || "导出过程中发生错误，临时文件已清理。", {
      title: `${badge} 导出失败`,
      priority: "important",
      persist: false,
      toast: true,
      action: item.request
        ? {
            label: "重试",
            onClick: () => { void exportResult(item.request!); }
          }
        : undefined
    });
  }));
  disposers.push(rpc.on("metadata.completionProgress", (raw) => {
    metadata.updateProgress(raw as CompletionProgress);
  }));
  disposers.push(rpc.on("editor.connectionState", (raw) => {
    const data = raw as { editorId: string; state: EditorConnectionState; message?: string };
    editors.patch(data.editorId, { connectionState: data.state });
    if (data.message && data.editorId === editors.activeId) app.status = data.message;
  }));
  disposers.push(rpc.on("connections.changed", () => { void refreshConnectionCatalog(); }));
  disposers.push(rpc.on("mcp.editor.openSql", (raw) => {
    const data = raw as {
      requestId?: string;
      connectionId?: string;
      namespace?: string;
      title?: string;
      sql?: string;
      mode?: string;
    };
    void handleMcpEditorOpenSql(data).catch(reportError);
  }));
  disposers.push(rpc.on("mcp.editor.captureRequest", (raw) => {
    const data = raw as { requestId?: string };
    const requestId = data.requestId?.trim();
    if (!requestId) return;
    void handleMcpEditorCaptureRequest(requestId);
  }));
  disposers.push(rpc.on("transaction.autoRolledBack", (raw) => {
    const data = raw as { message?: string };
    for (const tab of editors.tabs) if (tab.transactionDirty) {
      editors.patch(tab.id, { transactionDirty: false, transactionState: "auto-rolled-back" });
      scheduleDraft(tab.id);
    }
    notify.warning(data.message ?? "断连事务已超过保护时间并自动回滚", {
      title: "事务已自动回滚",
      priority: "important"
    });
  }));
}

async function refreshWorkspaces(): Promise<void> {
  workspaceLoading.value = true;
  try { workspaceCatalog.value = await rpc.listWorkspaces(); }
  finally { workspaceLoading.value = false; }
}

function showUpgradeNoticeIfNeeded(): void {
  const notice = resolveUpgradeNotice();
  if (!notice || upgradeDismissedInSession.has(notice.version)) {
    upgradeNotice.value = undefined;
    return;
  }
  upgradeNotice.value = notice;
}

function dismissUpgradeNotice(): void {
  const notice = upgradeNotice.value;
  if (!notice) return;
  upgradeDismissedInSession.add(notice.version);
  markVersionSeen(notice.version);
  upgradeNotice.value = undefined;
}

function openHelp(initialVersion = ""): void {
  helpInitialVersion.value = initialVersion;
  helpMounted.value = true;
  helpVisible.value = true;
}

function openUpgradeHelp(): void {
  const targetVersion = upgradeNotice.value?.helpVersion ?? "";
  dismissUpgradeNotice();
  openHelp(targetVersion);
}

function handleHelpDialogClosed(): void {
  helpInitialVersion.value = "";
  moreButton.value?.$el.focus();
}

async function createWorkspace(name: string): Promise<void> {
  try {
    const created = await rpc.createWorkspace(name);
    await refreshWorkspaces();
    await openWorkspace(created);
  } catch (error) { reportError(error); }
}

async function renameWorkspace(workspace: WorkspaceSummary, name: string): Promise<void> {
  try { await rpc.renameWorkspace(workspace.id, name); await refreshWorkspaces(); }
  catch (error) { reportError(error); }
}

async function deleteWorkspace(workspace: WorkspaceSummary): Promise<void> {
  try {
    await ElMessageBox.confirm(`删除“${workspace.name}”？该空间保存的编辑器检查点和恢复草稿将不再可用。`, "删除工作空间", { closeIcon: CloseIcon,
      type: "warning", confirmButtonText: "删除", cancelButtonText: "取消"
    });
    await rpc.deleteWorkspace(workspace.id); await refreshWorkspaces();
  } catch (error) { if (error !== "cancel" && error !== "close") reportError(error); }
}

async function openWorkspace(workspace: WorkspaceSummary): Promise<void> {
  workspaceLoading.value = true;
  try {
    let opened = await rpc.openWorkspace(workspace.id);
    let recoveryDecision: "restore" | "discard" | undefined;
    if (opened.recoveryDecisionRequired) {
      const decision = await askRecoveryDecision(opened);
      if (decision === "return") {
        await rpc.closeWorkspace(); await refreshWorkspaces(); return;
      }
      recoveryDecision = decision;
      opened = await rpc.resolveWorkspaceRecovery(decision);
    }
    currentWorkspace.value = opened.workspace ?? workspace;
    workspaceOpened.value = true;
    await bootstrapWorkspace(opened.editors ?? []);
    if (opened.transactionRolledBack || opened.processRestarted && (opened.recovery?.transactionCount ?? 0) > 0) {
      const message = recoveryDecision === "discard"
        ? "上次未提交事务已回滚，未保存的恢复内容已放弃。"
        : "上次未提交事务已随数据库连接断开而回滚；SQL内容已恢复。";
      notify.warning(message, {
        title: "事务未恢复",
        priority: "important"
      });
    }
    showUpgradeNoticeIfNeeded();
  } catch (error) {
    await rpc.closeWorkspace().catch(() => undefined);
    if ((error as { code?: string }).code === "WORKSPACE_IN_USE") await refreshWorkspaces();
    reportError(error);
  } finally { workspaceLoading.value = false; }
}

async function askRecoveryDecision(opened: WorkspaceOpenResponse): Promise<"restore" | "discard" | "return"> {
  const summary = opened.recovery;
  const details = `${summary?.unsavedEditorCount ?? 0} 个未保存标签${summary?.transactionCount ? `，${summary.transactionCount} 个事务状态` : ""}`;
  try {
    await ElMessageBox({ closeIcon: CloseIcon,
      title: "似乎上次还有些东西遗漏了，是否要恢复？",
      message: `检测到 ${details}。恢复只包含编辑器内容，不恢复查询结果。`, type: "warning",
      showCancelButton: true, showClose: true, distinguishCancelAndClose: true,
      confirmButtonText: "恢复上次内容", cancelButtonText: "放弃并打开", closeOnClickModal: false
    });
    return "restore";
  } catch (choice) { return choice === "cancel" ? "discard" : "return"; }
}

async function bootstrapWorkspace(recovered: RecoveredEditor[]): Promise<void> {
  app.loading = true;
  draftWorkspaceEpoch += 1;
  draftSaveTimers.forEach((timer) => window.clearTimeout(timer));
  draftSaveTimers.clear();
  draftPendingEditors.clear();
  draftGenerations.clear();
  draftSaveQueues.clear();
  try {
    const data = await rpc.request<BootstrapResponse>("app.bootstrap");
    connections.initialize(data.providers, data.profiles, data.systems ?? [], data.environments ?? []);
    settings.initialize(data.settings, data.recentFiles);
    confirmedShortcutBindings = { ...settings.shortcuts };
    confirmedCompletionPreciseMatchingEnabled = settings.completionPreciseMatchingEnabled;
    confirmedCompletionSnippets = settings.completionSnippets.map((item) => ({ ...item }));
    confirmedExecutionWarningMinutes = [...settings.executionWarningMinutes];
    void refreshCompletionStats();
    for (const recent of await recentSqlFiles().catch(() => [])) {
      recentHandles.set(recent.name, recent.handle);
      if (!settings.recentFiles.includes(recent.name)) settings.recentFiles.push(recent.name);
    }
    app.applyBootstrap(data);
    leftWidth.value = Number(data.settings["layout.leftWidth"] ?? 248);
    editorHeight.value = data.settings["layout.editorHeight"] ?? "62%";
    for (const tab of editors.tabs) {
      for (const execution of queries.executionList(tab.id)) {
        monacoEditor.value?.releaseExecutionSources?.(execution.executionId);
      }
    }
    executionNotifications.clear();
    executionAttention.clear();
    executionTimelineStageTimers.forEach((timer) => window.clearTimeout(timer));
    executionTimelineStageTimers.clear();
    executionTimelineSessions.clear();
    editors.clear(); queries.clear(); resultEdits.clear(); statusBar.clear(); exportTasks.clear(); resultLoading.value = undefined;
    clearPendingResultBatches();
    resultReloadRequired.clear();
    for (const pending of pendingLoadAll.values()) pending.reject(new Error("工作区已切换"));
    pendingLoadAll.clear();
    monacoEditor.value?.clearResultHighlight?.();
    for (const value of [...recovered].sort((left, right) => left.sortOrder - right.sortOrder)) {
      editors.add({ id: value.id, title: value.title, content: value.content, filePath: value.filePath, fileReference: parseFileReference(value.fileReference),
        dirty: value.dirty, transactionDirty: value.transactionState === "active" || value.transactionState === "disconnected-protected",
        transactionState: value.transactionState, busy: false, executionPhase: "idle",
        transactionOperation: "idle", connection: value.connection,
        connectionState: value.connectionState });
    }
    const active = recovered.find((item) => item.active);
    if (active) editors.activeId = active.id;
    if (!editors.tabs.length) await newEditor();
    else if (editors.active?.connection) void ensureCompletionForEditor(editors.active);
    await fileEditors.initialize();
    activeTool.value = fileStore.roots.length ? "files" : editors.active?.connection ? "objects" : "connections";
    app.status = recovered.length ? `已打开 ${currentWorkspace.value?.name ?? "工作空间"} · 已恢复编辑器内容` : `已打开 ${currentWorkspace.value?.name ?? "工作空间"}`;
  } finally { app.loading = false; }
}

async function resolveResultColumnRemarks(editorId: string, executionId: string | undefined, resultIndex: number, sql: string,
                                          columnDetails: QueryResult["columnDetails"]): Promise<void> {
  const resolvedExecutionId = executionId ?? queries.executions[editorId]?.executionId;
  const tab = editors.tabs.find((item) => item.id === editorId);
  const context = connections.completionContext(tab?.connection);
  if (!resolvedExecutionId || !tab?.connection || !context
      || !columnDetails?.some((column) => !column.remarks && column.name)) return;
  const remarkKey = `${editorId}:${resolvedExecutionId}:${resultIndex}`;
  if (resolvedRemarkKeys.has(remarkKey)) return;
  resolvedRemarkKeys.add(remarkKey);
  try {
    const resolved = await completionClient.resolveResultColumnRemarks(context.key, tab.connection.providerId,
      sql, columnDetails.flatMap((column, index) => column.remarks || !column.name ? [] : [{
        index, catalog: column.catalog, schema: column.schema, table: column.table, name: column.name
      }]));
    if (!resolved.length) return;
    queries.applyColumnRemarks(editorId, resolvedExecutionId, resultIndex, resolved);
  } catch {
    resolvedRemarkKeys.delete(remarkKey);
    // 字段备注是可选展示信息；缓存不可用或损坏不能影响查询结果。
  }
}

async function enrichExecutionCompletionStructures(editorId: string, completedResults: QueryResult[]): Promise<void> {
  if (!completedResults.length) return;
  const tab = editors.tabs.find((item) => item.id === editorId);
  const context = connections.completionContext(tab?.connection);
  if (!tab?.connection || !context) return;
  if (tab.connection.providerId !== "oracle" && tab.connection.providerId !== "oceanbase-oracle") return;

  const seenDdl = new Set<string>();
  const seenQueries = new Set<string>();
  let enrichedQueries = 0;
  for (const result of completedResults) {
    if (!result.complete || result.errorMessage) continue;
    const type = result.type.toUpperCase();
    const normalizedSql = result.sql.trim();
    if (!normalizedSql) continue;
    if (type === "DDL") {
      if (seenDdl.has(normalizedSql)) continue;
      seenDdl.add(normalizedSql);
      try {
        await completionClient.invalidateStructure(context.key, tab.connection.providerId, result.sql);
      } catch { /* 延迟补充失败不能影响查询结果 */ }
      continue;
    }
    if (type !== "QUERY" || enrichedQueries >= MAX_ENRICH_QUERIES_PER_EXECUTION) continue;
    if (seenQueries.has(normalizedSql)) continue;
    seenQueries.add(normalizedSql);
    enrichedQueries += 1;
    try {
      await completionClient.enrichQuery({
        cacheKey: context.key,
        providerId: tab.connection.providerId,
        workspaceId: rpc.activeWorkspaceId,
        clientId: rpc.activeClientId,
        editorId,
        sql: result.sql,
        columns: result.columnDetails ?? []
      });
    } catch {
      // 字段类型是可延迟补充信息；失败不能影响查询结果或已有字段备注。
    }
  }
}

function scheduleDraft(editorId: string): void {
  if (!workspaceOpened.value) return;
  draftPendingEditors.add(editorId);
  draftGenerations.set(editorId, (draftGenerations.get(editorId) ?? 0) + 1);
  const previous = draftSaveTimers.get(editorId);
  if (previous !== undefined) window.clearTimeout(previous);
  draftSaveTimers.set(editorId, window.setTimeout(() => {
    draftSaveTimers.delete(editorId); void persistDraftById(editorId, false);
  }, 1_000));
}

function editorContent(tab: EditorTab): string {
  return monacoEditor.value?.getValue(tab.id) ?? tab.content;
}

async function persistDraftById(editorId: string, immediate: boolean, keepalive = false): Promise<boolean> {
  if (!workspaceOpened.value) return false;
  const tab = editors.tabs.find((item) => item.id === editorId); if (!tab || tab.mcpDiff) return false;
  const timer = draftSaveTimers.get(editorId);
  if (timer !== undefined) { window.clearTimeout(timer); draftSaveTimers.delete(editorId); }
  const workspaceId = rpc.activeWorkspaceId;
  const workspaceEpoch = draftWorkspaceEpoch;
  const generation = draftGenerations.get(editorId) ?? 0;
  const sqlText = editorContent(tab);
  if (immediate) editors.patch(editorId, { content: sqlText });
  const payload = { title: tab.title, sqlText,
    sortOrder: editors.tabs.findIndex((item) => item.id === editorId), fileName: tab.filePath,
    filePath: tab.filePath, fileReference: tab.fileReference ? JSON.stringify(tab.fileReference) : undefined, profileId: tab.connection?.id, dirty: tab.dirty, active: editors.activeId === editorId
  };
  const saveCurrent = async (): Promise<boolean> => {
    if (!workspaceOpened.value || draftWorkspaceEpoch !== workspaceEpoch
        || rpc.activeWorkspaceId !== workspaceId) return false;
    try {
      await rpc.saveEditorDraft(editorId, payload, keepalive);
      if (draftGenerations.get(editorId) === generation) draftPendingEditors.delete(editorId);
      return true;
    } catch (error) {
      if (immediate) reportError(error);
      return false;
    }
  };
  const previous = draftSaveQueues.get(editorId);
  const save = previous ? previous.catch(() => false).then(saveCurrent) : saveCurrent();
  draftSaveQueues.set(editorId, save);
  try {
    return await save;
  } finally {
    if (draftSaveQueues.get(editorId) === save) draftSaveQueues.delete(editorId);
  }
}

function flushDrafts(): void {
  for (const editorId of [...draftPendingEditors]) void persistDraftById(editorId, false, true);
}

async function newEditor(content = "", filePath?: string, title?: string, fileHandle?: FileSystemFileHandle,
                         inheritActiveConnection = true, explicitProfileId?: string): Promise<EditorTab | undefined> {
  await rpc.ensureOperational();
  const requestedProfileId = explicitProfileId && connections.current(explicitProfileId)
    ? explicitProfileId
    : inheritActiveConnection && editors.active?.connection && connections.current(editors.active.connection.id)
      ? editors.active.connection.id
      : undefined;
  let created: { id: string; title: string; connection?: EditorConnectionBinding; connectionState: EditorConnectionState };
  try {
    created = await rpc.request<{ id: string; title: string; connection?: EditorConnectionBinding; connectionState: EditorConnectionState }>(
      "editor.create",
      requestedProfileId ? { profileId: requestedProfileId } : {},
    );
  } catch (error) {
    if (!explicitProfileId) throw error;
    created = await rpc.request<{ id: string; title: string; connection?: EditorConnectionBinding; connectionState: EditorConnectionState }>(
      "editor.create",
      {},
    );
  }
  const tab: EditorTab = { id: created.id, title: title ?? created.title, content, filePath, fileHandle,
    dirty: Boolean(content && !filePath), transactionDirty: false, busy: false,
    executionPhase: "idle", transactionOperation: "idle",
    connection: created.connection, connectionState: created.connectionState ?? "unbound" };
  editors.add(tab);
  scheduleDraft(tab.id);
  if (tab.connection) void ensureCompletionForEditor(tab);
  return tab;
}

function editorConnectionNamespace(connection?: EditorConnectionBinding): string {
  if (!connection) return "";
  if (connection.providerId === "sqlite") return "main";
  return connection.settings.schema?.trim()
    || connection.settings.database?.trim()
    || connection.settings.catalog?.trim()
    || "";
}

async function handleMcpEditorOpenSql(data: {
  requestId?: string;
  connectionId?: string;
  namespace?: string;
  title?: string;
  sql?: string;
  mode?: string;
}): Promise<void> {
  const requestId = data.requestId?.trim() || "";
  const sql = typeof data.sql === "string" ? data.sql : "";
  if (!sql.trim()) {
    if (requestId) {
      await rpc.request("mcp.editorOpenReply", {
        requestId,
        opened: false,
        action: "none",
        editorId: "",
        title: "",
        message: "SQL 内容为空，未执行写入",
      }).catch(() => undefined);
    }
    return;
  }
  const title = data.title?.trim() || "MCP SQL";
  const connectionId = data.connectionId?.trim() || undefined;
  const namespace = data.namespace?.trim() || "";
  const mode = data.mode === "replace_active" ? "replace_active" : "new_tab";

  const targetSqlTab = mode === "replace_active" ? activeSqlTab.value : undefined;
  if (mode === "replace_active" && targetSqlTab) {
    const currentSql = monacoEditor.value?.getValue(targetSqlTab.id) ?? targetSqlTab.content;
    const replaced = monacoEditor.value?.replaceValueUndoable(sql, targetSqlTab.id);
    if (!replaced) {
      monacoEditor.value?.setValue(sql, targetSqlTab.id);
    }
    editors.patch(targetSqlTab.id, { content: sql, dirty: true });
    scheduleDraft(targetSqlTab.id);

    const existingDiffTab = targetSqlTab.mcpDiffTabId
      ? editors.tabs.find((item) => item.id === targetSqlTab.mcpDiffTabId && item.mcpDiff)
      : undefined;
    if (existingDiffTab?.mcpDiff) {
      editors.patch(existingDiffTab.id, {
        title: `${targetSqlTab.title} · MCP 变更`,
        mcpDiff: {
          ...existingDiffTab.mcpDiff,
          sourceTitle: targetSqlTab.title,
          modifiedSql: sql,
          appliedAt: Date.now(),
        },
      });
      editors.activeId = existingDiffTab.id;
    } else {
      const diffTabId = `mcp-diff-${crypto.randomUUID()}`;
      const diffTab: EditorTab = {
        id: diffTabId,
        title: `${targetSqlTab.title} · MCP 变更`,
        content: "",
        dirty: false,
        transactionDirty: false,
        busy: false,
        executionPhase: "idle",
        transactionOperation: "idle",
        connectionState: "unbound",
        mcpDiff: {
          sourceEditorId: targetSqlTab.id,
          sourceTitle: targetSqlTab.title,
          originalSql: currentSql,
          modifiedSql: sql,
          appliedAt: Date.now(),
        },
      };
      const sourceIndex = editors.tabs.findIndex((item) => item.id === targetSqlTab.id);
      if (sourceIndex >= 0) {
        editors.tabs.splice(sourceIndex + 1, 0, diffTab);
      } else {
        editors.tabs.push(diffTab);
      }
      editors.patch(targetSqlTab.id, { mcpDiffTabId: diffTabId });
      editors.activeId = diffTabId;
    }

    const message = `已更新 SQL 标签「${targetSqlTab.title}」并打开独立对比标签（未自动执行）`;
    notify.info(message, { title: "MCP 已更新当前 SQL", persist: true, read: false });
    if (requestId) {
      await rpc.request("mcp.editorOpenReply", {
        requestId,
        opened: true,
        action: "replaced_active_tab",
        editorId: targetSqlTab.id,
        title: targetSqlTab.title,
        message,
      }).catch(() => undefined);
    }
    return;
  }

  const tab = await newEditor(sql, undefined, title, undefined, false, connectionId);
  if (!tab) {
    if (requestId) {
      await rpc.request("mcp.editorOpenReply", {
        requestId,
        opened: false,
        action: "none",
        editorId: "",
        title: "",
        message: "创建 SQL 草稿标签失败",
      }).catch(() => undefined);
    }
    return;
  }
  const suffix = namespace ? `（建议命名空间：${namespace}）` : "";
  const message = `已从 MCP 创建 SQL 草稿「${tab.title}」，未自动执行${suffix}`;
  notify.info(message, { title: "MCP SQL 草稿已打开", persist: true, read: false });
  if (requestId) {
    await rpc.request("mcp.editorOpenReply", {
      requestId,
      opened: true,
      action: "created_draft_tab",
      editorId: tab.id,
      title: tab.title,
      message,
    }).catch(() => undefined);
  }
}

function focusMcpDiffTab(diffTabId: string): void {
  if (editors.tabs.some((item) => item.id === diffTabId)) {
    editors.activeId = diffTabId;
  }
}

function focusMcpDiffSource(diffTabId: string): void {
  const diffTab = editors.tabs.find((item) => item.id === diffTabId);
  const sourceId = diffTab?.mcpDiff?.sourceEditorId;
  if (sourceId && editors.tabs.some((item) => item.id === sourceId)) {
    editors.activeId = sourceId;
  }
}

function revertMcpDiff(diffTabId: string): void {
  const diffTab = editors.tabs.find((item) => item.id === diffTabId);
  const diff = diffTab?.mcpDiff;
  if (!diff) return;
  const sourceTab = editors.tabs.find((item) => item.id === diff.sourceEditorId);
  if (sourceTab) {
    const replaced = monacoEditor.value?.replaceValueUndoable(diff.originalSql, sourceTab.id);
    if (!replaced) {
      monacoEditor.value?.setValue(diff.originalSql, sourceTab.id);
    }
    editors.patch(sourceTab.id, { content: diff.originalSql, dirty: true, mcpDiffTabId: undefined });
    scheduleDraft(sourceTab.id);
  }
  editors.remove(diffTabId);
  if (sourceTab) {
    editors.activeId = sourceTab.id;
  }
  notify.success(`已恢复「${diff.sourceTitle}」原稿（可按 ⇧⌘Z 重做）`);
}

function acceptMcpDiff(diffTabId: string): void {
  const diffTab = editors.tabs.find((item) => item.id === diffTabId);
  const diff = diffTab?.mcpDiff;
  if (!diff) return;
  const sourceTab = editors.tabs.find((item) => item.id === diff.sourceEditorId);
  if (sourceTab) {
    editors.patch(sourceTab.id, { mcpDiffTabId: undefined });
  }
  editors.remove(diffTabId);
  if (sourceTab) {
    editors.activeId = sourceTab.id;
  }
  notify.success(`已保留「${diff.sourceTitle}」的 MCP 修改`);
}

function updateMcpDiffModifiedSql(diffTabId: string, nextSql: string): void {
  const diffTab = editors.tabs.find((item) => item.id === diffTabId);
  const diff = diffTab?.mcpDiff;
  if (!diff || diff.modifiedSql === nextSql) return;
  editors.patch(diffTabId, {
    mcpDiff: { ...diff, modifiedSql: nextSql },
  });
  const sourceTab = editors.tabs.find((item) => item.id === diff.sourceEditorId);
  if (sourceTab) {
    const replaced = monacoEditor.value?.replaceValueUndoable(nextSql, sourceTab.id);
    if (!replaced) {
      monacoEditor.value?.setValue(nextSql, sourceTab.id);
    }
    editors.patch(sourceTab.id, { content: nextSql, dirty: true });
    scheduleDraft(sourceTab.id);
  }
}

async function handleMcpEditorCaptureRequest(requestId: string): Promise<void> {
  const tab = activeSqlTab.value;
  if (!tab) {
    await rpc.request("mcp.editorContextReply", {
      requestId,
      available: false,
      message: "当前工作空间没有激活的 SQL 编辑标签",
    }).catch(() => undefined);
    return;
  }
  const captured = monacoEditor.value?.captureEditorContext(tab.id);
  const fullSql = captured ? captured.fullSql : editorContent(tab);
  const selectedSql = captured ? captured.selectedSql : "";
  const cursorOffset = captured ? captured.cursorOffset : 0;
  const currentStatementSql = extractCurrentSqlStatement(fullSql, cursorOffset);
  await rpc.request("mcp.editorContextReply", {
    requestId,
    available: true,
    editorId: tab.id,
    title: tab.title,
    connectionId: tab.connection?.id ?? "",
    namespace: editorConnectionNamespace(tab.connection),
    fullSql,
    selectedSql,
    currentStatementSql,
    cursorOffset,
    message: "",
  }).catch(() => undefined);
}

function markEditorDirty(change?: { editorId: string; content: string }): void {
  const tab = change?.editorId
    ? editors.tabs.find((item) => item.id === change.editorId)
    : editors.active;
  if (!tab) return;
  const content = change?.content ?? editorContent(tab);
  editors.patch(tab.id, { content, dirty: true }); scheduleDraft(tab.id);
  void nextTick().then(() => syncResultHighlight());
}
function runEditorSelectionAction(action: SqlEditorSelectionAction): void {
  if (!canEditSelection.value) return;
  monacoEditor.value?.runSelectionAction(action);
}
function requestSqlTransform(mode: "format" | "compact"): void {
  if (!canTransformSql.value) return;
  void transformActiveSql(mode).catch(reportError);
}
async function transformActiveSql(mode: "format" | "compact"): Promise<void> {
  const tab = editors.active;
  if (!tab) return;
  if (!tab.connection) { notify.toastWarning("请先为当前编辑标签选择数据库链接"); return; }
  const target = monacoEditor.value?.captureSqlTransformTarget(tab.id);
  if (!target) return;
  const result = await rpc.request<{ text: string }>(`sql.${mode}`, {
    editorId: tab.id,
    text: target.text,
  });
  const applied = monacoEditor.value?.applySqlTransform(target, result.text) ?? "missing";
  if (applied === "stale" || applied === "missing") {
    notify.toastWarning("SQL 内容已发生变化，请重试");
    return;
  }
  if (applied === "unchanged") return;
  editors.patch(tab.id, { dirty: true });
  scheduleDraft(tab.id);
}
function toggleResultEdit(): void {
  const tab = editors.active;
  const execution = activeExecution.value;
  const result = activeResult.value;
  if (!tab || !execution || !result || !canToggleResultEdit.value) return;
  if (resultEditUnlocked.value && activeResultEditSession.value
      && resultEdits.operations(activeResultEditSession.value).length > 0) {
    notify.toastWarning("仍有未应用的修改，请先应用或撤销后再退出编辑模式");
    return;
  }
  resultEdits.setUnlocked(tab.id, execution.executionId, result.resultIndex, !resultEditUnlocked.value);
}
async function postActiveResultChanges(): Promise<void> {
  const session = activeResultEditSession.value;
  if (!session || !canPostResultChanges.value) return;
  try {
    await postResultEditSession(session);
  } catch (error) {
    app.status = "应用结果更改失败";
    const details = (error as { details?: { operationId?: string; columnIndex?: number } }).details;
    if (details?.operationId) resultEdits.setOperationError(session.editorId, session.executionId,
      session.resultIndex, details.operationId, details.columnIndex, message(error));
    notify.error(message(error));
  }
}
async function postResultEditSession(session: ResultEditSession): Promise<void> {
  if (queries.execution(session.editorId, session.executionId)?.historical) {
    throw new Error("原查询结果已释放，不能应用快照中的草稿，请重新执行查询");
  }
  const operations = resultEdits.operations(session);
  if (!operations.length) return;
  const clientRowIds = new Map(operations.map((operation) => [operation.operationId, operation.rowId]));
  await rpc.ensureOperational();
  const response = await rpc.request<{
    appliedOperationIds: string[];
    hiddenOperationIds?: string[];
    rowPatches: Array<{ operationId: string; kind: "update" | "insert" | "delete";
      rowIndex: number; rowId: string; row: Array<string | null> }>;
  }>("query.applyChanges", {
    editorId: session.editorId,
    executionId: session.executionId,
    resultIndex: session.resultIndex,
    operations: operations.map(({ sequence: _sequence, ...operation }) => operation)
  }, 30_000);
  queries.applyResultPatches(session.editorId, session.resultIndex, response.rowPatches.map((patch) => ({
    ...patch, clientRowId: clientRowIds.get(patch.operationId)
  })), session.executionId);
  resultEdits.markPosted(session.editorId, session.executionId, session.resultIndex,
    response.appliedOperationIds);
  editors.patch(session.editorId, {
    transactionDirty: true, transactionState: "active", resultChangesDirty: true
  });
  app.status = response.hiddenOperationIds?.length
    ? `${response.hiddenOperationIds.length} 项更改已写入事务，但不再符合原查询条件`
    : "结果更改已应用，等待提交或回滚事务";
}
async function postEditorPendingChanges(editorId: string): Promise<void> {
  const sessions = Object.values(resultEdits.sessions)
    .filter((session) => session.editorId === editorId && resultEdits.operations(session).length > 0);
  if (sessions.some(session => queries.execution(editorId, session.executionId)?.historical)) {
    throw new Error("存在已过期结果的本地草稿，请先复制或放弃草稿后重新执行查询");
  }
  for (const session of sessions) await postResultEditSession(session);
}
function restoreResultEditValues(editorId: string, mode: "confirmed" | "original"): void {
  const byResult = new Map<string, Array<{ rowIndex: number; columnIndex: number; value: string | null }>>();
  for (const cell of resultEdits.restoreWithExecution(editorId, mode)) {
    const key = `${cell.executionId}:${cell.resultIndex}`;
    const cells = byResult.get(key) ?? [];
    cells.push(cell);
    byResult.set(key, cells);
  }
  for (const [key, cells] of byResult) {
    const [executionId, rawResultIndex] = key.split(":");
    queries.updateCells(editorId, Number(rawResultIndex), cells, executionId);
  }
}
async function resultChangesActionForExecution(editorId: string): Promise<"apply" | "ignore" | "cancel"> {
  return new Promise((resolve) => {
    let settled = false;
    const choose = (action: "apply" | "ignore" | "cancel"): void => {
      if (settled) return;
      settled = true;
      resolve(action);
      ElMessageBox.close();
    };
    void ElMessageBox({ closeIcon: CloseIcon,
      title: "未应用的数据修改",
      message: h("div", { class: "result-transaction-decision" }, [
        h("p", "似乎还有数据修改后没有应用，请先确认"),
        h("p", { class: "result-transaction-decision__hint" },
          `${resultEdits.pendingOperationCount(editorId)} 项修改尚未应用；应用只会写入当前事务，不会提交事务。`),
        h("div", { class: "result-transaction-decision__actions" }, [
          h(ElButton, { type: "primary", onClick: () => choose("apply") }, () => "应用"),
          h(ElButton, { type: "warning", onClick: () => choose("ignore") }, () => "忽略"),
          h(ElButton, { onClick: () => choose("cancel") }, () => "取消")
        ])
      ]),
      type: "warning",
      showConfirmButton: false,
      showCancelButton: false,
      showClose: false,
      closeOnClickModal: false,
      closeOnPressEscape: false
    }).catch(() => choose("cancel"));
  });
}

async function discardEditorPendingChanges(editorId: string): Promise<void> {
  const discarded = resultEdits.discardPending(editorId);
  const cellsByResult = new Map<string, Array<{ rowIndex: number; columnIndex: number; value: string | null }>>();
  for (const cell of discarded.cells) {
    const key = `${cell.executionId}:${cell.resultIndex}`;
    const cells = cellsByResult.get(key) ?? [];
    cells.push({ rowIndex: cell.rowIndex, columnIndex: cell.columnIndex, value: cell.value });
    cellsByResult.set(key, cells);
  }
  for (const [key, cells] of cellsByResult) {
    const [executionId, rawResultIndex] = key.split(":");
    queries.updateCells(editorId, Number(rawResultIndex), cells, executionId);
  }
  for (const insert of discarded.inserts) queries.removeRowById(editorId, insert.resultIndex, insert.rowId, insert.executionId);
  await flushResultTokenCleanup();
}

function toggleAutoRefresh(): void {
  if (autoRefreshState.value) {
    stopAutoRefresh();
    return;
  }
  const tab = editors.active;
  const execution = activeExecution.value;
  const result = activeResult.value;
  if (!tab || !execution || !result || !canStartAutoRefresh.value) return;
  autoRefreshEpoch += 1;
  autoRefreshState.value = {
    editorId: tab.id,
    executionId: execution.executionId,
    resultIndex: result.resultIndex,
    sql: result.sql,
    sourceStartOffset: result.sourceStartOffset ?? 0,
    refreshing: false,
    epoch: autoRefreshEpoch
  };
  scheduleAutoRefresh();
  app.status = `定时刷新已开启 · 每 ${settings.autoRefreshIntervalSeconds} 秒`;
}

function clearAutoRefreshTimer(): void {
  if (autoRefreshTimer !== undefined) window.clearTimeout(autoRefreshTimer);
  autoRefreshTimer = undefined;
}

function stopAutoRefresh(reason?: string, shouldNotify = false): void {
  if (!autoRefreshState.value) return;
  clearAutoRefreshTimer();
  autoRefreshEpoch += 1;
  autoRefreshState.value = undefined;
  app.status = reason ? `定时刷新已停止 · ${reason}` : "定时刷新已关闭";
  if (reason && shouldNotify) notify.warning(`定时刷新已停止：${reason}`, { title: "定时刷新已停止" });
}

function scheduleAutoRefresh(): void {
  clearAutoRefreshTimer();
  const state = autoRefreshState.value;
  if (!state || state.refreshing) return;
  autoRefreshTimer = window.setTimeout(() => {
    autoRefreshTimer = undefined;
    void runAutoRefresh(state.epoch);
  }, settings.autoRefreshIntervalSeconds * 1_000);
}

function autoRefreshMatchesActiveResult(): boolean {
  const state = autoRefreshState.value;
  if (!state || editors.activeId !== state.editorId || activeExecution.value?.executionId !== state.executionId) return false;
  if (!activeResult.value) return state.refreshing;
  return activeResult.value.resultIndex === state.resultIndex;
}

async function runAutoRefresh(epoch: number): Promise<void> {
  const state = autoRefreshState.value;
  if (!state || state.epoch !== epoch) return;
  if (!autoRefreshMatchesActiveResult()) {
    stopAutoRefresh("已切换结果页签", true);
    return;
  }
  const tab = editors.tabs.find((item) => item.id === state.editorId);
  if (!tab || !tab.connection || app.transportState !== "ready"
      || tab.connectionState === "unbound" || tab.connectionState === "unavailable"
      || tab.connectionState === "credentials-required") {
    stopAutoRefresh("数据库连接已不可用", true);
    return;
  }
  if (resultEdits.hasChanges(tab.id) || tab.resultChangesDirty) {
    stopAutoRefresh("结果存在待应用的修改", true);
    return;
  }
  if (tab.busy || resultLoading.value) {
    scheduleAutoRefresh();
    return;
  }
  state.refreshing = true;
  clearAutoRefreshTimer();
  const timelineSession = beginExecutionTimeline(tab.id);
  editors.patch(tab.id, { busy: true, activeExecutionId: undefined,
    executionStartedAt: Date.now(), executionPhase: "starting", executionTimelineStage: "thinking" });
  app.status = "正在定时刷新…";
  try {
    await rpc.ensureOperational();
    const response = await rpc.request<{ executionId: string }>("query.execute", {
      editorId: tab.id,
      text: monacoEditor.value?.getValue(tab.id) ?? tab.content,
      selectedText: state.sql,
      cursorOffset: 0,
      selectionStartOffset: state.sourceStartOffset,
      scope: "current",
      stopOnError: true,
      resultPresentation: "replace"
    });
    if (!bindExecutionTimelineExecution(tab.id, timelineSession.attemptId, response.executionId)) return;
    const currentState = autoRefreshState.value;
    if (currentState?.epoch === epoch) {
      currentState.executionId = response.executionId;
      currentState.resultIndex = 0;
    }
    resultEdits.finishEditor(tab.id);
    editors.patch(tab.id, { resultChangesDirty: false });
    queries.start(tab.id, response.executionId, "replace");
    if (queries.execution(tab.id, response.executionId)?.busy) {
      executionNotifications.start({ editorId: tab.id, executionId: response.executionId,
        startedAt: tab.executionStartedAt, editorTitle: tab.title });
    }
    if (editors.activeId === tab.id) activeResultIndex.value = response.executionId;
    const currentTab = editors.tabs.find((item) => item.id === tab.id);
    if (currentTab?.busy && !isCancellationOrAbortPhase(currentTab.executionPhase)) {
      editors.patch(tab.id, { activeExecutionId: response.executionId, executionPhase: "running" });
      queueExecutionTimelineStages(tab.id, response.executionId, timelineSession.attemptId);
    }
  } catch (error) {
    const currentTab = editors.tabs.find((item) => item.id === tab.id);
    const ownsTimelineSession = executionTimelineSessions.get(tab.id)?.attemptId === timelineSession.attemptId;
    if (!currentTab?.activeExecutionId && ownsTimelineSession) {
      clearExecutionTimelineSession(tab.id, timelineSession.attemptId);
      editors.patch(tab.id, { busy: false, activeExecutionId: undefined,
        executionStartedAt: undefined, executionPhase: "idle", executionTimelineStage: undefined });
    }
    if (autoRefreshState.value?.epoch === epoch) stopAutoRefresh("执行失败", true);
    reportError(error);
  }
}

type EditorExecutionScope = "current" | "script" | "current-new-tab" | "explain";

function executeFromEditor(scope: EditorExecutionScope, selectedText: string, cursorOffset: number,
                           selectionStartOffset = 0): void {
  if (scope === "explain") {
    if (canExplain.value) void executeActive("current", selectedText, cursorOffset, false, "append", selectionStartOffset, true);
    return;
  }
  if (scope === "current-new-tab") {
    void executeCurrentInNewTab(selectedText, cursorOffset, selectionStartOffset);
    return;
  }
  void executeActive(scope, selectedText, cursorOffset, false, "replace", selectionStartOffset);
}
function triggerEditorExecution(scope: EditorExecutionScope): void {
  if (!canExecute.value) return;
  if (scope === "explain" && !canExplain.value) return;
  if (typeof monacoEditor.value?.triggerExecute === "function") {
    monacoEditor.value.triggerExecute(scope);
    return;
  }
  if (scope === "explain") void executeActive("current", "", 0, false, "append", 0, true);
  else if (scope === "current-new-tab") void executeCurrentInNewTab();
  else void executeActive(scope);
}
function executeCommand(command: string): void {
  if (command === "explain") triggerEditorExecution("explain");
  if (command === "current" || command === "script") triggerEditorExecution(command);
  if (command === "current-new-tab") triggerEditorExecution(command);
}
async function executeCurrentInNewTab(selectedText = "", cursorOffset = 0, selectionStartOffset = 0): Promise<void> {
  const source = editors.active;
  if (!source || source.busy || resultLoading.value?.editorId === source.id) return;
  if (!source.connection || source.connectionState === "unbound") {
    notify.toastWarning(source.connection ? "原数据库链接已不可用，请重新选择链接" : "请先为当前编辑标签选择数据库链接");
    return;
  }
  try {
    await rpc.ensureOperational();
    if (!await ensureEditorCredentials(source)) return;
    await executeActive("current", selectedText, cursorOffset, false, "append", selectionStartOffset);
  } catch (error) {
    notify.error(message(error));
  }
}
async function executeActive(scope: "current" | "script", selectedText = "", cursorOffset = 0,
                             recoveryRetried = false, presentation: "replace" | "append" = "replace",
                             selectionStartOffset = 0, explain = false): Promise<void> {
  const tab = editors.active;
  if (!tab || tab.busy || resultLoading.value?.editorId === tab.id) return;
  if (!tab.connection || tab.connectionState === "unbound") {
    notify.toastWarning(tab.connection ? "原数据库链接已不可用，请重新选择链接" : "请先为当前编辑标签选择数据库链接");
    return;
  }
  const requestFailureId = executionRequestFailureKey(tab.id);
  executionAttention.clearExecution(tab.id, requestFailureId);
  let executionAttempted = false;
  let timelineSession: ExecutionTimelineSession | undefined;
  try {
    await rpc.ensureOperational();
    if (!await ensureEditorCredentials(tab)) return;
    if (presentation === "replace" && resultEdits.hasPending(tab.id)) {
      if (resultExecutionDecisionPending.value) return;
      resultExecutionDecisionPending.value = true;
      try {
        const action = await resultChangesActionForExecution(tab.id);
        if (action === "cancel") return;
        if (action === "apply") await postEditorPendingChanges(tab.id);
        else await discardEditorPendingChanges(tab.id);
      } finally {
        resultExecutionDecisionPending.value = false;
      }
    }
    timelineSession = beginExecutionTimeline(tab.id);
    editors.patch(tab.id, { busy: true, activeExecutionId: undefined,
      executionStartedAt: Date.now(), executionPhase: "starting", executionTimelineStage: "thinking" }); app.status = "正在执行…";
    executionAttempted = true;
    const response = await rpc.request<{ executionId: string }>(explain ? "query.explain" : "query.execute", {
      editorId: tab.id, text: monacoEditor.value?.getValue(tab.id) ?? tab.content,
      selectedText, cursorOffset, selectionStartOffset, scope,
      stopOnError: !settings.continueOnError, resultPresentation: presentation
    });
    if (!bindExecutionTimelineExecution(tab.id, timelineSession.attemptId, response.executionId)) return;
    if (presentation === "replace") {
      resultEdits.finishEditor(tab.id);
      editors.patch(tab.id, { resultChangesDirty: false });
    }
    queries.start(tab.id, response.executionId, presentation, explain ? "execution-plan" : "data");
    if (queries.execution(tab.id, response.executionId)?.busy) {
      executionNotifications.start({ editorId: tab.id, executionId: response.executionId,
        startedAt: tab.executionStartedAt, editorTitle: tab.title });
    }
    if (editors.activeId === tab.id) activeResultIndex.value = response.executionId;
    const current = editors.tabs.find((item) => item.id === tab.id);
    if (current?.busy && !isCancellationOrAbortPhase(current.executionPhase)) {
      editors.patch(tab.id, { activeExecutionId: response.executionId, executionPhase: "running" });
      queueExecutionTimelineStages(tab.id, response.executionId, timelineSession.attemptId);
    }
  } catch (error) {
    const current = editors.tabs.find((item) => item.id === tab.id);
    const ownsTimelineSession = !timelineSession
      || executionTimelineSessions.get(tab.id)?.attemptId === timelineSession.attemptId;
    if (!current?.activeExecutionId && ownsTimelineSession) {
      clearExecutionTimelineSession(tab.id, timelineSession?.attemptId);
      editors.patch(tab.id, { busy: false, activeExecutionId: undefined,
        executionStartedAt: undefined, executionPhase: "idle", executionTimelineStage: undefined });
    }
    if ((error as { code?: string }).code === "WORKSPACE_RECOVERED_RETRY_REQUIRED" && !recoveryRetried) {
      if (editors.activeId !== tab.id) return;
      await executeActive(scope, selectedText, cursorOffset, true, presentation, selectionStartOffset, explain);
      return;
    }
    if ((error as { code?: string }).code === "RISK_REEXECUTION_REQUIRED") {
      notify.toastWarning("当前语句未包含 WHERE，可能影响大量数据；请再次执行以继续");
      return;
    }
    if (executionAttempted && current) {
      if (editors.activeId === tab.id) executionAttention.clearExecution(tab.id, requestFailureId);
      else executionAttention.markUnread(tab.id, requestFailureId, "error");
    }
    notify.error(message(error));
  }
}
async function ensureEditorCredentials(tab: EditorTab): Promise<boolean> {
  if (tab.connectionState !== "credentials-required") return true;
  const password = await requestConnectionPassword();
  if (!password || !tab.connection) return false;
  const response = await rpc.request<{ connection: EditorConnectionBinding; connectionState: EditorConnectionState }>(
    "editor.bind", { editorId: tab.id, profileId: tab.connection.id, password: password.password,
      rememberPassword: password.remember, transactionAction: "" }, 60_000);
  editors.patch(tab.id, { connection: response.connection, connectionState: response.connectionState });
  scheduleDraft(tab.id);
  return true;
}
let forceAbortConfirming = false;
async function confirmForceAbortExecution(): Promise<boolean> {
  if (forceAbortConfirming) return false;
  forceAbortConfirming = true;
  try {
    await ElMessageBox.confirm(
      "常规取消失败，当前会话存在未提交事务。强制断开会立即关闭当前数据库连接并中止执行，可能导致未提交的修改全部丢失。是否继续？",
      "强制断开 JDBC 连接",
      {
        closeIcon: CloseIcon,
        type: "error",
        confirmButtonText: "强制断开",
        cancelButtonText: "取消",
        confirmButtonClass: "el-button--danger",
        dangerouslyUseHTMLString: false
      }
    );
    return true;
  } catch {
    return false;
  } finally {
    forceAbortConfirming = false;
  }
}
interface CancelTargetOps {
  editorId: string;
  executionId: string;
  phase: CancellationPhase;
  throwOnNotCancelled: boolean;
  setPhase(next: ActiveCancellationPhase): void;
  beforeSoftCancel?(): void;
  onSoftCancelError?(): void;
}
async function runForceAbortTarget(target: CancelTargetOps): Promise<void> {
  const confirmed = await confirmForceAbortExecution();
  if (!confirmed || target.phase !== "force-abort-required") return;
  target.setPhase("aborting");
  try {
    await rpc.ensureOperational();
    const response = await rpc.request<QueryCancelResponse>("query.cancel", {
      editorId: target.editorId, executionId: target.executionId, force: true
    });
    if (response.alreadyCompleted || response.aborted === false) target.setPhase("running");
  } catch (error) {
    target.setPhase("force-abort-required");
    notify.error(message(error));
  }
}
async function runSoftCancelTarget(target: CancelTargetOps): Promise<void> {
  target.beforeSoftCancel?.();
  target.setPhase("cancelling");
  try {
    await rpc.ensureOperational();
    const response = await rpc.request<QueryCancelResponse>("query.cancel", {
      editorId: target.editorId, executionId: target.executionId
    });
    if (response.requiresForceAbort) {
      target.setPhase("force-abort-required");
      notify.warning(response.message
        || "数据库取消执行失败，当前会话存在未提交事务；请点击工具栏“强制断开”并确认。");
      return;
    }
    if (response.aborted) return;
    if (target.throwOnNotCancelled && !response.cancelled) throw new Error("当前执行已经结束或无法取消");
  } catch (error) {
    target.setPhase("running");
    target.onSoftCancelError?.();
    notify.error(message(error));
  }
}
async function cancelActive(): Promise<void> {
  const loading = activeResultLoading.value;
  if (loading) {
    if (loading.phase !== "running" && loading.phase !== "force-abort-required") return;
    const loadingTarget: CancelTargetOps = {
      editorId: loading.editorId,
      executionId: loading.executionId,
      get phase() { return resultLoading.value?.executionId === loading.executionId ? resultLoading.value.phase : "idle"; },
      throwOnNotCancelled: false,
      setPhase(next) {
        const current = resultLoading.value;
        if (!current || current.executionId !== loading.executionId) return;
        if (next === "aborting" && current.phase !== "force-abort-required") return;
        if (next === "running" && current.phase !== "cancelling" && current.phase !== "aborting") return;
        resultLoading.value = { ...current, phase: next,
          cancelRequested: next === "cancelling" || next === "aborting" };
      }
    };
    if (loading.phase === "force-abort-required") await runForceAbortTarget(loadingTarget);
    else await runSoftCancelTarget(loadingTarget);
    return;
  }
  const tab = editors.active;
  if (!tab?.busy || !tab.activeExecutionId
      || (tab.executionPhase !== "running" && tab.executionPhase !== "force-abort-required")) return;
  const executionId = tab.activeExecutionId;
  const currentTab = () => editors.tabs.find((item) => item.id === tab.id);
  const editorTarget: CancelTargetOps = {
    editorId: tab.id,
    executionId,
    get phase() {
      const current = currentTab();
      return current?.busy && current.activeExecutionId === executionId ? current.executionPhase : "idle";
    },
    throwOnNotCancelled: true,
    setPhase(next) {
      const current = currentTab();
      if (!current?.busy || current.activeExecutionId !== executionId) return;
      if (next === "aborting" && current.executionPhase !== "force-abort-required") return;
      if (next === "running" && current.executionPhase !== "cancelling" && current.executionPhase !== "aborting") return;
      editors.patch(tab.id, { executionPhase: next });
    },
    beforeSoftCancel() { clearExecutionTimelineStageTimer(tab.id); },
    onSoftCancelError() {
      const current = currentTab();
      if (!current?.busy || current.activeExecutionId !== executionId) return;
      const timelineSession = executionTimelineSessions.get(tab.id);
      if (timelineSession?.executionId === executionId) {
        advanceExecutionTimelineQueue(tab.id, timelineSession.attemptId, executionId);
      }
    }
  };
  if (tab.executionPhase === "force-abort-required") await runForceAbortTarget(editorTarget);
  else await runSoftCancelTarget(editorTarget);
}
async function commitActive(): Promise<void> {
  const tab = editors.active;
  if (!tab?.connection || !canOperateTransaction.value) return;
  if (resultEdits.hasPending(tab.id)) {
    notify.toastWarning("结果中有尚未应用的本地草稿，请先点击“应用更改”");
    return;
  }
  editors.patch(tab.id, { transactionOperation: "committing" });
  try {
    await rpc.ensureOperational();
    const response = await rpc.request<{ dirty: boolean; message: string }>("transaction.commit", { editorId: tab.id });
    resultEdits.finishEditor(tab.id);
    editors.patch(tab.id, { transactionDirty: response.dirty, resultChangesDirty: false,
      transactionState: response.dirty ? "active" : "none" });
    app.status = response.message;
  } catch (error) {
    notify.error(message(error));
  } finally {
    editors.patch(tab.id, { transactionOperation: "idle" });
  }
}
async function rollbackActive(): Promise<void> {
  const tab = editors.active;
  if (!tab?.connection || !canOperateTransaction.value) return;
  editors.patch(tab.id, { transactionOperation: "rolling-back" });
  try {
    await rpc.ensureOperational();
    const response = await rpc.request<{ dirty: boolean; message: string;
      resultSnapshots?: Array<{ executionId: string; resultIndex: number; rows: Array<Array<string | null>>; rowIds: string[] }> }>(
      "transaction.rollback", { editorId: tab.id });
    if (response.resultSnapshots?.length) for (const snapshot of response.resultSnapshots) {
      queries.replaceResultSnapshot(tab.id, snapshot.resultIndex, snapshot.rows, snapshot.rowIds, snapshot.executionId);
    } else restoreResultEditValues(tab.id, "original");
    resultEdits.finishEditor(tab.id);
    editors.patch(tab.id, { transactionDirty: response.dirty, resultChangesDirty: false,
      transactionState: response.dirty ? "active" : "none" });
    app.status = response.message;
  } catch (error) {
    notify.error(message(error));
  } finally {
    editors.patch(tab.id, { transactionOperation: "idle" });
  }
}

interface ResultPageResponse {
  executionId?: string;
  resultIndex: number;
  offset: number;
  rows: Array<Array<string | null>>;
  rowIds?: string[];
  hasMore: boolean;
  nextOffset: number;
  cancelled?: boolean;
}

async function loadNextResultPage(): Promise<void> {
  const result = activeResult.value;
  if (result) await loadResultRows(result.resultIndex, result.rows.length, false);
}

async function loadAllResultRows(): Promise<void> {
  const result = activeResult.value;
  if (result) await loadResultRows(result.resultIndex, result.rows.length, true);
}

function resultLoadTooltip(mode: "next" | "all"): string {
  if (!activeResult.value?.columns.length) return "暂无可加载的查询结果";
  if (activeExecution.value?.historical) return "断线前快照不能继续加载数据";
  if (app.transportState !== "ready") return "事件通道恢复后才能加载数据";
  if (resultReloadRequired.has(activeResultReloadKey() ?? "")) return "事件通道已断开，请重新执行查询";
  if (activeExecution.value?.busy || !activeResult.value.complete) return "查询尚未完成";
  if (resultLoading.value) return resultLoading.value.mode === "next" ? "正在加载下一页数据…" : "正在获取全部数据…";
  if (!activeResult.value.truncated) return "已获取全部数据";
  return mode === "next"
    ? `下一页数据 · 最多 ${settings.maxResultRows} 行；建议查询包含稳定的 ORDER BY`
    : "获取全部数据；保持一次查询持续读取，建议包含稳定的 ORDER BY";
}

async function loadResultRows(resultIndex: number, initialOffset: number, all: boolean): Promise<void> {
  const tab = editors.active;
  const resultExecutionId = activeExecution.value?.executionId;
  if (!tab || !resultExecutionId || resultLoading.value || activeExecution.value?.historical
      || resultReloadRequired.has(resultReloadKey(tab.id, resultExecutionId, resultIndex))) return;
  const mode = all ? "all" : "next";
  const executionId = crypto.randomUUID();
  const loading: ResultLoadingState = {
    editorId: tab.id, resultIndex, resultExecutionId, mode, executionId, phase: "starting", cancelRequested: false
  };
  resultLoading.value = loading;
  let offset = initialOffset;
  const limit = settings.maxResultRows;
  try {
    await rpc.ensureOperational();
    if (resultLoading.value?.executionId !== executionId || resultLoading.value.cancelRequested) return;
    if (all) {
      const completion = new Promise<void>((resolve, reject) => {
        pendingLoadAll.set(executionId, { resolve, reject });
      });
      await rpc.request("query.loadAll", {
        editorId: tab.id, resultIndex, offset, executionId, resultExecutionId,
        batchRows: settings.streamBatchRows
      }, 120_000);
      await completion;
      return;
    }
    do {
      if (resultLoading.value?.executionId !== executionId || resultLoading.value.cancelRequested) break;
      const page = await rpc.request<ResultPageResponse>("query.fetchRows", {
        editorId: tab.id, resultIndex, offset, limit, executionId, resultExecutionId
      }, 120_000);
      const current = resultLoading.value;
      if (!current || current.executionId !== executionId) break;
      if (page.cancelled) {
        resultLoading.value = { ...current, phase: "cancelling", cancelRequested: true };
        app.status = `数据加载已取消 · 已保留 ${offset} 行`;
        break;
      }
      if (page.rows.length) queries.appendRows(tab.id, resultIndex, page.rows, resultExecutionId, page.rowIds);
      queries.completeResult(tab.id, resultIndex, { truncated: page.hasMore }, resultExecutionId);
      offset = page.nextOffset;
      app.status = page.hasMore ? `已加载 ${offset} 行` : `已获取全部 ${offset} 行`;
      if (current.cancelRequested) {
        app.status = `数据加载已取消 · 已保留 ${offset} 行`;
        break;
      }
      if (!all || !page.hasMore || page.rows.length === 0) break;
      await nextTick();
    } while (!resultLoading.value?.cancelRequested);
  } catch (error) {
    const current = resultLoading.value;
    if (all && current?.executionId === executionId && !current.cancelRequested) {
      resultLoading.value = { ...current, phase: "cancelling", cancelRequested: true };
      void rpc.request("query.cancel", { editorId: tab.id, executionId }).catch(() => { });
    }
    if (!current?.cancelRequested) reportError(error);
  } finally {
    pendingLoadAll.delete(executionId);
    if (resultLoading.value?.executionId === executionId) resultLoading.value = undefined;
  }
}

function selectTool(tool: "objects" | "connections" | "files"): void {
  if (activeTool.value === tool && panelVisible.value) {
    panelOpen.value = false;
    return;
  }
  expandTool(tool);
}
function openConnectionManager(): void { expandTool("connections"); }
function expandTool(tool: "objects" | "connections" | "files"): void {
  activeTool.value = tool;
  const wasUnmounted = !panelOpen.value;
  panelOpen.value = true;
  const restoreWidth = (): void => {
    if (numericPanelWidth(leftWidth.value) <= 0) leftWidth.value = lastLeftWidth.value;
  };
  if (wasUnmounted) void nextTick(restoreWidth); else restoreWidth();
}
function numericPanelWidth(value: string | number): number {
  return typeof value === "number" ? value : Number.parseFloat(value) || 0;
}
function openCreateProfile(environmentId: string): void {
  editingProfile.value = undefined; profileEnvironmentId.value = environmentId; connectionDialog.value = true;
}
function openEditProfile(profile: SavedProfile): void {
  editingProfile.value = profile; profileEnvironmentId.value = profile.environmentId; connectionDialog.value = true;
}
async function profileSaved(profile: SavedProfile): Promise<void> {
  connections.upsert(profile);
  await refreshConnectionCatalog();
  void ensureCompletionForProfile(connections.current(profile.id) ?? profile);
}

function ensureCompletionForProfile(profile: SavedProfile, force = false): Promise<void> {
  return loadCompletionSnapshot(profile, { profileId: profile.id }, force);
}

function ensureCompletionForEditor(tab: EditorTab, force = false): Promise<void> {
  if (!tab.connection) return Promise.resolve();
  return loadCompletionSnapshot(tab.connection, { editorId: tab.id }, force);
}

function loadCompletionSnapshot(profile: SavedProfile, source: { profileId?: string; editorId?: string }, force: boolean): Promise<void> {
  const context = connections.completionContext(profile);
  if (!context) return Promise.resolve();
  const running = completionLoads.get(context.key);
  if (running) return running;
  const task = performCompletionLoad(profile, source, context, force).finally(() => {
    if (completionLoads.get(context.key) === task) completionLoads.delete(context.key);
  });
  completionLoads.set(context.key, task);
  return task;
}

async function performCompletionLoad(profile: SavedProfile, source: { profileId?: string; editorId?: string },
                                     context: { key: string; label: string }, force: boolean): Promise<void> {
  let cached = metadata.completionFor(context.key)?.summary;
  if (!cached) {
    cached = await completionClient.inspect(context.key, profile.providerId).catch(() => undefined);
    if (cached) metadata.readyFromCache(context.key, context.label, cached);
  }
  if (cached && !force) return;

  let namespaces: CompletionNamespaceDescriptor[];
  try {
    const response = await rpc.request<CompletionNamespacesResponse>("metadata.completionNamespaces", source, 60_000);
    namespaces = response.namespaces;
  } catch (error) {
    notify.error(message(error));
    return;
  }
  const initialKeys = initialCompletionNamespaceKeys(namespaces, cached?.selectedNamespaceKeys, force);
  const selected = await requestSchemaSelection(namespaces, initialKeys, force);
  if (!selected) return;

  const loadId = crypto.randomUUID();
  if (!metadata.beginCompletion(context.key, context.label, loadId, profile.id, true)) return;
  try {
    const summary = await completionClient.refresh({
      cacheKey: context.key,
      providerId: profile.providerId,
      workspaceId: rpc.activeWorkspaceId,
      clientId: rpc.activeClientId,
      body: { loadId, ...source, selectedNamespaces: selected.map((item) => ({ catalog: item.catalog, schema: item.schema })) }
    });
    if (!metadata.completeCompletion(context.key, loadId, summary)) return;
    if (summary.warning) notify.warning(summary.warning);
    await refreshCompletionStats();
    const existing = completionNoticeTimers.get(context.key);
    if (existing !== undefined) window.clearTimeout(existing);
    completionNoticeTimers.set(context.key, window.setTimeout(() => {
      metadata.dismissNotice(context.key);
      completionNoticeTimers.delete(context.key);
    }, 3_000));
  } catch (error) {
    metadata.failCompletion(context.key, loadId, message(error));
  }
}

function requestSchemaSelection(namespaces: CompletionNamespaceDescriptor[], initialKeys: string[], refresh: boolean): Promise<CompletionNamespaceDescriptor[] | undefined> {
  return new Promise((resolve) => {
    schemaSelectionQueue.push({ namespaces, initialKeys, refresh, resolve });
    showNextSchemaSelection();
  });
}

function showNextSchemaSelection(): void {
  if (activeSchemaSelection || !schemaSelectionQueue.length) return;
  activeSchemaSelection = schemaSelectionQueue.shift();
  if (!activeSchemaSelection) return;
  completionSchemaNamespaces.value = activeSchemaSelection.namespaces;
  completionSchemaInitialKeys.value = activeSchemaSelection.initialKeys;
  completionSchemaRefresh.value = activeSchemaSelection.refresh;
  completionSchemaDialog.value = true;
}

function completeSchemaSelection(namespaces: CompletionNamespaceDescriptor[]): void {
  settleSchemaSelection(namespaces);
}

function cancelSchemaSelection(): void {
  settleSchemaSelection(undefined);
}

function settleSchemaSelection(namespaces: CompletionNamespaceDescriptor[] | undefined): void {
  const request = activeSchemaSelection;
  if (!request) return;
  activeSchemaSelection = undefined;
  completionSchemaDialog.value = false;
  request.resolve(namespaces);
  window.setTimeout(showNextSchemaSelection, 0);
}

async function refreshCompletionStats(): Promise<void> {
  try { metadata.applyPersistentStats(await completionClient.stats()); }
  catch { /* IndexedDB unavailable: completion requests will report a concrete error when used. */ }
}

function refreshCompletionFromObjectExplorer(): void {
  const tab = editors.active;
  if (tab?.connection) void ensureCompletionForEditor(tab, true);
}

function completionMessage(cache: CompletionCache | undefined): string {
  if (!cache) return "";
  if (cache.state === "loading") {
    const progress = cache.progress;
    if (progress?.phase === "loading" && progress.total > 0) {
      return `${cache.label} 补全信息 ${progress.completed}/${progress.total} · ${progress.message}`;
    }
    return `${cache.label} · ${progress?.message || "正在扫描可见数据库…"}`;
  }
  if (cache.state === "error") return `${cache.label} 补全加载失败 · 请刷新数据库对象重试`;
  const count = (cache.summary?.objectCount ?? 0) + (cache.summary?.columnCount ?? 0);
  return `${cache.label} 补全已更新 · ${count} 项`;
}
async function refreshConnectionCatalog(): Promise<void> {
  const catalog = await rpc.request<ConnectionCatalog>("connection.catalog");
  connections.applyCatalog(catalog);
  for (const tab of editors.tabs) {
    if (!tab.connection) continue;
    const current = connections.current(tab.connection.id);
    const unavailable = !current;
    const stale = Boolean(current && current.revision !== tab.connection.revision);
    const newlyChanged = (unavailable && !tab.connection.unavailable) || (stale && !tab.connection.stale);
    editors.patch(tab.id, { connection: { ...tab.connection,
      environmentId: current?.environmentId ?? tab.connection.environmentId, unavailable, stale } });
    if (newlyChanged && tab.id === editors.activeId) {
      app.status = unavailable ? "链接配置已删除，当前会话仍可继续使用" : "配置已更新，重新选择链接后生效";
      notify.warning(unavailable
        ? "当前编辑标签继续使用原连接快照；该链接不能再绑定到新标签。"
        : "当前编辑标签继续使用旧配置，重新选择该链接后生效。", {
        title: unavailable ? "链接配置已删除" : "链接配置已更新",
        priority: "important"
      });
    }
  }
}

async function connectionSelectionChanged(value: unknown): Promise<void> {
  const tab = editors.active; if (!tab) return;
  const selected = typeof value === "string" ? value : "";
  if (selected === activeConnectionValue.value) return;
  const transactionAction = await transactionActionForSwitch(tab);
  if (transactionAction === "cancel") return;
  try {
    await rpc.ensureOperational();
    if (!selected) {
      await rpc.request("editor.unbind", { editorId: tab.id, transactionAction });
      editors.patch(tab.id, { connection: undefined, connectionState: "unbound", transactionDirty: false, transactionState: "none" });
    } else {
      const profileId = selected.split("@")[0];
      let response: { connection: EditorConnectionBinding; connectionState: EditorConnectionState };
      try {
        response = await rpc.request("editor.bind", { editorId: tab.id, profileId, transactionAction }, 60_000);
      } catch (error) {
        if ((error as { code?: string }).code !== "PASSWORD_REQUIRED") throw error;
        const password = await requestConnectionPassword();
        if (!password) return;
        response = await rpc.request("editor.bind", { editorId: tab.id, profileId, transactionAction,
          password: password.password, rememberPassword: password.remember }, 60_000);
      }
      editors.patch(tab.id, { connection: response.connection, connectionState: response.connectionState,
        transactionDirty: false, transactionState: "none" });
      app.status = `已绑定 ${response.connection.name}`;
      void ensureCompletionForEditor({ ...tab, connection: response.connection, connectionState: response.connectionState });
    }
    if (transactionAction === "rollback") restoreResultEditValues(tab.id, "original");
    if (transactionAction) resultEdits.finishEditor(tab.id);
    editors.patch(tab.id, { resultChangesDirty: false });
    for (const execution of queries.executionList(tab.id)) {
      monacoEditor.value?.releaseExecutionSources?.(execution.executionId);
    }
    queries.clearEditor(tab.id);
    scheduleDraft(tab.id);
    metadata.activate(activeObjectTreeKey.value, activeCompletionKey.value);
  } catch (error) { reportError(error); }
}

async function transactionActionForSwitch(tab: EditorTab): Promise<"commit" | "rollback" | "cancel" | ""> {
  if (!tab.transactionDirty) return "";
  try {
    await ElMessageBox({ closeIcon: CloseIcon, title: "未提交事务", message: "切换数据库链接前请选择提交或回滚。", type: "warning",
      showCancelButton: true, showClose: true, distinguishCancelAndClose: true,
      confirmButtonText: "提交并切换", cancelButtonText: "回滚并切换" });
    if (resultEdits.hasPending(tab.id)) await postEditorPendingChanges(tab.id);
    return "commit";
  } catch (choice) { return choice === "cancel" ? "rollback" : "cancel"; }
}

async function requestConnectionPassword(): Promise<{ password: string; remember: boolean } | undefined> {
  try {
    const result = await ElMessageBox.prompt("该链接没有可用的密码，请输入后继续。", "输入数据库密码", { closeIcon: CloseIcon,
      inputType: "password", confirmButtonText: "继续", cancelButtonText: "取消"
    });
    let remember = false;
    try {
      await ElMessageBox.confirm("是否将密码保存到系统密钥库？", "记住密码", { closeIcon: CloseIcon,
        confirmButtonText: "记住密码", cancelButtonText: "仅本次使用", distinguishCancelAndClose: true
      }); remember = true;
    } catch (choice) { if (choice !== "cancel") return undefined; }
    return { password: result.value, remember };
  } catch { return undefined; }
}

function handleShortcut(event: KeyboardEvent): void {
  if (helpVisible.value || settings.shortcutRecordingActive || event.isComposing) return;
  const target = event.target instanceof Element ? event.target : null;
  if (target?.closest(".table-host") && ["ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight"].includes(event.key)
      && !event.ctrlKey && !event.metaKey && !event.altKey) return;
  const binding = shortcutFromKeyboardEvent(event);
  if (!binding) return;
  const actionId = actionForShortcut(settings.shortcuts, binding);
  if (actionId) {
    event.preventDefault();
    event.stopPropagation();
    if (actionId !== "query.cancel" && hasBlockingShortcutLayer()) return;
    if (!event.repeat) runShortcutAction(actionId);
    return;
  }
  if (isDangerousLegacyShortcut(binding)) {
    event.preventDefault();
    event.stopPropagation();
  }
}

function runShortcutAction(actionId: ShortcutActionId): void {
  if (!workspaceOpened.value) return;
  if (activeExecution.value?.displayType === "execution-plan" && actionId.startsWith("result.")) return;
  if (actionId === "file.newQuery") { void newEditor().catch(reportError); return; }
  if (actionId === "file.openSql") { void openFile().catch(reportError); return; }
  if (actionId === "file.saveSql") {
    if (editors.active) void saveActive(false).catch(reportError);
    return;
  }
  if (actionId === "query.executeCurrent") { triggerEditorExecution("current"); return; }
  if (actionId === "query.executeCurrentNewTab") { triggerEditorExecution("current-new-tab"); return; }
  if (actionId === "query.executeAll") { triggerEditorExecution("script"); return; }
  if (actionId === "query.explain") { triggerEditorExecution("explain"); return; }
  if (actionId === "query.cancel") {
    if (canCancelExecution.value) void cancelActive();
    return;
  }
  if (actionId === "transaction.commit") {
    if (canOperateTransaction.value) void commitActive().catch(reportError);
    return;
  }
  if (actionId === "transaction.rollback") {
    if (canOperateTransaction.value) void rollbackActive().catch(reportError);
    return;
  }
  if (actionId === "data.import") {
    if (activeConnected.value && app.transportState === "ready") csvDialog.value = true;
    return;
  }
  if (actionId === "history.open") { historyDrawer.value = true; return; }
  if (actionId === "settings.open") { settingsDrawer.value = true; return; }
  if (actionId === "ui.toggleTheme") {
    void updateTheme(app.theme === "dark" ? "light" : "dark").catch(reportError);
    return;
  }
  if (actionId === "app.exit") { void closeApplication(); return; }
  if (actionId === "workspace.objects") { selectTool("objects"); return; }
  if (actionId === "workspace.connections") { selectTool("connections"); return; }
  if (actionId === "workspace.refreshObjects") {
    if (activeTool.value === "files" && panelVisible.value) { void fileStore.refresh(rpc).then(() => fileEditors.checkActive()).catch(reportError); return; }
    if (activeTool.value === "objects" && panelVisible.value) objectExplorer.value?.refresh();
    return;
  }
  if (actionId === "editor.toggleMinimap") {
    void updateMinimapEnabled(!settings.minimapEnabled);
    return;
  }
  if (actionId === "editor.toggleWordWrap") {
    void updateWordWrapEnabled(!settings.wordWrapEnabled);
    return;
  }
  if (actionId === "editor.format") {
    requestSqlTransform("format");
    return;
  }
  if (actionId === "editor.compact") {
    requestSqlTransform("compact");
    return;
  }
  if (actionId === "editor.uppercase") {
    runEditorSelectionAction("uppercase");
    return;
  }
  if (actionId === "editor.lowercase") {
    runEditorSelectionAction("lowercase");
    return;
  }
  if (actionId === "editor.toInClause") {
    runEditorSelectionAction("toInClause");
    return;
  }
  if (actionId === "editor.toggleLineComment") {
    runEditorSelectionAction("lineComment");
    return;
  }
  if (actionId === "editor.toggleBlockComment") {
    runEditorSelectionAction("blockComment");
    return;
  }
  if (actionId === "editor.complete") {
    if (editors.active && activeCompletionKey.value !== "unbound") monacoEditor.value?.triggerCompletion();
    return;
  }
  if (actionId === "result.toggleEditMode") { toggleResultEdit(); return; }
  if (actionId === "result.toggleSingleRecord") { resultPanel.value?.toggleSingleRecordView(); return; }
  if (actionId === "result.toggleRecordComparison") { resultPanel.value?.toggleRecordComparison(); return; }
  if (actionId === "result.restoreLayout") { resultPanel.value?.restoreLayout(); return; }
  if (actionId === "result.copySelection") {
    void resultPanel.value?.copyCurrentSelection().catch(reportError);
    return;
  }
  if (actionId === "result.loadNext") {
    if (canLoadMore.value) void loadNextResultPage();
    return;
  }
  if (actionId === "result.loadAll" && canLoadMore.value) void loadAllResultRows();
}

function hasBlockingShortcutLayer(): boolean {
  if (connectionDialog.value || historyDrawer.value || settingsDrawer.value || shortcutDrawer.value
      || csvDialog.value || completionSchemaDialog.value) return true;
  return Array.from(document.querySelectorAll<HTMLElement>(".el-overlay"))
    .some((overlay) => {
      const style = getComputedStyle(overlay);
      return overlay.style.display !== "none" && style.display !== "none" && style.visibility !== "hidden";
    });
}

function actionTooltip(label: string, actionId: ShortcutActionId): string {
  return shortcutTooltip(label, actionId, settings.shortcuts);
}

async function openFile(): Promise<void> {
  const file = await openSqlFile();
  if (file) await newEditor(file.content, file.name, file.name, file.handle);
}
async function openRecent(name: string): Promise<void> {
  const handle = recentHandles.get(name);
  if (!handle) return;
  const file = await openRecentSql(handle);
  if (file) await newEditor(file.content, file.name, file.name, file.handle);
}
async function saveActive(saveAs: boolean): Promise<boolean> {
  const tab = editors.active; if (!tab) return false;
  if (tab.fileReference) return fileEditors.save(tab, saveAs);
  const file = await saveSqlFile(monacoEditor.value?.getValue(tab.id) ?? tab.content, tab.title, tab.fileHandle, saveAs);
  if (!file) return false;
  const sameFile = !saveAs && tab.fileHandle !== undefined && file.handle === tab.fileHandle;
  editors.patch(tab.id, { filePath: file.name, fileHandle: file.handle,
    title: sameFile ? tab.title : file.name, dirty: false });
  await persistDraftById(tab.id, true);
  if (file.handle) { recentHandles.set(file.name, file.handle); if (!settings.recentFiles.includes(file.name)) settings.recentFiles.unshift(file.name); }
  return true;
}

function startEditorTabDrag(event: DragEvent, id: string): void {
  if (editorTabMenuBusy.value) return;
  editorDrag.value = { sourceId: id, position: "after" };
  event.dataTransfer?.setData("text/plain", id);
  if (event.dataTransfer) event.dataTransfer.effectAllowed = "move";
}

function dragOverEditorTab(event: DragEvent, id: string): void {
  const drag = editorDrag.value;
  if (!drag || drag.sourceId === id) return;
  event.preventDefault();
  if (event.dataTransfer) event.dataTransfer.dropEffect = "move";
  const element = event.currentTarget as HTMLElement;
  const tabElement = element.closest<HTMLElement>(".el-tabs__item") ?? element;
  const bounds = tabElement.getBoundingClientRect();
  const position = event.clientX < bounds.left + bounds.width / 2 ? "before" : "after";
  editorDrag.value = { ...drag, targetId: id, position };
  const nav = element.closest(".editor-tabs")?.querySelector<HTMLElement>(".el-tabs__nav-scroll");
  const navBounds = nav?.getBoundingClientRect();
  if (nav && navBounds) {
    const edge = 28;
    if (event.clientX < navBounds.left + edge) nav.parentElement?.querySelector<HTMLElement>(".el-tabs__nav-prev")?.click();
    else if (event.clientX > navBounds.right - edge) nav.parentElement?.querySelector<HTMLElement>(".el-tabs__nav-next")?.click();
  }
}

function dropEditorTab(event: DragEvent, id: string): void {
  const drag = editorDrag.value;
  if (!drag || drag.sourceId === id) return;
  event.preventDefault();
  const targetIndex = editors.tabs.findIndex((tab) => tab.id === id);
  const sourceIndex = editors.tabs.findIndex((tab) => tab.id === drag.sourceId);
  if (targetIndex < 0 || sourceIndex < 0) { endEditorTabDrag(); return; }
  let destination = drag.position === "after" ? targetIndex + 1 : targetIndex;
  if (sourceIndex < destination) destination -= 1;
  if (editors.move(drag.sourceId, destination)) {
    void persistEditorOrder();
  }
  endEditorTabDrag();
}

function endEditorTabDrag(): void {
  editorDrag.value = undefined;
}

async function persistEditorOrder(): Promise<void> {
  await Promise.all(editors.tabs.map((tab) => persistDraftById(tab.id, true)));
}

async function closeTab(id: string): Promise<boolean> {
  const tab = editors.tabs.find((item) => item.id === id); if (!tab) return true;
  if (tab.mcpDiff) {
    const sourceId = tab.mcpDiff.sourceEditorId;
    const sourceTab = editors.tabs.find((item) => item.id === sourceId);
    if (sourceTab && sourceTab.mcpDiffTabId === id) {
      editors.patch(sourceId, { mcpDiffTabId: undefined });
    }
    editors.remove(id);
    if (sourceTab) {
      editors.activeId = sourceTab.id;
    }
    return true;
  }
  editors.activeId = id;
  if (tab.dirty) {
    try {
      await ElMessageBox({ closeIcon: CloseIcon, title: "保存修改？", message: `${tab.title} 有未保存的修改。`, type: "warning", showCancelButton: true,
        showClose: true, distinguishCancelAndClose: true, confirmButtonText: "保存", cancelButtonText: "不保存" });
      if (!await saveActive(false)) return false;
    } catch (action) { if (action !== "cancel") return false; }
  }
  const loading = resultLoading.value?.editorId === id ? resultLoading.value : undefined;
  if (loading) {
    clearPendingResultBatches(id, loading.executionId, loading.resultIndex);
    resultReloadRequired.delete(resultReloadKey(loading.editorId, loading.resultExecutionId, loading.resultIndex));
    rejectPendingLoadAll(id, loading.executionId, new Error("编辑器已关闭"));
    resultLoading.value = undefined;
    try {
      await rpc.ensureOperational();
      await rpc.request("query.cancel", { editorId: id, executionId: loading.executionId });
    } catch { /* editor close still releases the active JDBC session */ }
  }
  const state = await rpc.request<{ requiresTransactionDecision: boolean }>("editor.close", { editorId: id, action: "check" });
  if (state.requiresTransactionDecision) {
    let action: "commit" | "rollback";
    try {
      await ElMessageBox({ closeIcon: CloseIcon, title: "未提交事务", message: "关闭前请选择提交或回滚。", type: "warning", showCancelButton: true,
        showClose: true, distinguishCancelAndClose: true, confirmButtonText: "提交", cancelButtonText: "回滚" });
      action = "commit";
    } catch (choice) { if (choice !== "cancel") return false; action = "rollback"; }
    if (action === "commit" && resultEdits.hasPending(id)) await postEditorPendingChanges(id);
    await rpc.request("editor.close", { editorId: id, action });
  } else await rpc.request("editor.close", { editorId: id, action: "close" });
  for (const execution of queries.executionList(id)) {
    monacoEditor.value?.releaseExecutionSources?.(execution.executionId);
    executionNotifications.clearExecution(execution.executionId);
  }
  if (tab.activeExecutionId) executionNotifications.clearExecution(tab.activeExecutionId);
  executionAttention.clearEditor(id);
  clearPendingResultBatches(id);
  clearResolvedRemarks(id);
  for (const key of [...resultReloadRequired]) if (key.startsWith(`${id}:`)) resultReloadRequired.delete(key);
  clearExecutionTimelineSession(id);
  resultEdits.finishEditor(id); queries.clearEditor(id);
  if (tab.mcpDiffTabId) {
    editors.remove(tab.mcpDiffTabId);
  }
  editors.remove(id);
  void nextTick().then(() => monacoEditor.value?.releaseModel?.(id));
  return true;
}

type EditorTabMenuCommand = "close" | "close-others" | "close-all" | "duplicate" | "rename";

async function closeFileWorkspaceEditors(rootId: string): Promise<boolean> {
  const ids = editors.tabs.filter(tab => tab.fileReference?.rootId === rootId).map(tab => tab.id);
  // Drain scheduled/in-flight drafts before closing so a late draft cannot recreate a closed file reference.
  for (const id of ids) if (!await persistDraftById(id, true)) return false;
  return closeEditorTabs(ids);
}

async function closeEditorTabs(ids: string[]): Promise<boolean> {
  for (const id of ids) {
    if (!editors.tabs.some((tab) => tab.id === id)) continue;
    if (!await closeTab(id)) return false;
  }
  return true;
}

async function duplicateEditorTab(id: string): Promise<void> {
  const tab = editors.tabs.find((item) => item.id === id);
  if (!tab) return;
  const content = monacoEditor.value?.getValue(id) ?? tab.content;
  await newEditor(content, undefined, undefined, undefined, false);
}

async function renameEditorTab(id: string): Promise<void> {
  const tab = editors.tabs.find((item) => item.id === id);
  if (!tab) return;
  const previousTitle = tab.title;
  try {
    const result = await ElMessageBox.prompt("请输入新的窗口名称", "重命名", { closeIcon: CloseIcon,
      inputValue: previousTitle,
      inputValidator: (value) => Boolean(value.trim()) || "名称不能为空",
      confirmButtonText: "确定",
      cancelButtonText: "取消"
    });
    const title = result.value.trim();
    if (title === previousTitle) return;
    editors.patch(id, { title });
    if (!await persistDraftById(id, true)) editors.patch(id, { title: previousTitle });
  } catch (action) {
    if (action !== "cancel" && action !== "close") reportError(action);
  }
}

async function handleEditorTabCommand(rawCommand: string, id: string): Promise<void> {
  if (editorTabMenuBusy.value) return;
  const command = rawCommand as EditorTabMenuCommand;
  if (!["close", "close-others", "close-all", "duplicate", "rename"].includes(command)) return;
  editorTabMenuBusy.value = true;
  try {
    if (command === "close") {
      await closeTab(id);
      return;
    }
    if (command === "close-others") {
      const others = editors.tabs.filter((tab) => tab.id !== id).map((tab) => tab.id);
      if (await closeEditorTabs(others) && editors.tabs.some((tab) => tab.id === id)) editors.activeId = id;
      return;
    }
    if (command === "close-all") {
      await closeEditorTabs(editors.tabs.map((tab) => tab.id));
      return;
    }
    if (command === "duplicate") {
      await duplicateEditorTab(id);
      return;
    }
    await renameEditorTab(id);
  } catch (error) {
    reportError(error);
  } finally {
    editorTabMenuBusy.value = false;
  }
}

async function closeApplication(activeTasks = 0): Promise<void> {
  try {
    if (activeTasks > 0) {
      try {
        await ElMessageBox.confirm(`仍有 ${activeTasks} 个导入或导出任务正在运行，退出将取消任务。`, "后台任务未完成", { closeIcon: CloseIcon,
          type: "warning", confirmButtonText: "仍然退出", cancelButtonText: "继续等待"
        });
      } catch {
        await rpc.request("app.closeDecision", { allow: false });
        return;
      }
    }
    const discardDrafts = new Set<string>();
    for (const tab of [...editors.tabs]) {
      editors.activeId = tab.id;
      if (tab.dirty) {
        try {
          await ElMessageBox({ closeIcon: CloseIcon, title: "保存修改？", message: `${tab.title} 有未保存的修改。`, type: "warning",
            showCancelButton: true, showClose: true, distinguishCancelAndClose: true,
            confirmButtonText: "保存", cancelButtonText: "不保存" });
          if (!await saveActive(false)) { await rpc.request("app.closeDecision", { allow: false }); return; }
        } catch (choice) {
          if (choice !== "cancel") { await rpc.request("app.closeDecision", { allow: false }); return; }
          discardDrafts.add(tab.id);
        }
      }
      if (tab.transactionDirty) {
        try {
          await ElMessageBox({ closeIcon: CloseIcon, title: "未提交事务", message: `${tab.title} 仍有未提交事务。`, type: "warning",
            showCancelButton: true, showClose: true, distinguishCancelAndClose: true,
            confirmButtonText: "提交", cancelButtonText: "回滚" });
          if (resultEdits.hasPending(tab.id)) await postEditorPendingChanges(tab.id);
          await commitActive();
        } catch (choice) {
          if (choice !== "cancel") { await rpc.request("app.closeDecision", { allow: false }); return; }
          await rollbackActive();
        }
      }
    }
    draftSaveTimers.forEach((timer) => window.clearTimeout(timer)); draftSaveTimers.clear();
    for (const tab of editors.tabs) {
      if (discardDrafts.has(tab.id)) continue;
      if (!await persistDraftById(tab.id, true)) {
        await rpc.request("app.closeDecision", { allow: false });
        return;
      }
    }
    executionNotifications.clear();
    await rpc.finalizeWorkspace();
    await rpc.request("app.closeDecision", { allow: true });
  } catch (error) {
    reportError(error);
    await rpc.request("app.closeDecision", { allow: false }).catch(() => undefined);
  }
}

async function openObject(node: MetadataNode, execute: boolean): Promise<void> {
  if (!editors.active) return;
  const result = await rpc.request<{ sql: string }>("metadata.generateQuery", { ...node, editorId: editors.active.id });
  const tab = await newEditor(result.sql); if (execute && tab) { editors.activeId = tab.id; await executeActive("script"); }
}
async function openDefinition(node: MetadataNode): Promise<void> {
  if (!editors.active) return;
  const result = await rpc.request<{ definition: string }>("metadata.definition", { ...node, editorId: editors.active.id });
  await newEditor(`${result.definition};\n`, undefined, `${node.name ?? "对象"} 定义`);
}
function profileDatabaseDisplay(profile?: { providerId: string; settings: Record<string, string> }): string {
  if (!profile) return "";
  if (profile.providerId === "oracle") return profile.settings.service ?? "";
  if (profile.providerId === "sqlite") {
    const filePath = profile.settings.filePath ?? "";
    if (!filePath) return "";
    const parts = filePath.split(/[\\/]/);
    return parts.at(-1) || filePath;
  }
  return profile.settings.database ?? "";
}
async function openHistory(entry: HistoryEntry): Promise<void> {
  // Never inherit the currently active connection when restoring historical SQL.
  const tab = await newEditor(entry.sql, undefined, "历史查询", undefined, false);
  if (!tab) throw new Error("无法创建查询标签");
  try {
    const catalog = await rpc.request<ConnectionCatalog>("connection.catalog");
    connections.applyCatalog(catalog);
    const profile = catalog.profiles.find(item => item.id === entry.profileId);
    const database = profileDatabaseDisplay(profile);
    if (!profile || entry.contextSource !== "snapshot" || profile.providerId !== entry.providerId
        || database !== (entry.catalog ?? "") || (profile.settings.schema ?? "") !== (entry.schema ?? "")) {
      notify.warning("已载入 SQL，原链接不可用或数据库上下文已变化，请重新选择链接");
      return;
    }
    const bound = await rpc.request<{ connection: EditorConnectionBinding; connectionState: EditorConnectionState }>(
      "editor.bind", { editorId: tab.id, profileId: profile.id }, 60_000);
    const boundDatabase = profileDatabaseDisplay(bound.connection);
    if (bound.connection.providerId !== entry.providerId || boundDatabase !== (entry.catalog ?? "")
        || (bound.connection.settings.schema ?? "") !== (entry.schema ?? "")) {
      await rpc.request("editor.unbind", { editorId: tab.id });
      notify.warning("已载入 SQL，原链接的数据库上下文已变化，请重新选择链接");
      return;
    }
    editors.patch(tab.id, { connection: bound.connection, connectionState: bound.connectionState });
    scheduleDraft(tab.id);
    void ensureCompletionForEditor({ ...tab, connection: bound.connection, connectionState: bound.connectionState });
  } catch {
    notify.warning("已载入 SQL，原链接暂时无法绑定，请重新选择链接");
  }
}

async function updateTheme(theme: ThemePreference): Promise<void> {
  app.setThemePreference(theme);
  await rpc.request("settings.update", { key: "ui.theme", value: theme });
}
async function saveColorSchemes(value: ColorSchemeSettings): Promise<void> {
  const previous = cloneColorSchemes(settings.colorSchemes);
  settings.setColorSchemes(value);
  appearanceSaving.value = true;
  try {
    await rpc.request("settings.update", {
      key: "appearance.colorSchemes",
      value: serializeColorSchemeSettings(value),
    });
    appearanceDrawer.value = false;
    notify.success("配色方案已保存");
  } catch (error) {
    settings.setColorSchemes(previous);
    reportError(error);
  } finally {
    appearanceSaving.value = false;
  }
}
async function updateMaxRows(value: number): Promise<void> {
  const previous = settings.maxResultRows; settings.maxResultRows = value;
  try { await rpc.request("settings.update", { key: "result.maxRows", value: String(value) }); }
  catch (error) { settings.maxResultRows = previous; reportError(error); }
}
async function updateAutoMemoryReclaimEnabled(value: boolean): Promise<void> {
  const previous = settings.autoMemoryReclaimEnabled; settings.autoMemoryReclaimEnabled = value;
  try { await rpc.request("settings.update", { key: "performance.autoMemoryReclaimEnabled", value: String(value) }); }
  catch (error) { settings.autoMemoryReclaimEnabled = previous; reportError(error); }
}
async function updateMemoryReclaimThresholdRows(value: number): Promise<void> {
  if (!Number.isInteger(value) || value < 1 || value > 10_000_000) return;
  const previous = settings.memoryReclaimThresholdRows; settings.memoryReclaimThresholdRows = value;
  try { await rpc.request("settings.update", { key: "performance.memoryReclaimThresholdRows", value: String(value) }); }
  catch (error) { settings.memoryReclaimThresholdRows = previous; reportError(error); }
}
async function updateAutoRefreshInterval(value: number): Promise<void> {
  if (!Number.isInteger(value) || value < 1 || value > 3600) return;
  const previous = settings.autoRefreshIntervalSeconds;
  settings.autoRefreshIntervalSeconds = value;
  if (autoRefreshState.value) scheduleAutoRefresh();
  try {
    await rpc.request("settings.update", { key: "result.autoRefreshIntervalSeconds", value: String(value) });
    app.status = `定时刷新周期已设置为 ${value} 秒`;
  } catch (error) {
    settings.autoRefreshIntervalSeconds = previous;
    if (autoRefreshState.value) scheduleAutoRefresh();
    reportError(error);
  }
}
async function updateMaxLobBytes(value: number): Promise<void> {
  const previous = settings.maxResultLobBytes; settings.maxResultLobBytes = value;
  try { await rpc.request("settings.update", { key: "result.edit.maxLobBytes", value: String(value) }); }
  catch (error) { settings.maxResultLobBytes = previous; reportError(error); }
}
async function updateStreamBatchRows(value: number): Promise<void> {
  const previous = settings.streamBatchRows; settings.streamBatchRows = value;
  try { await rpc.request("settings.update", { key: "result.streamBatchRows", value: String(value) }); }
  catch (error) { settings.streamBatchRows = previous; reportError(error); }
}
async function updateClobMaxCharacters(value: number): Promise<void> {
  const previous = settings.clobMaxCharacters; settings.clobMaxCharacters = value;
  try { await rpc.request("settings.update", { key: "result.clobMaxCharacters", value: String(value) }); }
  catch (error) { settings.clobMaxCharacters = previous; reportError(error); }
}
async function updateSeniorModeFontSize(value: number): Promise<void> {
  const previous = settings.seniorModeFontSize; settings.seniorModeFontSize = value;
  try { await rpc.request("settings.update", { key: "result.seniorModeFontSize", value: String(value) }); }
  catch (error) { settings.seniorModeFontSize = previous; reportError(error); }
}
async function updateColumnLayoutScope(value: ColumnLayoutScope): Promise<void> {
  const previous = settings.columnLayoutScope; settings.columnLayoutScope = value;
  try { await rpc.request("settings.update", { key: "result.columnLayoutScope", value }); }
  catch (error) { settings.columnLayoutScope = previous; reportError(error); }
}
async function updateColumnJumpPanelPinned(value: boolean): Promise<void> {
  const previous = settings.columnJumpPanelPinned; settings.columnJumpPanelPinned = value;
  try { await rpc.request("settings.update", { key: "result.columnJumpPanelPinned", value: String(value) }); }
  catch (error) { settings.columnJumpPanelPinned = previous; reportError(error); }
}
async function updateCopyHeaderOnDoubleClick(value: boolean): Promise<void> {
  const previous = settings.copyHeaderOnDoubleClick; settings.copyHeaderOnDoubleClick = value;
  try { await rpc.request("settings.update", { key: "result.copyHeaderOnDoubleClick", value: String(value) }); }
  catch (error) { settings.copyHeaderOnDoubleClick = previous; reportError(error); }
}
async function updateJumpToLastOnFiveClicks(value: boolean): Promise<void> {
  const previous = settings.jumpToLastOnFiveClicks; settings.jumpToLastOnFiveClicks = value;
  try { await rpc.request("settings.update", { key: "result.jumpToLastOnFiveClicks", value: String(value) }); }
  catch (error) { settings.jumpToLastOnFiveClicks = previous; reportError(error); }
}

async function updateHeaderSortingEnabled(value: boolean): Promise<void> {
  const previous = settings.headerSortingEnabled; settings.headerSortingEnabled = value;
  try { await rpc.request("settings.update", { key: "result.headerSortingEnabled", value: String(value) }); }
  catch (error) { settings.headerSortingEnabled = previous; reportError(error); }
}
async function updateHeaderFilteringEnabled(value: boolean): Promise<void> {
  const previous = settings.headerFilteringEnabled; settings.headerFilteringEnabled = value;
  try { await rpc.request("settings.update", { key: "result.headerFilteringEnabled", value: String(value) }); }
  catch (error) { settings.headerFilteringEnabled = previous; reportError(error); }
}
async function updateShowColumnRemarksInHeader(value: boolean): Promise<void> {
  const previous = settings.showColumnRemarksInHeader; settings.showColumnRemarksInHeader = value;
  try { await rpc.request("settings.update", { key: "result.showColumnRemarksInHeader", value: String(value) }); }
  catch (error) { settings.showColumnRemarksInHeader = previous; reportError(error); }
}
async function updateZebraStripesEnabled(value: boolean): Promise<void> {
  const previous = settings.zebraStripesEnabled; settings.zebraStripesEnabled = value;
  try { await rpc.request("settings.update", { key: "result.zebraStripesEnabled", value: String(value) }); }
  catch (error) { settings.zebraStripesEnabled = previous; reportError(error); }
}
async function updateCompareHighlightMode(value: ResultCompareHighlightMode): Promise<void> {
  const previous = settings.compareHighlightMode; settings.compareHighlightMode = value;
  try { await rpc.request("settings.update", { key: "result.compareHighlightMode", value }); }
  catch (error) { settings.compareHighlightMode = previous; reportError(error); }
}
async function updateCompareScope(value: ResultCompareScope): Promise<void> {
  const previous = settings.compareScope; settings.compareScope = value;
  try { await rpc.request("settings.update", { key: "result.compareScope", value }); }
  catch (error) { settings.compareScope = previous; reportError(error); }
}
async function updateCompareCaseSensitive(value: boolean): Promise<void> {
  const previous = settings.compareCaseSensitive; settings.compareCaseSensitive = value;
  try { await rpc.request("settings.update", { key: "result.compareCaseSensitive", value: String(value) }); }
  catch (error) { settings.compareCaseSensitive = previous; reportError(error); }
}
async function updateScrollOptimizationBufferScreens(value: number): Promise<void> {
  const previous = settings.scrollOptimizationBufferScreens; settings.scrollOptimizationBufferScreens = value;
  try { await rpc.request("settings.update", { key: "result.scrollOptimizationBufferScreens", value: String(value) }); }
  catch (error) { settings.scrollOptimizationBufferScreens = previous; reportError(error); }
}
async function updateShowSelectedColumnRemarks(value: boolean): Promise<void> {
  const previous = settings.showSelectedColumnRemarks; settings.showSelectedColumnRemarks = value;
  try { await rpc.request("settings.update", { key: "statusBar.showSelectedColumnRemarks", value: String(value) }); }
  catch (error) { settings.showSelectedColumnRemarks = previous; reportError(error); }
}
async function updateCopySeparator(value: CopySeparator): Promise<void> {
  const previous = settings.copySeparator; settings.copySeparator = value;
  try { await rpc.request("settings.update", { key: "result.copySeparator", value }); }
  catch (error) { settings.copySeparator = previous; reportError(error); }
}
async function updateMaxActiveSessions(value: number): Promise<void> {
  const previous = settings.maxActiveSessions; settings.maxActiveSessions = value;
  try { await rpc.request("settings.update", { key: "connection.maxActiveSessions", value: String(value) }); }
  catch (error) { settings.maxActiveSessions = previous; reportError(error); }
}
async function updateAutoCommit(value: boolean): Promise<void> {
  const previous = settings.autoCommit; settings.autoCommit = value;
  try { await rpc.request("settings.update", { key: "connection.autoCommit", value: String(value) }); }
  catch (error) { settings.autoCommit = previous; reportError(error); }
}
async function updateIdleTimeoutMinutes(value: number): Promise<void> {
  const previous = settings.idleTimeoutMinutes; settings.idleTimeoutMinutes = value;
  try { await rpc.request("settings.update", { key: "connection.idleTimeoutMinutes", value: String(value) }); }
  catch (error) { settings.idleTimeoutMinutes = previous; reportError(error); }
}
async function updateTransactionDisconnectRollbackMinutes(value: number): Promise<void> {
  const previous = settings.transactionDisconnectRollbackMinutes;
  settings.transactionDisconnectRollbackMinutes = value;
  try { await rpc.request("settings.update", { key: "connection.transactionDisconnectRollbackMinutes", value: String(value) }); }
  catch (error) { settings.transactionDisconnectRollbackMinutes = previous; reportError(error); }
}
async function updateCompletionCandidateLimit(value: number): Promise<void> {
  const normalized = Math.max(10, Math.min(1000, Math.round(value)));
  const previous = settings.completionCandidateLimit;
  settings.completionCandidateLimit = normalized;
  try { await rpc.request("settings.update", { key: "editor.completionCandidateLimit", value: String(normalized) }); }
  catch (error) { settings.completionCandidateLimit = previous; reportError(error); }
}
async function updateMinimapEnabled(value: boolean): Promise<void> {
  const previous = settings.minimapEnabled; settings.minimapEnabled = value;
  try { await rpc.request("settings.update", { key: "editor.minimapEnabled", value: String(value) }); }
  catch (error) { settings.minimapEnabled = previous; reportError(error); }
}
async function updateWordWrapEnabled(value: boolean): Promise<void> {
  const previous = settings.wordWrapEnabled; settings.wordWrapEnabled = value;
  try { await rpc.request("settings.update", { key: "editor.wordWrapEnabled", value: String(value) }); }
  catch (error) { settings.wordWrapEnabled = previous; reportError(error); }
}
async function updateRainbowBracketsEnabled(value: boolean): Promise<void> {
  const previous = settings.rainbowBracketsEnabled; settings.rainbowBracketsEnabled = value;
  try { await rpc.request("settings.update", { key: "editor.rainbowBracketsEnabled", value: String(value) }); }
  catch (error) { settings.rainbowBracketsEnabled = previous; reportError(error); }
}
async function updateSqlDiagnosticsEnabled(value: boolean): Promise<void> {
  const previous = settings.sqlDiagnosticsEnabled; settings.sqlDiagnosticsEnabled = value;
  try { await rpc.request("settings.update", { key: "editor.sqlDiagnosticsEnabled", value: String(value) }); }
  catch (error) { settings.sqlDiagnosticsEnabled = previous; reportError(error); }
}
async function updateObjectInspectorOpacity(value: number): Promise<void> {
  const normalized = Math.max(1, Math.min(100, Math.round(value)));
  settings.objectInspectorOpacity = normalized;
  try { await rpc.request("settings.update", { key: "editor.objectInspectorOpacity", value: String(normalized) }); }
  catch (error) { reportError(error); }
}
async function updateDangerousStatementWarningEnabled(value: boolean): Promise<void> {
  const previous = settings.dangerousStatementWarningEnabled;
  settings.dangerousStatementWarningEnabled = value;
  try {
    await rpc.request("settings.update", {
      key: "editor.dangerousStatementWarningEnabled", value: String(value)
    });
  } catch (error) {
    settings.dangerousStatementWarningEnabled = previous;
    reportError(error);
  }
}
async function updateContinueOnError(value: boolean): Promise<void> {
  const previous = settings.continueOnError;
  settings.continueOnError = value;
  try {
    await rpc.request("settings.update", {
      key: "editor.continueOnError", value: String(value)
    });
  } catch (error) {
    settings.continueOnError = previous;
    reportError(error);
  }
}
function updateExecutionWarningMinutes(value: number[]): void {
  const candidate = normalizeExecutionWarningMinutes(value);
  settings.executionWarningMinutes = candidate;
  const epoch = ++executionWarningSaveEpoch;
  executionWarningSaveQueue = executionWarningSaveQueue.then(async () => {
    try {
      await rpc.request("settings.update", {
        key: "editor.executionWarningMinutes",
        value: serializeExecutionWarningMinutes(candidate),
      });
      if (epoch === executionWarningSaveEpoch) {
        confirmedExecutionWarningMinutes = [...candidate];
      }
    } catch (error) {
      if (epoch !== executionWarningSaveEpoch) return;
      settings.executionWarningMinutes = [...confirmedExecutionWarningMinutes];
      reportError(error);
    }
  });
}
function updateCompletionPreciseMatchingEnabled(value: boolean): void {
  settings.completionPreciseMatchingEnabled = value;
  const candidate = value;
  completionPreciseMatchingSaveQueue = completionPreciseMatchingSaveQueue.then(async () => {
    try {
      await rpc.request("settings.update", {
        key: "editor.completionPreciseMatchingEnabled",
        value: String(candidate),
      });
      confirmedCompletionPreciseMatchingEnabled = candidate;
    } catch (error) {
      if (settings.completionPreciseMatchingEnabled === candidate) {
        settings.completionPreciseMatchingEnabled = confirmedCompletionPreciseMatchingEnabled;
      }
      reportError(error);
    }
  });
}
function openShortcutSettings(): void {
  completionSnippetDrawer.value = false;
  shortcutDrawer.value = true;
}
function openCompletionSnippetSettings(): void {
  shortcutDrawer.value = false;
  completionSnippetDrawer.value = true;
}
function updateCompletionSnippets(value: SqlCompletionSnippet[]): void {
  const next = value.map((item) => ({ ...item }));
  settings.setCompletionSnippets(next);
  persistCompletionSnippets(next);
}
function persistCompletionSnippets(value: SqlCompletionSnippet[]): void {
  const candidate = value.map((item) => ({ ...item }));
  const epoch = completionSnippetSaveEpoch;
  completionSnippetSaveCount += 1;
  completionSnippetSaving.value = true;
  completionSnippetSaveQueue = completionSnippetSaveQueue.then(async () => {
    if (epoch !== completionSnippetSaveEpoch) return;
    try {
      await rpc.request("settings.update", {
        key: "editor.completionSnippets",
        value: serializeSqlCompletionSnippets(candidate),
      });
      if (epoch === completionSnippetSaveEpoch) {
        confirmedCompletionSnippets = candidate.map((item) => ({ ...item }));
      }
    } catch (error) {
      if (epoch !== completionSnippetSaveEpoch) return;
      completionSnippetSaveEpoch += 1;
      settings.setCompletionSnippets(confirmedCompletionSnippets);
      reportError(error);
    }
  }).finally(() => {
    completionSnippetSaveCount = Math.max(0, completionSnippetSaveCount - 1);
    completionSnippetSaving.value = completionSnippetSaveCount > 0;
  });
}
function updateShortcutBinding(actionId: ShortcutActionId, binding: ShortcutBinding): void {
  if (settings.shortcuts[actionId] === binding) return;
  const next: ShortcutBindings = { ...settings.shortcuts, [actionId]: binding };
  settings.setShortcuts(next);
  persistShortcutBindings(next);
}
function resetShortcutBindings(): void {
  const next: ShortcutBindings = { ...DEFAULT_SHORTCUT_BINDINGS };
  settings.setShortcuts(next);
  persistShortcutBindings(next);
}
function persistShortcutBindings(bindings: ShortcutBindings): void {
  const candidate: ShortcutBindings = { ...bindings };
  const epoch = shortcutSaveEpoch;
  shortcutSaveCount++;
  shortcutSaving.value = true;
  shortcutSaveQueue = shortcutSaveQueue.then(async () => {
    if (epoch !== shortcutSaveEpoch) return;
    try {
      await rpc.request("settings.update", {
        key: "keyboard.shortcuts",
        value: serializeShortcutBindings(candidate),
      });
      if (epoch === shortcutSaveEpoch) confirmedShortcutBindings = { ...candidate };
    } catch (error) {
      if (epoch !== shortcutSaveEpoch) return;
      shortcutSaveEpoch++;
      settings.setShortcuts(confirmedShortcutBindings);
      reportError(error);
    }
  }).finally(() => {
    shortcutSaveCount = Math.max(0, shortcutSaveCount - 1);
    shortcutSaving.value = shortcutSaveCount > 0;
  });
}
async function clearCompletionCaches(): Promise<void> {
  const stats = { ...metadata.completionStats };
  const size = formatCompletionBytes(stats.estimatedBytes);
  try {
    await ElMessageBox.confirm(
      `将清理约 ${size}（${stats.environmentCount}个环境）的补全缓存和已加载的对象树缓存。数据库连接和查询结果不会受到影响。`,
      "清理补全缓存",
      { closeIcon: CloseIcon, type: "warning", confirmButtonText: "清理", cancelButtonText: "取消" }
    );
  } catch {
    return;
  }
  completionNoticeTimers.forEach((timer) => window.clearTimeout(timer));
  completionNoticeTimers.clear();
  await completionClient.clear();
  metadata.clearCompletions();
  metadata.clearTreeCaches();
  objectExplorer.value?.resetTree();
  notify.success(`已清理约 ${size} 的补全缓存和已加载对象树`);
}
function dismissStatusTask(id: string): void {
  if (id.startsWith("completion:")) metadata.dismissNotice(id.slice("completion:".length));
  else statusBar.dismiss(id);
}
function dataCommand(command: string): void {
  if (command === "import" && editors.active?.connection) csvDialog.value = true;
  else if (command === "history") historyDrawer.value = true;
  else if (command === "whats-new") openUpgradeHelp();
  else if (command === "help") openHelp();
  else if (command === "tasks") jdbcTaskManagerDrawer.value = true;
  else if (command === "exit") void closeApplication();
  else settingsDrawer.value = true;
}
async function closeTemporaryResult(executionId: string): Promise<void> {
  const tab = editors.active;
  if (!tab) return;
  const hasPending = Object.values(resultEdits.sessions).some((session) => session.editorId === tab.id
    && session.executionId === executionId && resultEdits.operations(session).length > 0);
  if (hasPending) {
    notify.toastWarning("该结果还有未应用的本地草稿，请先应用或撤销后再关闭");
    return;
  }
  const loading = resultLoading.value;
  if (loading?.editorId === tab.id && activeExecution.value?.executionId === executionId) {
    clearPendingResultBatches(tab.id, loading.resultExecutionId, loading.resultIndex);
    seenPageBatches.delete(pendingResultKey(tab.id, loading.executionId, loading.resultIndex));
    resultReloadRequired.delete(resultReloadKey(loading.editorId, loading.resultExecutionId, loading.resultIndex));
    rejectPendingLoadAll(tab.id, loading.executionId, new Error("结果已关闭"));
    resultLoading.value = undefined;
    try {
      await rpc.ensureOperational();
      await rpc.request("query.cancel", { editorId: tab.id, executionId: loading.executionId });
    } catch { /* closing the result remains authoritative */ }
  }
  try {
    await rpc.ensureOperational();
    await rpc.request("query.closeResult", { editorId: tab.id, executionId });
    const previous = queries.executionList(tab.id);
    const closedIndex = previous.findIndex(item => item.executionId === executionId);
    const wasActive = editors.activeId === tab.id && activeExecution.value?.executionId === executionId;
    monacoEditor.value?.releaseExecutionSources?.(executionId);
    clearPendingResultBatches(tab.id, executionId);
    clearResolvedRemarks(tab.id, executionId);
    resultEdits.finishExecution(tab.id, executionId);
    queries.removeExecution(tab.id, executionId);
    const remaining = queries.executionList(tab.id);
    for (const key of [...resultReloadRequired]) if (key.startsWith(`${tab.id}:${executionId}:`)) resultReloadRequired.delete(key);
    if (wasActive) {
      const neighbor = remaining[Math.min(closedIndex, remaining.length - 1)];
      const index = closedIndex < remaining.length ? 0 : neighbor?.results.at(-1)?.resultIndex ?? 0;
      activeResultIndex.value = neighbor ? index === 0 ? neighbor.executionId : `${neighbor.executionId}:${index}` : 0;
    }
  } catch (error) {
    notify.error(message(error));
  }
}

function handleResultTabsWheel(event: WheelEvent): void {
  if (event.shiftKey || event.deltaY === 0 || event.deltaX !== 0) return;
  const root = (event.target instanceof HTMLElement ? event.target.closest(".result-tabs") : null)
    ?? event.currentTarget as HTMLElement | null;
  const nav = root?.querySelector<HTMLElement>(".el-tabs__nav");
  if (!nav) return;
  const translated = new WheelEvent("wheel", {
    bubbles: true, cancelable: true, deltaX: event.deltaY, deltaY: 0,
    deltaMode: event.deltaMode, ctrlKey: event.ctrlKey, metaKey: event.metaKey,
    altKey: event.altKey, shiftKey: false,
  });
  nav.dispatchEvent(translated);
  if (translated.defaultPrevented) event.preventDefault();
}
function retryCompletionCache(cache: CompletionCache): void {
  const matchedTab = editors.tabs.find((tab) => tab.connection?.id === cache.sourceProfileId)
    ?? (editors.active?.connection && connections.completionContext(editors.active.connection)?.key === cache.key
      ? editors.active
      : undefined);
  if (matchedTab) {
    void ensureCompletionForEditor(matchedTab, true);
    return;
  }
  const profile = cache.sourceProfileId ? connections.current(cache.sourceProfileId) : undefined;
  if (profile) {
    void ensureCompletionForProfile(profile, true);
  }
}

function syncCompletionTaskNotifications(caches: Record<string, CompletionCache>): void {
  const nextIds = new Set<string>();
  for (const cache of Object.values(caches)) {
    const id = `completion:${cache.key}`;
    if (cache.state === "loading") {
      nextIds.add(id);
      const progress = cache.progress;
      const determinate = progress?.phase === "loading" && progress.total > 0;
      const percent = determinate
        ? Math.max(0, Math.min(100, Math.round((progress.completed / progress.total) * 100)))
        : 0;
      notify.upsertStatus({
        id,
        title: cache.label,
        badge: "SQL 补全",
        message: progress?.message || "正在扫描可见数据库…",
        tone: "running",
        priority: "important",
        read: true,
        toast: false,
        pinnedActive: true,
        dismissible: false,
        updatedAt: cache.startedAt ?? Date.now(),
        progress: {
          percent,
          indeterminate: !determinate,
          metricLeft: determinate
            ? `已完成 ${progress.completed} / ${progress.total}`
            : progress?.completed && progress.completed > 0
              ? `已处理 ${formatExportRows(progress.completed)} 项`
              : "正在扫描元数据范围",
          metricRight: determinate
            ? `${percent}%`
            : progress?.phase === "discovering" ? "扫描中" : "加载中"
        }
      });
      continue;
    }

    if (cache.state === "error") {
      nextIds.add(id);
      notify.upsertStatus({
        id,
        title: cache.label,
        badge: "SQL 补全",
        message: "补全缓存加载失败",
        detail: cache.error || "获取数据库补全信息失败，请重试。",
        footnote: "可随时重新拉取该环境补全缓存",
        tone: "error",
        priority: "important",
        read: false,
        toast: true,
        pinnedActive: false,
        dismissible: true,
        updatedAt: cache.startedAt ?? Date.now(),
        onDismiss: () => metadata.dismissNotice(cache.key),
        action: {
          label: "重试加载",
          variant: "default",
          closeOnClick: false,
          onClick: () => retryCompletionCache(cache)
        }
      });
      continue;
    }

    if (cache.state === "ready" && cache.startedAt !== undefined) {
      nextIds.add(id);
      const objects = formatExportRows(cache.summary?.objectCount ?? 0);
      const columns = formatExportRows(cache.summary?.columnCount ?? 0);
      const parsedGeneratedAt = cache.generatedAt ? Date.parse(cache.generatedAt) : Number.NaN;
      notify.upsertStatus({
        id,
        title: cache.label,
        badge: "SQL 补全",
        message: "补全缓存已更新",
        detail: `共 ${objects} 个对象 · ${columns} 个字段`,
        tone: "success",
        priority: "normal",
        read: true,
        toast: false,
        pinnedActive: false,
        dismissible: true,
        updatedAt: Number.isFinite(parsedGeneratedAt) ? parsedGeneratedAt : (cache.startedAt ?? Date.now()),
        onDismiss: () => metadata.dismissNotice(cache.key)
      });
    }
  }

  for (const prevId of trackedCompletionNotificationIds) {
    if (!nextIds.has(prevId)) notify.remove(prevId);
  }
  trackedCompletionNotificationIds.clear();
  for (const id of nextIds) trackedCompletionNotificationIds.add(id);
}

function syncExportTaskNotifications(tasks: readonly ExportTaskItem[]): void {
  for (const task of tasks) {
    const id = `export:${task.taskId}`;
    const badge = formatExportBadge(task.format, task.filename);
    const scopeLabel = task.scope === "full" ? "完整导出" : "可见导出";
    const baseFootnote = task.connectionName ? `${task.connectionName} · ${scopeLabel}` : scopeLabel;

    if (task.state === "running") {
      const isPacking = task.phase === "packing";
      const indeterminate = !isPacking && task.percent < 0;
      const message = task.cancelling
        ? "正在取消导出并中断数据库查询…"
        : isPacking
          ? `数据读取完成（${formatExportRows(task.rows)} 行），正在打包生成文件…`
          : task.sheetCount > 1
            ? `超过单表 104 万行上限，已自动续写至第 ${task.sheetCount} 个 Sheet…`
            : `正在流式读取并写入 ${badge} 文件…`;
      const metricLeft = isPacking
        ? (task.percent >= 0 ? `打包进度 ${task.percent}%` : "正在打包…")
        : `已写入 ${formatExportRows(task.rows)} 行`;
      const metricRight = isPacking
        ? (task.format === "excel" ? `共 ${task.sheetCount} 个 Sheet` : badge)
        : [
            task.format === "excel" ? `Sheet ${task.sheetCount}` : "",
            task.rowsPerSecond > 0 ? `${formatExportRows(task.rowsPerSecond)} 行/秒` : ""
          ].filter(Boolean).join(" · ");

      notify.upsertStatus({
        id,
        title: task.filename,
        badge,
        message,
        tone: "running",
        priority: "important",
        read: true,
        toast: false,
        pinnedActive: true,
        dismissible: false,
        elapsedText: formatExportDuration(task.elapsedMs),
        footnote: baseFootnote,
        updatedAt: task.updatedAt,
        progress: {
          percent: indeterminate ? 0 : Math.max(0, Math.min(100, task.percent)),
          indeterminate,
          metricLeft,
          metricRight
        },
        action: {
          label: task.cancelling ? "正在取消…" : "取消导出",
          variant: "danger",
          disabled: Boolean(task.cancelling),
          closeOnClick: false,
          onClick: () => { void cancelExportTask(task.taskId); }
        }
      });
      continue;
    }

    if (task.state === "completed") {
      const expired = Boolean(task.expiresAt && Date.now() >= task.expiresAt);
      const remainingMin = task.expiresAt
        ? Math.max(1, Math.ceil((task.expiresAt - Date.now()) / 60_000))
        : 30;
      const parts = [
        `共 ${formatExportRows(task.rows)} 行${task.format === "excel" && task.sheetCount > 1 ? `（${task.sheetCount} 个 Sheet）` : ""}`,
        formatExportBytes(task.fileSize),
        `耗时 ${formatExportDuration(task.elapsedMs)}`
      ].filter(Boolean);

      notify.upsertStatus({
        id,
        title: task.filename,
        badge,
        message: "导出完成 · 已自动开始下载",
        detail: parts.join(" · "),
        footnote: expired ? "临时文件已过期，请重新导出" : `临时文件保留约 ${remainingMin} 分钟`,
        tone: "success",
        priority: "normal",
        read: false,
        toast: false,
        pinnedActive: false,
        dismissible: true,
        updatedAt: task.updatedAt,
        onDismiss: () => exportTasks.remove(task.taskId),
        action: !expired && task.downloadUrl
          ? {
              label: "重新下载",
              variant: "primary",
              closeOnClick: false,
              onClick: () => rpc.triggerExportFileDownload(task.downloadUrl!, task.filename)
            }
          : task.request
            ? {
                label: "重新导出",
                variant: "default",
                closeOnClick: false,
                onClick: () => { void exportResult(task.request!); }
              }
            : undefined
      });
      continue;
    }

    if (task.state === "cancelled") {
      notify.upsertStatus({
        id,
        title: task.filename,
        badge,
        message: "已取消导出",
        detail: `已在写入 ${formatExportRows(task.rows)} 行时中断并清理临时文件。`,
        footnote: baseFootnote,
        tone: "warning",
        priority: "normal",
        read: true,
        toast: false,
        pinnedActive: false,
        dismissible: true,
        updatedAt: task.updatedAt,
        onDismiss: () => exportTasks.remove(task.taskId),
        action: task.request
          ? {
              label: "重新导出",
              variant: "default",
              closeOnClick: false,
              onClick: () => { void exportResult(task.request!); }
            }
          : undefined
      });
      continue;
    }

    notify.upsertStatus({
      id,
      title: task.filename,
      badge,
      message: "导出失败",
      detail: task.errorMessage || `在写入 ${formatExportRows(task.rows)} 行时发生错误。`,
      footnote: `${baseFootnote} · 耗时 ${formatExportDuration(task.elapsedMs)}`,
      tone: "error",
      priority: "important",
      read: false,
      toast: false,
      pinnedActive: false,
      dismissible: true,
      updatedAt: task.updatedAt,
      onDismiss: () => exportTasks.remove(task.taskId),
      action: task.request
        ? {
            label: "重试导出",
            variant: "default",
            closeOnClick: false,
            onClick: () => { void exportResult(task.request!); }
          }
        : undefined
    });
  }
}

async function cancelExportTask(taskId: string): Promise<void> {
  exportTasks.markCancelling(taskId);
  try {
    await rpc.cancelResultExportTask(taskId);
  } catch (error) {
    reportError(error);
  }
}

async function exportResult(request: ResultExportRequest): Promise<void> {
  if (!editors.active || (!request.targets?.length && activeExecution.value?.historical)) {
    notify.toastWarning(request.scope === "full" ? "断线前快照不能重新执行完整导出" : "断线前快照不能通过服务端导出，可继续复制已加载内容");
    return;
  }
  if (resultEdits.hasChanges(editors.active.id) || editors.active.resultChangesDirty) {
    notify.toastWarning("请先确认并提交或回滚结果修改后再导出");
    return;
  }
  try {
    const started = await rpc.startResultExportTask(request);
    exportTasks.registerStarted(started, request);
    const badge = formatExportBadge(started.format, started.filename);
    const count = request.targets?.length ?? 1;
    notify.info(
      count > 1
        ? `共 ${count} 个结果集正在后台导出，可在通知中心查看进度或随时取消。`
        : "可在通知中心查看实时进度或随时取消，期间可继续执行其他查询。",
      {
        title: `已开始后台导出 ${badge}`,
        priority: "normal",
        persist: false,
        toast: true,
        action: {
          label: "查看通知中心",
          onClick: () => { notificationDrawerOpen.value = true; }
        }
      }
    );
  } catch (error) {
    reportError(error);
  }
}
function reportError(error: unknown): void { notify.error(message(error)); }
function message(error: unknown): string { return error instanceof Error ? error.message : String(error); }
</script>

<style scoped>
.app-shell {
  position: relative;
  isolation: isolate;
  background:
    radial-gradient(circle at 12% -20%, var(--db-bg-glow), transparent 38%),
    var(--db-bg);
}
.app-toolbar {
  position: relative;
  z-index: 4;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 10px;
  border-bottom: 1px solid var(--db-border);
  box-shadow: var(--db-glass-highlight), 0 1px 0 rgba(255, 255, 255, 0.04);
}
.connection-pill-wrap {
  position: relative;
  isolation: isolate;
  display: inline-flex;
  align-items: center;
  flex: none;
  width: auto;
  height: 32px;
  border-radius: 10px;
  background: var(--db-control-bg);
  box-shadow: inset 0 0 0 1px var(--db-control-border);
  transition: background-color 120ms var(--db-ease), box-shadow 120ms var(--db-ease);
}
.connection-pill-wrap:hover { background: var(--db-control-hover); }
.connection-pill-wrap.connected:not(.stale) {
  box-shadow:
    inset 0 0 0 var(--db-spectrum-edge-width) color-mix(in srgb, var(--db-spectrum-cyan) 92%, var(--db-control-border)),
    inset 0 0 4px var(--db-spectrum-fallback-inner),
    0 0 0 1px var(--db-spectrum-separator),
    0 1px 2px var(--db-spectrum-shadow);
}
.connection-pill-wrap.suspended { background: var(--db-control-bg); }
.connection-pill-wrap.stale {
  background: color-mix(in srgb, var(--db-warning) 12%, var(--db-control-bg));
  box-shadow: inset 0 0 0 1px color-mix(in srgb, var(--db-warning) 32%, var(--db-control-border));
}
.connection-pill {
  position: relative;
  z-index: 1;
  flex: none;
  width: clamp(200px, 21vw, 280px);
  min-width: 0;
}
.connection-pill :deep(.el-input__wrapper) {
  min-height: 32px;
  padding: 0 10px;
  border-radius: 10px;
  background: transparent;
  box-shadow: none !important;
}
.connection-pill :deep(.el-input__wrapper:hover) { background: transparent; }
.connection-pill :deep(.el-input__wrapper.is-focus) {
  background: transparent;
  box-shadow: inset 0 0 0 1.5px var(--db-accent), 0 0 0 3px var(--db-accent-soft) !important;
}
.connection-pill :deep(.el-input__inner) { min-width: 0; overflow: hidden; text-overflow: ellipsis; }

@supports ((mask-composite: exclude) or (-webkit-mask-composite: xor)) {
  .connection-pill-wrap.connected:not(.stale) {
    box-shadow:
      inset 0 0 3px var(--db-spectrum-fallback-inner),
      0 0 0 1px var(--db-spectrum-separator),
      0 1px 2px var(--db-spectrum-shadow);
  }
}

@media (prefers-reduced-transparency: reduce) {
  .connection-pill-wrap { background: var(--db-glass-solid); }
  .connection-pill-wrap:hover { background: var(--db-glass-solid); }
  .connection-pill-wrap.stale {
    background: color-mix(in srgb, var(--db-warning) 12%, var(--db-glass-solid));
  }
}
.toolbar-cluster {
  display: inline-flex;
  align-items: center;
  gap: 1px;
  height: 34px;
  padding: 2px;
  border: 1px solid var(--db-border-soft);
  border-radius: 10px;
  background: var(--db-control-bg);
  background: color-mix(in srgb, var(--db-control-bg) 70%, transparent);
}
.toolbar-cluster :deep(.el-button) { width: 28px; min-height: 28px; padding: 0; border-radius: 8px; }
.toolbar-cluster :deep(.el-dropdown) { display: inline-flex; }
.execute-control { flex: none; }
.execute-control :deep(.execute-start-icon) { margin-right: 6px; }
.execute-control :deep(.el-button-group > .el-button:first-child) { min-width: 82px; border-radius: 10px 0 0 10px; }
.execute-control :deep(.el-button-group > .el-button:last-child) { border-radius: 0 10px 10px 0; }
.cancel-execution-control {
  width: 116px;
  min-height: 32px;
  color: var(--db-warning-ink);
  border-color: var(--db-warning-fill);
  background: var(--db-warning-fill);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.2);
}
.cancel-execution-control:hover,
.cancel-execution-control:focus-visible {
  color: var(--db-warning-ink);
  border-color: color-mix(in srgb, var(--db-warning-fill) 88%, #fff);
  background: color-mix(in srgb, var(--db-warning-fill) 88%, #fff);
}
.cancel-execution-control.is-disabled,
.cancel-execution-control.is-disabled:hover,
.cancel-execution-control.is-loading {
  color: var(--db-warning-ink);
  border-color: var(--db-warning-fill);
  background: var(--db-warning-fill);
  opacity: 0.58;
}
.cancel-execution-control.is-force-abort {
  color: #fff;
  border-color: var(--db-danger-fill);
  background: var(--db-danger-fill);
}
.cancel-execution-control.is-force-abort:hover,
.cancel-execution-control.is-force-abort:focus-visible {
  color: #fff;
  border-color: color-mix(in srgb, var(--db-danger-fill) 88%, #fff);
  background: color-mix(in srgb, var(--db-danger-fill) 88%, #fff);
}
.cancel-execution-control.is-force-abort.is-disabled,
.cancel-execution-control.is-force-abort.is-disabled:hover,
.cancel-execution-control.is-force-abort.is-loading {
  color: #fff;
  border-color: var(--db-danger-fill);
  background: var(--db-danger-fill);
  opacity: 0.58;
}
.transaction-actions-shell {
  --transaction-button-width: 32px;
  --transaction-button-gap: 6px;
  --transaction-actions-width: calc(2 * var(--transaction-button-width) + var(--transaction-button-gap));
  flex: none;
  width: var(--transaction-actions-width);
  max-width: var(--transaction-actions-width);
  height: 34px;
  transform-origin: left center;
  will-change: max-width, opacity, transform;
}
.query-actions {
  display: inline-flex;
  gap: var(--transaction-button-gap);
  width: var(--transaction-actions-width);
  height: 100%;
}
.query-actions :deep(.icon-tooltip-trigger) {
  flex: 0 0 var(--transaction-button-width);
}
.query-actions :deep(.el-button) {
  flex: 0 0 var(--transaction-button-width);
  width: var(--transaction-button-width);
  height: 34px;
  min-height: 34px;
  margin: 0;
  padding: 0;
  border-radius: 10px;
  color: #fff;
}
.query-actions :deep(.el-button--success),
.query-actions :deep(.el-button--success:hover),
.query-actions :deep(.el-button--success:focus-visible),
.query-actions :deep(.el-button--success.is-disabled) {
  color: #fff;
  border-color: var(--db-success-fill);
  background: var(--db-success-fill);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.18);
}
.query-actions :deep(.el-button--danger),
.query-actions :deep(.el-button--danger:hover),
.query-actions :deep(.el-button--danger:focus-visible),
.query-actions :deep(.el-button--danger.is-disabled) {
  color: #fff;
  border-color: var(--db-danger-fill);
  background: var(--db-danger-fill);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.18);
}
.query-actions :deep(.el-button.is-disabled) { opacity: 0.58; }
.transaction-actions-enter-active {
  overflow: hidden;
  animation: transaction-actions-in 250ms var(--ease-apple-out, cubic-bezier(0.16, 1, 0.3, 1)) both;
}
.transaction-actions-leave-active {
  overflow: hidden;
  transition: max-width var(--duration-panel-out, 140ms) var(--ease-apple-in, cubic-bezier(0.4, 0, 1, 1)),
              opacity var(--duration-panel-out, 140ms) var(--ease-apple-in, cubic-bezier(0.4, 0, 1, 1)),
              transform var(--duration-panel-out, 140ms) var(--ease-apple-in, cubic-bezier(0.4, 0, 1, 1));
}
.transaction-actions-leave-to {
  max-width: 0;
  opacity: 0;
  transform: translateX(-8px) scale(0.95);
}
@keyframes transaction-actions-in {
  0% { max-width: 0; opacity: 0; transform: translateX(-8px) scale(0.94); }
  100% { max-width: var(--transaction-actions-width); opacity: 1; transform: translateX(0) scale(1); }
}
.app-toolbar :deep(.el-divider--vertical) { margin: 0 2px; border-color: var(--db-border); }
.app-toolbar :deep(kbd),
:global(.el-dropdown-menu kbd) {
  margin-left: 22px;
  color: var(--db-muted);
  font: 11px/1.2 "SF Mono", Menlo, monospace;
}
.toolbar-spacer { flex: 1; }
.workspace { display: flex; gap: 6px; padding: 8px 8px 6px 0; min-height: 0; overflow: hidden; }
.file-tab-warning { font-size:10px; color:var(--el-color-warning); margin-left:5px; }
.activity-bar { width: 40px; flex:none; display:flex; flex-direction:column; align-items:center; gap:4px; padding:5px 3px; border:1px solid var(--db-border); border-left:0; border-radius:0 11px 11px 0; background:var(--db-panel-soft); box-shadow:var(--db-shadow-sm); }
.activity-bar :deep(.el-button) { position:relative; width:32px; height:32px; margin:0; padding:0; border-radius:8px; color:var(--db-text-secondary); }
.activity-bar :deep(.el-button::before) { content:""; position:absolute; left:-4px; width:2px; height:18px; border-radius:2px; background:var(--db-accent); opacity:0; transform:scaleY(0.35); transition:opacity 180ms var(--ease-apple-out, cubic-bezier(0.16, 1, 0.3, 1)), transform 240ms var(--ease-apple-spring, cubic-bezier(0.22, 1.12, 0.36, 1)); }
.activity-bar :deep(.el-button .el-icon) { width:22px; height:22px; font-size:22px; }
.activity-bar :deep(.el-button:hover) { background:var(--db-control-hover); color:var(--db-text); }
.activity-bar :deep(.el-button.active) { background:var(--db-accent-soft); color:var(--db-accent); }
.activity-bar :deep(.el-button.active::before) { opacity:1; transform:scaleY(1); }
.workbench {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  border: 1px solid var(--db-border);
  border-radius: 12px;
  background: var(--db-content);
  box-shadow: var(--db-shadow-sm);
}
.workbench :deep(.el-splitter-bar__dragger::before) { background: var(--db-border); }
.workbench :deep(.el-splitter-bar__collapse-icon) {
  border-color: var(--db-border);
  background: var(--db-surface-raised);
  color: var(--db-text-secondary);
}
.result-content-panel,
.result-content-splitter {
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
}
.result-content-splitter.is-diff-tab-active :deep(.editor-splitter-panel) {
  flex: 1 1 100% !important;
  flex-basis: 100% !important;
  height: 100% !important;
}
.result-content-splitter.is-diff-tab-active :deep(.el-splitter-bar),
.result-content-splitter.is-diff-tab-active :deep(.result-splitter-panel) {
  display: none !important;
}
.editor-file-drop-active { outline:2px solid var(--db-accent); outline-offset:-3px; }
.editor-file-drop-hint { position:absolute; inset:45px 16px auto; z-index:20; padding:10px; border-radius:8px; background:var(--db-accent-soft); color:var(--db-text); text-align:center; pointer-events:none; }
.editor-area { position:relative; display: flex; flex-direction: column; background: var(--db-editor-bg); }
.editor-tabs {
  flex: none;
  height: 36px;
  padding: 0 6px;
  background: var(--db-panel-soft);
  border-bottom: 1px solid var(--db-border-soft);
}
.editor-tabs :deep(.el-tabs__item) { display: inline-flex; align-items: center; padding: 0; }
.editor-tabs :deep(.el-dropdown) {
  position: relative;
  display: flex;
  align-items: center;
  align-self: stretch;
  min-width: 0;
  max-width: 204px;
  padding: 0 12px;
  cursor: grab;
  user-select: none;
}
.editor-tabs :deep(.el-dropdown.editor-tab-dragging) { opacity: .45; cursor: grabbing; }
.editor-tabs :deep(.el-dropdown.editor-tab-drop-before)::before,
.editor-tabs :deep(.el-dropdown.editor-tab-drop-after)::after {
  position: absolute;
  top: 0;
  bottom: 0;
  width: 2px;
  border-radius: 2px;
  background: var(--db-accent);
  content: "";
}
.editor-tabs :deep(.el-dropdown.editor-tab-drop-before)::before { left: 0; }
.editor-tabs :deep(.el-dropdown.editor-tab-drop-after)::after { right: 0; }
.editor-tab-label { display: flex; align-items: center; gap: 6px; width: 100%; min-width: 0; }
.editor-tab-diff-icon { width: 13px; height: 13px; flex-shrink: 0; color: var(--db-muted); }
.editor-tab-title { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.mcp-source-banner { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 6px 12px; background: var(--db-content); border-bottom: 1px solid var(--db-border-soft); font-size: 12px; }
.mcp-source-banner-text { color: var(--db-muted); }
.mcp-source-banner-actions { display: flex; align-items: center; gap: 8px; }
.mcp-source-banner-btn { height: 28px; padding: 0 10px; border-radius: 6px; border: 1px solid var(--db-border); background: var(--db-surface, var(--db-bg)); color: var(--db-text); font-size: 12px; font-weight: 550; cursor: pointer; }
.mcp-source-banner-btn:hover { background: var(--db-hover, var(--db-content)); }
.mcp-source-banner-btn:focus-visible { outline: 2px solid var(--db-accent); outline-offset: 1px; }
.dirty-dot { width: 6px; height: 6px; flex: none; border-radius: 50%; background: var(--db-accent); }
.dirty-dot.editor-tab-status-dirty { background: var(--db-accent); }
.dirty-dot.editor-tab-status-running { background: var(--db-warning); }
.dirty-dot.editor-tab-status-success { background: var(--db-success); }
.dirty-dot.editor-tab-status-error { background: var(--db-danger); }
.editor-widget { flex: 1; min-height: 0; }
:global(.result-transaction-decision p) { margin: 0 0 16px; }
:global(.result-transaction-decision__hint) {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
:global(.result-transaction-decision__actions) {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
:global(.result-transaction-decision__actions .el-button) { margin-left: 0; }
.workspace-empty { height: 100%; background: var(--db-panel-soft); }
.workspace-empty :deep(.el-empty__image) { width: auto; height: auto; }
.workspace-empty :deep(.el-empty__image .el-icon) {
  width: 44px;
  height: 44px;
  border-radius: 13px;
  background: var(--db-control-bg);
  color: var(--db-text-secondary);
  font-size: 22px;
  box-shadow: inset 0 0 0 1px var(--db-border-soft);
}
:deep(.editor-tabs .el-tabs__content) { display: none; }
:deep(.editor-tabs .el-tabs__header) { height: 35px; background: transparent; }
:deep(.editor-tabs .el-tabs__nav-wrap::after) { display: none; }
:deep(.editor-tabs .el-tabs__item) {
  height: 34px;
  margin: 1px 2px 0;
  padding: 0 12px;
  border-radius: 8px 8px 0 0;
}
:deep(.editor-tabs .el-tabs__item:hover:not(.is-active)) {
  background: color-mix(in srgb, var(--db-control-hover) 55%, transparent);
}
:deep(.editor-tabs .el-tabs__item.is-active) {
  background: var(--db-content);
  box-shadow: inset 0 1px 0 var(--db-border-soft), inset 1px 0 0 var(--db-border-soft), inset -1px 0 0 var(--db-border-soft);
}
:deep(.editor-tabs .el-tabs__item .is-icon-close) {
  width: 16px;
  height: 16px;
  border-radius: 50%;
  transition: background-color 120ms var(--db-ease), color 120ms var(--db-ease);
}
:deep(.editor-tabs .el-tabs__item .is-icon-close:hover) {
  background: var(--db-control-hover);
  color: var(--db-text);
}
:deep(.editor-tabs .el-tabs__active-bar) { height: 2px; }

:deep(.el-button.has-upgrade-dot) {
  position: relative;
}
:deep(.el-button.has-upgrade-dot::after) {
  content: "";
  position: absolute;
  top: 5px;
  right: 5px;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--db-accent);
  box-shadow: 0 0 0 1.5px var(--db-panel-soft);
  pointer-events: none;
}
:global(.whats-new-menu-item) {
  gap: 8px;
}
:global(.whats-new-pill) {
  margin-left: auto;
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--db-accent-soft);
  color: var(--db-accent);
  font-size: 10px;
  font-weight: 600;
  line-height: 15px;
}

@media (max-width: 1080px) {
  .app-toolbar { gap: 5px; padding-inline: 7px; }
  .connection-pill { width: 220px; }
  .toolbar-cluster { gap: 0; }
}

@media (max-width: 980px) {
  .connection-pill { width: 200px; }
  .workspace { padding-right: 6px; padding-left: 0; }
}

@media (prefers-reduced-motion: reduce) {
  .transaction-actions-enter-active,
  .transaction-actions-leave-active { animation: none; transition: opacity 100ms linear; }
  .transaction-actions-enter-from,
  .transaction-actions-leave-to { max-width: var(--transaction-actions-width); opacity: 0; transform: none; }
}
</style>
