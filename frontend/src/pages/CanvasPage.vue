<template>
  <div
    class="canvas-root"
    :class="{ 'is-dragging': nodeDragging, 'is-panning': viewportMoving, 'space-pan': toolMode === 'move', 'is-studio': studioMode }"
    :data-theme="appearance.theme"
    :style="{ '--cv-inv-zoom': 1 / (vp.zoom || 1) }"
    @contextmenu.prevent
    @dragover.prevent="dragging = true"
    @dragleave.self="dragging = false"
    @drop.prevent="onDrop"
  >
    <!-- 打开画布进度：本地加载 + 云端对齐都走完再显示内容，避免先看到空白画布 -->
    <div v-if="openProgress.active" class="open-progress">
      <div class="op-card">
        <p class="op-phase">{{ openProgress.phase }}</p>
        <div class="op-bar"><i :style="{ width: `${Math.round(openProgress.percent)}%` }" /></div>
        <span class="op-pct">{{ Math.round(openProgress.percent) }}%</span>
      </div>
    </div>
    <div
      ref="stageRef"
      class="stage"
      @pointermove="onStagePointerMove"
      @pointerleave="onStageLeave"
      @contextmenu.capture="onStageContextMenuCapture"
      @wheel.capture="onStageWheelCapture"
    >
      <!-- selection-mode 用 Full：Partial 会让 Vue Flow 每次平移/缩放都遍历全部节点算相交，
           500 节点实测滚轮 P95 从 16.7ms 劣化到 50ms -->
      <VueFlow
        v-model:nodes="nodes"
        v-model:edges="edges"
        :node-types="nodeTypes"
        :default-viewport="initialViewport"
        :min-zoom="0.12"
        :max-zoom="2.6"
        :snap-to-grid="appearance.snapToGrid"
        :snap-grid="[16, 16]"
        :pan-on-drag="toolMode === 'move'"
        :selection-key-code="toolMode === 'box-select' ? true : null"
        :selection-mode="SelectionMode.Full"
        :pan-on-scroll="!zoomWithWheel"
        :zoom-on-scroll="zoomWithWheel"
        :zoom-activation-key-code="zoomActivationKey"
        :zoom-on-pinch="toolMode === 'box-select'"
        :delete-key-code="null"
        :multi-selection-key-code="['Meta', 'Control', 'Shift']"
        :select-nodes-on-drag="false"
        :elevate-nodes-on-select="false"
        :nodes-draggable="canEdit"
        :nodes-connectable="canEdit"
        :connection-line-style="{ stroke: 'var(--cv-accent)', strokeWidth: 1.5 }"
        :connection-line-type="ConnectionLineType.Bezier"
        :connection-mode="ConnectionMode.Loose"
        :edges-updatable="false"
        @connect="onConnect"
        @connect-start="onConnectStart"
        @connect-end="onConnectEnd"
        @node-click="onNodeClick"
        @pane-click="onPaneClick"
        @node-drag-start="onNodeDragStart"
        @node-drag="onNodeDrag"
        @node-drag-stop="onNodeDragStop"
        @node-context-menu="onNodeContextMenu"
        @pane-context-menu="onPaneContextMenu"
        @viewport-change="onViewportChange"
        @edge-click="onEdgeClick"
      >
        <Background
          v-if="appearance.background !== 'blank'"
          :variant="appearance.background === 'dots' ? 'dots' : 'lines'"
          :gap="appearance.background === 'dots' ? 22 : 18"
          :size="1.2"
          :pattern-color="appearance.theme === 'dark' ? 'rgba(255,255,255,0.085)' : 'rgba(17,24,39,0.085)'"
        />
        <MiniMap
          v-if="minimapVisible"
          pannable
          zoomable
          :node-color="miniMapColor"
          :mask-color="appearance.theme === 'dark' ? 'rgba(10,11,14,0.62)' : 'rgba(240,240,238,0.7)'"
          class="cv-minimap"
        />
      </VueFlow>

      <!-- 连线二次点击出现剪刀：点击即断开关联并从参考里移除 -->
      <button
        v-if="edgeScissor && edgeFocus"
        type="button"
        class="edge-scissor"
        :style="{ left: `${edgeFocus.x}px`, top: `${edgeFocus.y}px` }"
        title="取消关联（同时从参考里移除）"
        @pointerdown.stop
        @click.stop="cutEdge"
      >
        <el-icon :size="14"><Scissor /></el-icon>
      </button>

      <!-- 拖动对齐参照线：与其他节点的边/中心对齐时吸附并显示 -->
      <div v-if="guides.x !== null" class="snap-guide v" :style="{ left: `${vp.x + guides.x * vp.zoom}px` }" />
      <div v-if="guides.y !== null" class="snap-guide h" :style="{ top: `${vp.y + guides.y * vp.zoom}px` }" />

      <!-- 多选胶囊工具栏：浮在选区上方 -->
      <div
        v-if="selectionCapsule"
        class="selection-capsule"
        :style="{
          left: `${selectionCapsule.left + selectionCapsule.width / 2}px`,
          top: `${Math.max(8, selectionCapsule.top - 46)}px`
        }"
        @pointerdown.stop
      >
        <div class="cap-group">
          <button type="button" class="cap-btn strong" @click.stop="groupSelection">
            <el-icon :size="13"><Collection /></el-icon> 打组
          </button>
          <button type="button" class="cap-caret" title="组操作" @click.stop="groupMenuOpen = !groupMenuOpen">
            <el-icon :size="10"><ArrowDown /></el-icon>
          </button>
          <div v-if="groupMenuOpen" class="cap-menu">
            <button type="button" :disabled="!hasGroupedSelection" @click.stop="ungroupSelection">
              解散打组
            </button>
          </div>
        </div>
        <span class="cap-divider" />
        <button type="button" class="cap-btn" @click.stop="duplicateSelection">
          <el-icon :size="13"><CopyDocument /></el-icon> 创建副本
        </button>
        <button type="button" class="cap-btn" @click.stop="downloadSelection">
          <el-icon :size="13"><Download /></el-icon> 下载
        </button>
        <button type="button" class="cap-btn" @click.stop="saveSelectionToAssets">
          <el-icon :size="13"><FolderAdd /></el-icon> 保存到资产
        </button>
        <button type="button" class="cap-btn danger" title="删除选中的节点（Delete）" @click.stop="deleteSelection">
          <el-icon :size="13"><Delete /></el-icon> 删除
        </button>
      </div>
      <!-- 选框右侧批量关联 -->
      <button
        v-if="selectionCapsule"
        type="button"
        class="selection-plus"
        :class="{ on: batchConnectActive }"
        :style="{
          left: `${selectionCapsule.left + selectionCapsule.width + 16}px`,
          top: `${selectionCapsule.top + selectionCapsule.height / 2}px`
        }"
        :title="batchConnectActive ? '批量关联中：点目标节点完成连线' : '批量关联：把选中的节点都连到另一个节点'"
        @pointerdown.stop
        @click.stop="startBatchConnect"
      >
        <el-icon :size="16"><Plus /></el-icon>
      </button>

      <CanvasPresence
        v-if="peers.length"
        :peers="peers"
        :viewport="vp"
        :pane="{ left: 0, top: 0 }"
        :node-boxes="nodeBoxes"
      />

      <div v-if="!loading && nodes.length === 0" class="empty-hint">
        <p class="empty-title">空白画布</p>
        <p class="empty-desc">点底部「添加节点」，或右键空白处开始</p>
        <div class="empty-actions">
          <button type="button" @click="addNode('IMAGE')">+ 生成图片</button>
          <button type="button" @click="addNode('VIDEO')">+ 生成视频</button>
          <button type="button" @click="addNode('SCRIPT')">+ 分镜脚本</button>
        </div>
      </div>

      <div v-if="dragging" class="drop-mask">
        <p>松手导入素材</p>
        <span>图片、视频、音频都会落到画布上并存入素材库</span>
      </div>

      <div v-if="searchOpen" class="node-search">
        <div class="search-row">
          <el-icon :size="13"><Search /></el-icon>
          <input
            ref="searchInput"
            v-model="searchQuery"
            placeholder="搜索画布里的节点"
            @keydown.esc="searchOpen = false"
            @keydown.enter="focusFirstMatch"
          />
          <button type="button" @click="searchOpen = false"><el-icon :size="12"><Close /></el-icon></button>
        </div>
        <button
          v-for="item in searchResults"
          :key="item.id"
          type="button"
          class="search-item"
          @click="focusNode(item.id)"
        >
          <span class="dot" :style="{ background: colorOf(item.data.type) }" />
          <span class="name">{{ item.data.title || specOf(item.data.type).label }}</span>
          <em>{{ specOf(item.data.type).label }}</em>
        </button>
        <p v-if="searchResults.length === 0" class="search-empty">没有匹配的节点</p>
      </div>

      <CanvasTaskCapsule :jobs="canvasJobs" @refresh="loadJobs" @insert="insertJob" @clear="clearFinishedJobs" />

      <Canvas3DStage
        v-if="stage3dOpen"
        :canvas-id="canvasId"
        :project-id="projectId ?? undefined"
        :storyboard="stage3dStoryboard"
        :initial="stage3dInitial"
        :script="stage3dRender"
        :auto-record="stage3dAutoRecord"
        :auto-states="stage3dAutoStates"
        :state-shots="stage3dStateShots"
        :white-model-prompt="stageWhiteModelPrompt"
        :regenerating="whiteModelRegenerating"
        @open-white-model="openWhiteModelDialog"
        @rebuild-stage-refs="rebuildStageRefs"
        @close="closeStage3D"
        @save="saveStage3D"
        @capture="insertStageCapture"
        @capture-video="insertStageVideo"
      />

      <el-dialog v-model="whiteModelDialogOpen" title="白膜脚本" width="760px">
        <div class="wm-dialog">
          <p class="wm-label">模型</p>
          <el-select v-model="whiteModelModelKey" size="small" clearable placeholder="默认文本模型" style="width: 100%">
            <el-option
              v-for="item in modelsFor('TEXT')"
              :key="item.modelKey"
              :label="`${item.channelName ? item.channelName + ' · ' : ''}${item.displayName}`"
              :value="item.modelKey"
            />
          </el-select>
          <p class="wm-label">发给模型的提示词</p>
          <textarea v-model="whiteModelPromptDraft" class="wm-textarea" rows="10" />
          <p class="wm-label">轨迹 tracks（可直接改，改完点「保存轨迹」）</p>
          <textarea
            v-model="whiteModelTracksDraft"
            class="wm-textarea"
            rows="10"
            placeholder='{"tracks":[{"no":9,"holdMs":2000,"from":{...},"to":{...},"people":[...]}]}'
          />
          <template v-if="whiteModelResult">
            <p class="wm-label">模型返回</p>
            <pre class="wm-result">{{ whiteModelResult }}</pre>
          </template>
          <p v-if="whiteModelError" class="wm-error">{{ whiteModelError }}</p>
          <p class="wm-tip">白膜录制在本机 3D 导演台完成，不产生模型费用；只有这里点「生成」会调用文本模型。</p>
        </div>
        <template #footer>
          <el-button size="small" @click="whiteModelDialogOpen = false">取消</el-button>
          <el-button size="small" :disabled="whiteModelRegenerating" @click="saveWhiteModelTracks">
            保存轨迹
          </el-button>
          <el-button size="small" type="primary" :loading="whiteModelRegenerating" @click="runWhiteModelGeneration">
            生成
          </el-button>
        </template>
      </el-dialog>

      <!-- 文档导入：txt / md / docx / doc / pdf，后端抽正文后写进选中的节点 -->
      <input
        ref="textFileInput"
        type="file"
        accept=".txt,.md,.markdown,.docx,.doc,.pdf"
        class="file-input-hidden"
        @change="onTextFilePicked"
      />

      <el-dialog v-model="filePreview.open" :title="filePreview.name" width="760px">
        <pre class="file-preview">{{ filePreview.text }}</pre>
        <template #footer>
          <el-button size="small" @click="filePreview.open = false">关闭</el-button>
        </template>
      </el-dialog>

      <div class="zoom-slot">
        <CanvasZoomBar
          :zoom="zoom"
          @zoom-in="zoomIn({ duration: 160 })"
          @zoom-out="zoomOut({ duration: 160 })"
          @reset="resetZoom"
          @fit="fitAll"
        />
      </div>

      <div class="dock-slot">
        <CanvasAddMenu
          v-if="addOpen"
          class="dock-popover"
          @create="createFromMenu"
          @close="addOpen = false"
        />
        <CanvasAppearancePanel
          v-if="appearanceOpen"
          class="dock-popover"
          :state="appearance"
          @change="patchAppearance"
          @reset="resetAppearance"
        />
        <CanvasShortcutsPanel v-if="shortcutsOpen" class="dock-popover" />
        <CanvasDock
          :tool-mode="toolMode"
          :can-undo="history.canUndo.value"
          :can-redo="history.canRedo.value"
          :add-open="addOpen"
          :appearance-open="appearanceOpen"
          :minimap-visible="minimapVisible"
          :selected-count="selectedIds.length"
          @toggle-add="toggleAdd"
          @set-tool="setTool"
          @toggle-appearance="toggleAppearance"
          @undo="undo"
          @redo="redo"
          @assets="openAssets"
          @history="toggleHistory"
          @shortcuts="toggleShortcuts"
          @fit="fitAll"
          @toggle-minimap="minimapVisible = !minimapVisible"
          @duplicate-selection="duplicateSelection"
          @delete-selection="deleteSelection"
        />
      </div>

      <CanvasUpscaleBar
        v-if="upscaleNode && promptBarBox && canEdit && !nodeDragging"
        :key="upscaleNode.id"
        :node-id="upscaleNode.id"
        :data="upscaleNode.data"
        :left="promptBarBox.left"
        :top="promptBarBox.top"
        :width="promptBarBox.width"
        @close="applySelection([])"
      />
      <CanvasPromptBar
        v-if="promptNode && promptBarBox && !trimNodeId && canEdit && !nodeDragging"
        :key="promptNode.id"
        :node-key="promptNode.id"
        :data="promptNode.data"
        :left="promptBarBox.left"
        :top="promptBarBox.top"
        :width="promptBarBox.width"
        :editor-open="promptEditorOpen"
        :pick-connect="pickConnectFor === promptNode.id"
        :media-nodes="promptMediaNodes"
        :usage-counts="mentionUsageCounts"
        :linked-assets="promptLinkedAssets"
        @close="closePrompt"
        @toggle-pick="togglePickConnect"
        @update:editor-open="promptEditorOpen = $event"
        @preview="openMediaPreview"
        @release-ref="releaseReferenceEdge"
      />

      <CanvasTrimBar
        v-if="trimNode && trimBarBox"
        :key="trimNode.id"
        :node-key="trimNode.id"
        :url="String(trimNode.data.url || '')"
        :type="String(trimNode.data.type || 'VIDEO')"
        :left="trimBarBox.left"
        :top="trimBarBox.top"
        :width="trimBarBox.width"
        :busy="trimming"
        @close="closeTrim"
        @submit="applyTrim"
      />

      <CanvasGenerationHistory
        v-if="historyOpen"
        :jobs="canvasJobs"
        @close="historyOpen = false"
        @refresh="loadJobs"
        @insert="insertJob"
      />

      <CanvasMembersDialog
        v-model="membersOpen"
        :project-id="projectId"
        :role="canvasRole"
      />

      <CloudCollabPanel
        v-if="cloudCollabOpen"
        v-model="cloudCollabOpen"
        :project-id="projectId"
        @update:pending-count="onPanelPendingCount"
        :sync-active="resyncProgress.active"
        :sync-phase="resyncProgress.phase"
        :sync-percent="resyncProgress.percent"
        :publishing="publishingAssets"
        @resync="resyncFromServer"
        @publish-assets="publishProjectAssets"
        @merge-cloud="mergeCloudSnapshot"
      />

      <!-- 协作方式选择 -->
      <el-dialog
        v-model="collabModeOpen"
        title="选择协作方式"
        width="min(92vw, 520px)"
        class="collab-mode-dialog"
        append-to-body
      >
        <div class="collab-modes">
          <button type="button" class="collab-mode" @click="chooseLocalCollab">
            <span class="cm-ico">📡</span>
            <span class="cm-body">
              <strong>局域网共享</strong>
              <small>同一 Wi-Fi / 网线下，开启共享把地址发给同事，即可一起编辑。无需联网账号。</small>
            </span>
          </button>
          <button type="button" class="collab-mode" :disabled="cloudConnecting" @click="startCloudCollab">
            <span class="cm-ico">☁️</span>
            <span class="cm-body">
              <strong>云端协同 · 创建协作</strong>
              <small>不在同一网络也能用。自动创建你的云端账号、同步当前项目，并生成一个邀请码。把邀请码发给同事，对方即可加入同一项目一起编辑。</small>
            </span>
          </button>
          <button type="button" class="collab-mode" :disabled="cloudConnecting" @click="openJoinCollab">
            <span class="cm-ico">🔗</span>
            <span class="cm-body">
              <strong>云端协同 · 加入协作</strong>
              <small>同事把邀请码发给你时，输入邀请码即可加入。加入后会在项目库新建一个与云端同名的协同项目（并自动进入），当前画布不受影响。</small>
            </span>
          </button>
        </div>
      </el-dialog>

      <!-- 创建协作成功：展示邀请码 -->
      <el-dialog
        v-model="inviteResultOpen"
        title="协作已创建"
        width="min(92vw, 460px)"
        class="collab-mode-dialog"
        append-to-body
      >
        <div class="invite-result">
          <p>把下面的邀请码发给同事，对方在「协作 → 云端协同 · 加入协作」里输入即可加入同一项目：</p>
          <div class="invite-code">{{ inviteCode }}</div>
          <button type="button" class="invite-copy" @click="copyInviteCode">复制邀请码</button>
          <p class="invite-note">项目内容会自动同步到云端；视频等素材走云存储，只同步画布快照。</p>
        </div>
      </el-dialog>

      <!-- 加入协作：输入邀请码 -->
      <el-dialog
        v-model="joinCollabOpen"
        title="加入云端协作"
        width="min(92vw, 460px)"
        class="collab-mode-dialog"
        append-to-body
      >
        <div class="invite-result">
          <p>输入同事发来的邀请码。加入后会在项目库新建一个与云端同名的协同项目并自动进入，当前画布不受影响：</p>
          <input
            v-model="joinCode"
            type="text"
            class="invite-input"
            placeholder="输入邀请码"
            maxlength="32"
            @keydown.enter.prevent="doJoinCollab"
          />
        </div>
        <template #footer>
          <button type="button" class="invite-copy" :disabled="cloudConnecting || !joinCode.trim()" @click="doJoinCollab">
            加入协作
          </button>
        </template>
      </el-dialog>

      <!-- 加入申请已提交：等创建者批准，批准后自动进入协同项目 -->
      <el-dialog
        v-model="joinWaitingOpen"
        title="等待创建者批准"
        width="min(92vw, 440px)"
        class="collab-mode-dialog"
        append-to-body
        :close-on-click-modal="false"
      >
        <div class="invite-result">
          <p>
            已把加入申请发给「{{ joinPendingProject || '协作项目' }}」的创建者。
            对方在画布的「协作」里批准后会自动进入项目，不用再输邀请码。
          </p>
          <p class="invite-note">窗口可以关掉（取消等待）；之后凭同一个邀请码可以重新申请。</p>
          <span class="waiting-dots"><i /><i /><i /></span>
        </div>
        <template #footer>
          <button type="button" class="invite-copy" @click="cancelJoinWaiting">取消等待</button>
        </template>
      </el-dialog>

      <CanvasAgentPanel
        v-if="agentOpen"
        :open="agentOpen"
        :canvas-id="canvasId"
        :selection="selectedIds"
        :snapshot="agentSnapshot"
        :model="agentModel"
        @close="agentOpen = false"
        @execute="runAgentActions"
      />

      <CanvasContextMenu v-if="menu.open" :x="menu.x" :y="menu.y" :items="menuItems" @run="runMenuCommand" />

      <CanvasContextMenu
        v-if="connectMenu.open"
        :x="connectMenu.x"
        :y="connectMenu.y"
        :items="connectMenuItems"
        @run="runConnectMenu"
      />
    </div>

    <!-- 剧集工作台外壳：步骤条 + 引导卡 + 底部状态条，画布能力不做任何裁剪 -->
    <header class="topbar">
      <div class="tb-left">
        <button type="button" class="tb-icon" title="返回项目库" @click="leaveCanvas">
          <el-icon :size="15"><ArrowLeft /></el-icon>
        </button>
        <div class="crumb">
          <input
            v-if="editingProject"
            ref="projectNameInput"
            v-model="projectNameDraft"
            class="crumb-input"
            maxlength="200"
            @keydown.enter="saveProjectName"
            @keydown.esc="editingProject = false"
            @keydown.stop
            @blur="saveProjectName"
          />
          <strong v-else class="crumb-name" title="点击重命名项目" @click="startEditProject">
            {{ projectName || '项目' }}
          </strong>
          <span class="slash">/</span>
          <div ref="canvasMenuRef" class="canvas-switch">
            <button
              type="button"
              class="tb-canvas"
              :class="{ open: canvasMenuOpen }"
              title="切换 / 管理画布"
              @click="toggleCanvasMenu"
            >
              {{ canvasName || '画布' }}
              <el-icon :size="11"><ArrowDown /></el-icon>
            </button>

            <!-- 画布菜单：新建 + 列表，选中打勾，右侧「…」展开画布管理 -->
            <div v-if="canvasMenuOpen" class="canvas-menu" @pointerdown.stop @wheel.stop>
              <div class="cm-head">
                <span>画布</span>
                <button type="button" class="cm-add" title="新建画布" :disabled="canvasBusy" @click="createCanvasFromMenu">
                  <el-icon :size="18"><Plus /></el-icon>
                </button>
              </div>
              <div class="cm-list nowheel" @scroll.passive="canvasActionId = null">
                <div
                  v-for="(item, index) in canvases"
                  :key="item.id"
                  class="cm-row"
                  :class="{ current: item.id === canvasId, renaming: renamingCanvasId === item.id }"
                >
                  <input
                    v-if="renamingCanvasId === item.id"
                    v-model="canvasNameDraft"
                    class="cm-rename"
                    maxlength="60"
                    @keydown.enter.prevent="commitCanvasRename"
                    @keydown.esc.prevent="cancelCanvasRename"
                    @blur="commitCanvasRename"
                  />
                  <button v-else type="button" class="cm-name" @click="switchCanvasTo(item.id)">
                    {{ item.name || `画布 ${index + 1}` }}
                  </button>
                  <span class="cm-end">
                    <el-icon v-if="item.id === canvasId" class="cm-check" :size="16"><Check /></el-icon>
                    <button type="button" class="cm-more" title="画布操作" @click.stop="toggleCanvasActions(item.id, $event)">
                      <el-icon :size="16"><MoreFilled /></el-icon>
                    </button>
                  </span>
                </div>
                <p v-if="canvases.length === 0" class="cm-empty">还没有画布，点右上角 + 新建</p>
              </div>

              <!-- 每张画布的管理菜单：挂在面板层，避免被列表滚动裁掉 -->
              <div v-if="canvasActionId !== null" class="cm-actions" :style="canvasActionStyle" @pointerdown.stop>
                <button type="button" @click="openCanvasInNewWindow(canvasActionId)">在新窗口打开</button>
                <button type="button" @click="startRenameCanvas(canvasActionId)">重命名画布</button>
                <button type="button" :disabled="canvasBusy" @click="duplicateCanvas(canvasActionId)">复制画布</button>
                <button type="button" :disabled="exporting" @click="exportCanvasById(canvasActionId)">导出画布（含素材）</button>
                <button type="button" class="danger" @click="removeCanvas(canvasActionId)">删除画布</button>
              </div>
            </div>
          </div>
        </div>
      </div>

      <div v-if="saveConflict" class="tb-conflict">
        <el-icon :size="13"><WarningFilled /></el-icon>
        <span>画布已被其他成员修改</span>
        <button type="button" @click="reloadFromServer">载入最新</button>
        <button type="button" class="danger" @click="overwriteFromLocal">覆盖保存</button>
      </div>

      <div class="tb-right">
        <button v-if="!studioMode" type="button" class="tb-btn" title="剧集工作台：按七步走完一集" @click="toggleStudioMode">
          <el-icon :size="13"><MagicStick /></el-icon> 工作台
        </button>
        <div v-if="collabStatus !== 'offline' || peers.length" class="collab-strip" :title="collabTitle">
          <span class="collab-dot" :class="collabStatus" />
          <span
            v-for="peer in peers.slice(0, 4)"
            :key="peer.clientId"
            class="collab-avatar"
            :style="{ background: peer.color }"
            :title="`${peer.nickname}（${peer.role === 'VIEWER' ? '只读' : '可编辑'}）`"
          >{{ initialOf(peer.nickname) }}</span>
          <span v-if="peers.length > 4" class="collab-more">+{{ peers.length - 4 }}</span>
        </div>
        <span class="save" :class="saveState"><i />{{ saveLabel }}</span>
        <button type="button" class="tb-btn" :disabled="exporting" title="导出画布压缩包（canvas.json + 全部素材）" @click="exportCanvas">
          <el-icon :size="13"><Download /></el-icon> 导出
        </button>
        <button
          type="button"
          class="tb-btn tb-collab"
          :class="{ 'has-badge': pendingJoinCount > 0 }"
          title="协作成员与权限"
          @click="openMembers"
        >
          <el-icon :size="13"><User /></el-icon> 协作
          <span v-if="pendingJoinCount > 0" class="tb-count" :title="`${pendingJoinCount} 条加入申请待审批`">{{ pendingJoinCount }}</span>
        </button>
        <button type="button" class="tb-btn" @click="openAssets">
          <el-icon :size="13"><FolderOpened /></el-icon> 素材
        </button>
        <button type="button" class="tb-btn" @click="openHistory">
          <el-icon :size="13"><Clock /></el-icon> 历史
        </button>
        <button
          v-if="isCollabProject"
          type="button"
          class="tb-btn"
          title="云端历史版本：每次保存自动备份，保留最近 200 版，可恢复到某一版"
          @click="openVersions"
        >
          <el-icon :size="13"><Refresh /></el-icon> 版本
        </button>
        <button type="button" class="tb-agent" :class="{ on: agentOpen }" title="Agent：用一句话改这张画布" @click="toggleAgent">
          <span class="orb"><el-icon :size="12"><MagicStick /></el-icon></span>
          Agent
          <i class="live" />
        </button>
      </div>
    </header>

    <StudioStepBar v-if="studioMode" :steps="STUDIO_STEPS" :done="studioDone" :current="studioStep" @jump="studioJump" />
    <StudioGuide
      v-if="studioMode"
      :index="studioStep"
      :total="STUDIO_STEPS.length"
      :title="STUDIO_STEPS[studioStep].title"
      :hint="STUDIO_STEPS[studioStep].hint"
      :primary="studioPrimaryLabel"
      :done="studioDone[studioStep]"
      :skippable="STUDIO_STEPS[studioStep].skippable"
      mode="studio"
      @primary="studioPrimary"
      @prev="studioJump(studioStep - 1)"
      @skip="studioJump(studioStep + 1)"
      @mode="setStudioMode"
    >
      <div
        v-if="studioBusyNode && (studioStep === 1 || studioStep === 2 || studioStep === 3)"
        class="studio-progress"
      >
        <div class="sp-head">
          <span>{{ studioBusyStage }}</span>
          <em>{{ studioBusyPercent }}%</em>
        </div>
        <div class="sp-track"><i :style="{ width: `${studioBusyPercent}%` }" /></div>
        <div class="sp-foot">
          <span class="sp-hint">
            {{ studioBusyNode.data.title || '拆场结果' }}<template v-if="studioRunning > 1"> · 共 {{ studioRunning }} 个在跑</template>
          </span>
          <button type="button" class="studio-link" @click="cancelRun(studioBusyNode.id)">取消</button>
        </div>
      </div>
      <div
        v-else-if="studioBusyError && (studioStep === 1 || studioStep === 2 || studioStep === 3)"
        class="studio-conflict"
      >
        <p class="studio-conflict-title">生成失败</p>
        <p class="studio-conflict-text">{{ studioBusyError }}</p>
        <p class="studio-conflict-hint">点主按钮可以重试；也可以先到「任务中心」看这次请求的详细日志。</p>
      </div>
      <template v-if="studioStep === 0">
        <div class="studio-script-meta">
          <span>最新剧本 · 第 {{ studioScriptVersion }} 版</span>
          <button
            v-if="studioScriptHistory.length"
            type="button"
            class="studio-link"
            @click="studioHistoryOpen = true"
          >
            查看旧版本（{{ studioScriptHistory.length }}）
          </button>
        </div>
        <div v-if="studioConflict" class="studio-conflict">
          <p class="studio-conflict-title">上一版剧本有冲突，已保留在旧版本里</p>
          <p class="studio-conflict-text">{{ studioConflict }}</p>
        </div>
        <textarea
          v-model="studioScriptDraft"
          class="studio-script-input"
          rows="6"
          maxlength="200000"
          placeholder="把这一集剧本整段贴进来，不用排版，例如：&#10;第1场 白天 内景 维修间&#10;修表师：……"
          @input="autosizeStudioText"
        />
        <label class="studio-field">
          <span>拆场模型</span>
          <select v-model="studioModelId" class="studio-select">
            <option v-for="item in studioTextModels" :key="item.id" :value="item.id">
              {{ item.displayName || item.modelKey }}{{ item.channelName ? ` · ${item.channelName}` : '' }}{{ item.isDefault ? '（默认）' : '' }}
            </option>
          </select>
        </label>
        <p v-if="studioBusyNode" class="studio-tip">拆场正在后台进行，进度在第 2 步能看到。</p>
        <p v-if="!models.TEXT" class="studio-tip">正在读取模型列表…</p>
        <p v-else-if="modelsFor('TEXT').length === 0" class="studio-tip">
          还没有可用的文本模型：先在「设置 → 默认模型」里连一个文本渠道。
        </p>
      </template>
      <template v-else-if="studioStep === 3">
        <div v-if="studioChunks.length" class="studio-chunks">
          <div v-for="(chunk, index) in studioChunks" :key="`chunk-${index}`" class="studio-chunk">
            <span class="sc-no">{{ chunk.kind === 'episode' ? `第${chunk.no}集` : `第${chunk.no}场` }}</span>
            <span class="sc-title" :title="chunk.title">{{ chunk.title || '—' }}</span>
            <span class="sc-count" :title="`共 ${studioBoardCount(index).total} 场，已铺 ${studioBoardCount(index).made} 场`">
              {{ studioBoardCount(index).made }}/{{ studioBoardCount(index).total }}
            </span>
            <em v-if="studioBoardDone(index)" class="sc-done">已完成</em>
            <button
              type="button"
              class="sc-btn"
              @click="studioStoryboardOne(index)"
            >
              {{ studioBoardDone(index) ? '重做' : '分镜' }}
            </button>
          </div>
        </div>
        <p v-else class="studio-tip">还没有剧本内容：先在第 1 步贴剧本。</p>
        <label class="studio-field">
          <span>每集参考时长（秒）</span>
          <input
            v-model="studioEpisodeSeconds"
            class="studio-select"
            inputmode="numeric"
            placeholder="70"
            title="提交给模型时只作参考：仍按每场台词与动作倒推，不按整集平均分配，也不为凑时长增删内容"
            @keydown.stop
          />
        </label>
        <label class="studio-field">
          <span>分镜模型</span>
          <select v-model="studioStoryboardModelId" class="studio-select">
            <option v-for="item in studioTextModels" :key="`sb-${item.id}`" :value="item.id">
              {{ item.displayName || item.modelKey }}{{ item.channelName ? ` · ${item.channelName}` : '' }}{{ item.isDefault ? '（默认）' : '' }}
            </option>
          </select>
        </label>
        <p v-if="studioTextModels.length === 0" class="studio-tip">
          没有可用的文本模型：先在「设置 → 默认模型」里连一个文本渠道。
        </p>
      </template>
      <template v-else-if="studioStep === 2">
        <div class="studio-kinds">
          <label v-for="kind in studioKindRows" :key="kind.role" class="studio-kind">
            <input
              type="checkbox"
              :checked="studioKinds[kind.role] !== false"
              @change="studioKinds[kind.role] = ($event.target as HTMLInputElement).checked"
            />
            <span>{{ kind.label }}</span>
            <em>{{ kind.total }}</em>
          </label>
        </div>
        <label class="studio-field">
          <span>图片模型</span>
          <select v-model="studioImageModelId" class="studio-select">
            <option v-for="item in studioImageModels" :key="item.id" :value="item.id">
              {{ item.displayName || item.modelKey }}{{ item.channelName ? ` · ${item.channelName}` : '' }}{{ item.isDefault ? '（默认）' : '' }}
            </option>
          </select>
        </label>
        <p v-if="!studioImageModels.length" class="studio-tip">
          没有可用的图片模型：先在「设置 → 默认模型」里连一个图片渠道。
        </p>
        <div class="studio-grid">
          <label class="studio-field">
            <span>画幅</span>
            <select v-model="studioImageSize" class="studio-select">
              <option value="1792x1024">16:9 横版</option>
              <option value="1024x1792">9:16 竖版</option>
              <option value="1024x1024">1:1 方形</option>
            </select>
          </label>
          <label class="studio-field">
            <span>清晰度</span>
            <select v-model="studioImageQuality" class="studio-select">
              <option value="1K">1K</option>
              <option value="2K">2K</option>
              <option value="4K">4K</option>
            </select>
          </label>
        </div>
        <div class="studio-kind-prompts">
          <template v-for="kind in STUDIO_ASSET_KINDS" :key="`p-${kind.role}`">
            <div v-if="studioKinds[kind.role] !== false" class="studio-kind-prompt">
              <span class="skp-label">{{ kind.label }}</span>
              <textarea
                v-model="studioKindPrompt[kind.role].prefix"
                class="studio-area"
                rows="2"
                :placeholder="`${kind.label}前缀`"
                :title="`${kind.label}图统一加在提示词前的文字（回车可换行）`"
                @input="autosizeStudioText"
              />
              <textarea
                v-model="studioKindPrompt[kind.role].suffix"
                class="studio-area"
                rows="2"
                :placeholder="`${kind.label}后缀`"
                :title="`${kind.label}图统一加在提示词后的文字（回车可换行）`"
                @input="autosizeStudioText"
              />
            </div>
          </template>
        </div>
        <p class="studio-tip">
          未勾选的类型本次不生成，也不会挡住第 3 步完成；它的前后缀不显示，但文字会保留。
        </p>
      </template>
    </StudioGuide>
    <div v-if="studioMode" class="studio-status">
      <span>已完成 {{ studioDoneCount }}/{{ STUDIO_STEPS.length }} 步</span>
      <span>{{ nodes.length }} 个节点</span>
      <span v-if="studioRunning">· 任务进行中 {{ studioRunning }}</span>
      <span class="ss-mode">改动画布会自动更新步骤</span>
    </div>

    <el-dialog v-model="studioHistoryOpen" title="剧本旧版本" width="min(92vw, 640px)" append-to-body>
      <div class="studio-history">
        <div v-for="(row, index) in studioScriptHistory" :key="index" class="studio-history-row">
          <div class="studio-history-head">
            <span>第 {{ index + 1 }} 版 · {{ row.at }}</span>
            <button type="button" class="studio-link" @click="studioUseHistory(index)">载回编辑框</button>
          </div>
          <pre class="studio-history-text">{{ row.text }}</pre>
        </div>
        <p v-if="studioScriptHistory.length === 0" class="studio-tip">还没有旧版本：改过剧本之后这里会留下原稿。</p>
      </div>
    </el-dialog>

    <el-dialog
      v-model="studioBandAskOpen"
      title="这场分镜按哪种时长档？"
      width="min(92vw, 440px)"
      append-to-body
      :close-on-click-modal="false"
      @closed="cancelStudioShotBandAsk"
    >
      <p class="studio-conflict-hint">
        技能先问时长档：一个分镜 10—15 秒、24—30 秒，还是 40—45 秒。一个分镜里还有多个分镜头，档位只定单个分镜的上限。
      </p>
      <div class="studio-bands studio-band-ask">
        <button
          type="button"
          class="studio-band band-a"
          :class="{ on: studioShotBand === '10-15' }"
          @click="pickStudioShotBand('10-15')"
        >10—15 秒</button>
        <button
          type="button"
          class="studio-band band-b"
          :class="{ on: studioShotBand === '24-30' }"
          @click="pickStudioShotBand('24-30')"
        >24—30 秒</button>
        <button
          type="button"
          class="studio-band band-c"
          :class="{ on: studioShotBand === '40-45' }"
          @click="pickStudioShotBand('40-45')"
        >40—45 秒</button>
      </div>
      <template #footer>
        <div class="studio-dialog-actions">
          <button type="button" class="studio-secondary" @click="cancelStudioShotBandAsk">取消</button>
        </div>
      </template>
    </el-dialog>

    <el-dialog
      v-model="studioConflictOpen"
      title="剧本里有冲突，先定一下"
      width="min(92vw, 520px)"
      append-to-body
      :close-on-click-modal="false"
    >
      <div class="studio-conflict">
        <p class="studio-conflict-text">{{ studioConflict }}</p>
        <p class="studio-conflict-hint">
          回第 1 步改剧本，原稿会留在版本记录里；也可以直接写下你的决定，我按决定重新拆场。
        </p>
      </div>
      <textarea
        v-model="studioClarify"
        class="studio-script-input"
        style="margin-top: 10px"
        rows="3"
        placeholder="例如：统一用黑色镖箱 / 朱红是同一个箱子的第二版状态"
        @keydown.stop
      />
      <template #footer>
        <div class="studio-dialog-actions">
          <button type="button" class="studio-secondary" @click="studioConflictFixScript">回第 1 步改剧本</button>
          <button type="button" class="studio-secondary studio-action-main" @click="studioClarifyRerun">按我的说明重拆</button>
        </div>
      </template>
    </el-dialog>

    <el-drawer v-model="assetsVisible" title="素材" size="560px" class="assets-drawer">
      <div class="drawer-bar">
        <button type="button" class="dtab" :class="{ on: assetTab === 'canvas' }" @click="assetTab = 'canvas'">
          本画布<em>{{ canvasMedia.length }}</em>
        </button>
        <button type="button" class="dtab" :class="{ on: assetTab === 'library' }" @click="openLibrary">
          资产库<em>{{ assets.length }}</em>
        </button>
        <label class="dbar-up">
          <el-icon :size="13"><Upload /></el-icon>
          {{ uploadingAsset ? '上传中…' : '上传' }}
          <input type="file" hidden multiple accept="image/*,video/*,audio/*" @change="onDrawerUpload" />
        </label>
      </div>

      <p class="drawer-hint">
        <template v-if="assetTab === 'canvas'">
          画布上的图片、视频、音频。右键可以把素材上传至资产库，或插入一份副本。
        </template>
        <template v-else>资产库是公用的，所有项目都能直接用；点卡片即插入当前画布。</template>
      </p>

      <div v-if="assetTab === 'canvas'" class="asset-grid">
        <article
          v-for="item in canvasMedia"
          :key="item.id"
          class="asset"
          :class="{ picked: selectedIds.includes(item.id) }"
          @click="pickMedia(item.id)"
          @contextmenu.prevent="openAssetMenu($event, 'node', item)"
        >
          <div class="asset-thumb">
            <img v-if="item.type === 'IMAGE'" :src="item.url" alt="" />
            <video v-else-if="item.type === 'VIDEO'" :src="item.url" preload="metadata" />
            <div v-else class="asset-ph"><el-icon :size="18"><Headset /></el-icon></div>
            <span class="asset-tag">{{ mediaLabel(item.type) }}</span>
            <span v-if="item.assetId || inLibrary(item.url)" class="asset-in">已入库</span>
            <button
              v-else
              type="button"
              class="asset-add"
              title="加入公用资产库（跨项目可用）"
              @click.stop="uploadMediaToAssets({ id: item.id, url: item.url, title: item.title || '' })"
            >
              加入
            </button>
          </div>
          <p>{{ item.title || '未命名素材' }}</p>
        </article>
        <div v-if="canvasMedia.length === 0" class="asset-empty">
          画布上还没有图片 / 视频 / 音频。生成一张，或把文件拖进画布。
        </div>
      </div>

      <div v-else v-loading="assetsLoading" class="asset-grid">
        <article
          v-for="asset in assets"
          :key="asset.id"
          class="asset"
          @click="insertAsset(asset)"
          @contextmenu.prevent="openAssetMenu($event, 'asset', { id: String(asset.id), type: asset.type, url: asset.url, title: asset.name })"
        >
          <div class="asset-thumb">
            <img v-if="asset.type === 'IMAGE'" :src="asset.thumbUrl || asset.url" alt="" />
            <video v-else-if="asset.type === 'VIDEO'" :src="asset.url" preload="metadata" />
            <div v-else class="asset-ph"><el-icon :size="18"><Headset /></el-icon></div>
            <span class="asset-tag">{{ mediaLabel(asset.type) }}</span>
          </div>
          <p>{{ asset.name }}</p>
        </article>
        <div v-if="!assetsLoading && assets.length === 0" class="asset-empty">
          资产库还是空的，先上传文件，或在「本画布」里右键把素材收进来。
        </div>
      </div>
    </el-drawer>

    <!-- 云端历史版本：找回被删/被覆盖的那一版 -->
    <el-dialog
      v-model="exportDialogOpen"
      title="导出画布"
      width="min(92vw, 460px)"
      :close-on-click-modal="!exportRunning"
      :show-close="!exportRunning"
    >
      <p class="ver-hint">
        选择要打包的内容。导出的 zip 里有 canvas.json 和选中的素材，
        换台机器导入后画面不会缺。
      </p>
      <div class="export-types">
        <label v-for="item in EXPORT_TYPE_OPTIONS" :key="item.id" class="export-type">
          <input v-model="exportTypes" type="checkbox" :value="item.id" :disabled="exportRunning" />
          <span>{{ item.label }}</span>
          <em>{{ item.hint }}</em>
        </label>
      </div>
      <div v-if="exportRunning" class="export-progress">
        <el-progress
          :percentage="exportPercent"
          :status="exportPercent >= 100 ? 'success' : undefined"
          :stroke-width="10"
        />
        <p class="export-progress-text">
          {{ exportPhase }}<template v-if="exportTotal && exportPhase === '打包素材'">（{{ exportDone }}/{{ exportTotal }} 个素材）</template>
          <template v-else-if="exportPercent > 0"> {{ exportPercent }}%</template>
        </p>
      </div>
      <template #footer>
        <el-button :disabled="exportRunning" @click="exportDialogOpen = false">取消</el-button>
        <el-button type="primary" :loading="exportRunning" :disabled="!exportTypes.length" @click="runExport">
          {{ exportRunning ? '正在打包…' : '开始导出' }}
        </el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="versionsOpen"
      title="云端历史版本"
      width="min(92vw, 620px)"
      class="canvas-versions-dialog"
      destroy-on-close
    >
      <p class="ver-hint">
        这个画布每次保存后会自动备份一版到云端，保留最近 200 版。恢复会用选中的版本覆盖当前画布，
        覆盖前会先把当前内容备份一版，选错了还能再找回。
      </p>
      <div v-if="syncStatus" class="ver-sync">
        <span class="ver-sync-line">
          云端最新 <b>{{ syncStatus.cloudLatest ?? '—' }}</b>
          <template v-if="syncStatus.cloudLatestAt">（{{ formatVersionTime(syncStatus.cloudLatestAt) }}）</template>
          · {{ syncStatus.cloudNodeCount ?? 0 }} 节点
        </span>
        <span class="ver-sync-line">
          本地基础 <b>{{ syncStatus.localBase ?? 0 }}</b> · {{ syncStatus.localNodeCount ?? 0 }} 节点
        </span>
        <span class="ver-sync-tag" :class="{ warn: syncStateText !== '已同步' }">{{ syncStateText }}</span>
      </div>
      <div v-loading="versionsLoading" class="ver-list">
        <button
          v-for="item in versions"
          :key="item.version"
          type="button"
          class="ver-row"
          :class="{ picked: pickedVersion === item.version }"
          @click="pickedVersion = item.version"
        >
          <span class="ver-no">第 {{ item.version }} 版</span>
          <span class="ver-meta">{{ item.nodeCount }} 个节点 · {{ formatBytes(item.byteSize) }}</span>
          <span class="ver-by" :title="item.uploadedByName || ''">
            {{ item.uploadedByName || (item.uploadedBy ? '协作者 #' + item.uploadedBy : '') }}
          </span>
          <span class="ver-time">{{ formatVersionTime(item.createdAt) }}</span>
        </button>
        <p v-if="!versionsLoading && versions.length === 0" class="ver-empty">
          还没有历史版本。画布保存后会自动备份，稍等几秒再打开。
        </p>
      </div>
      <div v-if="versionTotal > VERSION_PAGE_SIZE" class="ver-pager">
        <span class="ver-pager-tip">共 {{ versionTotal }} 版，每页 {{ VERSION_PAGE_SIZE }} 版</span>
        <el-pagination
          layout="prev, pager, next"
          :total="versionTotal"
          :page-size="VERSION_PAGE_SIZE"
          :current-page="versionPage"
          :pager-count="5"
          :disabled="versionsLoading"
          small
          @current-change="onVersionPageChange"
        />
      </div>
      <template #footer>
        <div class="ver-foot">
          <button type="button" class="np-btn" @click="versionsOpen = false">关闭</button>
          <button type="button" class="np-btn primary" :disabled="!pickedVersion || restoring" @click="restoreVersion">
            {{ restoring ? '恢复中…' : '恢复这一版' }}
          </button>
        </div>
      </template>
    </el-dialog>

    <!-- 节点产物放大预览 -->
    <el-dialog
      v-model="previewOpen"
      class="node-preview-dialog"
      :show-close="false"
      width="min(92vw, 1280px)"
      top="4vh"
      destroy-on-close
    >
      <template #header>
        <div class="np-head">
          <span class="np-title">{{ previewData?.title || '产物预览' }}</span>
          <button
            v-if="previewData?.type === 'VIDEO' && previewNodeId"
            type="button"
            class="np-btn"
            title="截取当前播放位置的关键帧，放到画布上"
            @click="previewExtractFrame"
          >
            关键帧截取
          </button>
          <button type="button" class="np-close" title="关闭" @click="previewOpen = false">
            <el-icon :size="16"><Close /></el-icon>
          </button>
        </div>
      </template>
      <div
        v-if="previewData?.url"
        ref="previewStageRef"
        class="np-stage"
        :class="{
          zoomable: previewData.type === 'IMAGE',
          zoomed: previewView.scale > 1.01,
          dragging: previewDragging
        }"
        @wheel.prevent="onPreviewWheel"
        @pointerdown="onPreviewPointerDown"
        @pointermove="onPreviewPointerMove"
        @pointerup="onPreviewPointerUp"
        @pointercancel="onPreviewPointerUp"
        @dblclick="togglePreviewZoom"
      >
        <img
          v-if="previewData.type === 'IMAGE'"
          :src="previewData.url"
          alt="预览"
          draggable="false"
          :style="previewImageStyle"
        />
        <video
          v-else-if="previewData.type === 'VIDEO'"
          ref="previewVideoRef"
          :src="previewData.url"
          controls
          autoplay
        />
        <audio v-else-if="previewData.type === 'AUDIO'" :src="previewData.url" controls autoplay />
      </div>
      <p v-else class="np-empty">这个节点还没有产物。</p>
      <!-- 版本胶片条：点小图切版本，悬停小图右上角可把这一版移出节点 -->
      <div v-if="previewVersions.length > 1" class="np-filmstrip">
        <div
          v-for="(item, index) in previewVersions"
          :key="`${item.url}-${index}`"
          class="np-ver"
          :class="{ active: index === previewVersionIndex }"
        >
          <button
            type="button"
            class="np-ver-pick"
            :title="`第 ${index + 1} 版${index === previewVersionIndex ? '（当前）' : ''} · 点击切换`"
            @click="pickPreviewVersion(index)"
          >
            <img v-if="previewData?.type === 'IMAGE'" :src="previewUrl(item.url, 128)" alt="" draggable="false" />
            <video
              v-else-if="previewData?.type === 'VIDEO'"
              :src="`${item.url}#t=0.1`"
              muted
              playsinline
              preload="metadata"
            />
            <span v-else class="np-ver-audio"><el-icon :size="16"><Headset /></el-icon></span>
            <em>{{ index + 1 }}</em>
          </button>
          <button
            v-if="index !== previewVersionIndex"
            type="button"
            class="np-ver-del"
            title="把这一版移出节点"
            @click.stop="removePreviewVersion(index)"
          >
            <el-icon :size="10"><Close /></el-icon>
          </button>
        </div>
      </div>
      <template #footer>
        <div class="np-foot">
          <div v-if="previewData?.type === 'IMAGE'" class="np-zoom">
            <button type="button" class="np-zoom-btn" title="缩小" @click="zoomPreview(-1)">−</button>
            <span class="np-zoom-val">{{ Math.round(previewView.scale * 100) }}%</span>
            <button type="button" class="np-zoom-btn" title="放大" @click="zoomPreview(1)">+</button>
            <button type="button" class="np-btn sm" :disabled="previewView.scale <= 1.01" @click="resetPreviewView">
              适应窗口
            </button>
            <span class="np-hint">滚轮缩放 · 放大后拖动 · 双击复位</span>
          </div>
          <span v-else-if="previewData?.versions && previewData.versions.length > 1">
            第 {{ (previewData.versionIndex ?? previewData.versions.length - 1) + 1 }} / {{ previewData.versions.length }} 版
          </span>
          <button type="button" class="np-btn" @click="previewOpen = false">关闭</button>
        </div>
      </template>
    </el-dialog>

    <!-- 节点信息 -->
    <el-dialog v-model="infoOpen" title="节点信息" width="min(92vw, 560px)" class="node-info-dialog" destroy-on-close>
      <dl v-if="infoData" class="ni-list">
        <div><dt>类型</dt><dd>{{ infoData.type }}</dd></div>
        <div><dt>标题</dt><dd>{{ infoData.title || '—' }}</dd></div>
        <div><dt>状态</dt><dd>{{ infoData.status || 'IDLE' }}</dd></div>
        <div v-if="infoData.size"><dt>画幅</dt><dd>{{ infoData.size }}</dd></div>
        <div v-if="infoData.modelKey"><dt>模型</dt><dd>{{ infoData.modelKey }}</dd></div>
        <div v-if="infoData.quality"><dt>清晰度</dt><dd>{{ infoData.quality }}</dd></div>
        <div v-if="infoData.duration && infoData.type === 'VIDEO'"><dt>时长</dt><dd>{{ infoData.duration }}s</dd></div>
        <div v-if="infoData.versions && infoData.versions.length"><dt>产物版本</dt><dd>{{ infoData.versions.length }} 版（当前第 {{ (infoData.versionIndex ?? infoData.versions.length - 1) + 1 }} 版）</dd></div>
        <div v-if="infoData.assetId"><dt>关联资产</dt><dd>资产 #{{ infoData.assetId }}（已入库）</dd></div>
        <div v-if="infoLinked.length"><dt>连线资产</dt><dd>{{ infoLinked.map((item) => item.title || mediaLabel(item.type)).join('、') }}</dd></div>
        <div class="ni-prompt"><dt>提示词</dt><dd>{{ infoData.prompt || infoData.text || '—' }}</dd></div>
        <div v-if="infoData.error" class="ni-error"><dt>错误</dt><dd>{{ infoData.error }}</dd></div>
      </dl>
      <template #footer>
        <button type="button" class="np-btn" @click="infoOpen = false">关闭</button>
      </template>
    </el-dialog>

    <CanvasContextMenu
      v-if="assetMenu.open"
      :x="assetMenu.x"
      :y="assetMenu.y"
      :items="assetMenuItems"
      :z-index="3200"
      @run="runAssetMenu"
    />

    <input ref="fileInput" type="file" multiple accept="image/*,video/*,audio/*" hidden @change="onFilePicked" />
  </div>
</template>

<script setup lang="ts">
import { computed, markRaw, nextTick, onBeforeUnmount, onMounted, provide, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ConnectionLineType, ConnectionMode, SelectionMode, VueFlow, useVueFlow, type Edge, type Node } from '@vue-flow/core'
import { Background } from '@vue-flow/background'
import { MiniMap } from '@vue-flow/minimap'
import { ElLoading, ElMessage, ElMessageBox, ElNotification } from 'element-plus'
import {
  Aim,
  ArrowDown,
  ArrowLeft,
  Check,
  Clock,
  Close,
  Collection,
  Connection,
  CopyDocument,
  Delete,
  Download,
  Film,
  FolderAdd,
  FolderOpened,
  FullScreen,
  Headset,
  MagicStick,
  MoreFilled,
  Picture,
  Plus,
  Refresh,
  Scissor,
  Search,
  Tickets,
  Upload,
  User,
  VideoCamera,
  WarningFilled
} from '@element-plus/icons-vue'
import dayjs from 'dayjs'
import { agentApi, assetApi, canvasApi, desktopApi, fileApi, jobApi, modelApi, projectApi, skillApi } from '@/api'
import { apiErrorStatus } from '@/api/http'
import { apiErrorMessage } from '@/api/http'
import { notifyError } from '@/utils/notify'
import type { AssetView, CanvasNodeDto, CanvasVersionBrief, JobView, ModelView, MySkillView } from '@/api/types'
import CanvasNodeCard from '@/components/canvas/CanvasNodeCard.vue'
import Canvas3DStage from '@/components/canvas/Canvas3DStage.vue'
import CanvasDock from '@/components/canvas/CanvasDock.vue'
import CanvasAddMenu from '@/components/canvas/CanvasAddMenu.vue'
import CanvasZoomBar from '@/components/canvas/CanvasZoomBar.vue'
import CanvasAppearancePanel from '@/components/canvas/CanvasAppearancePanel.vue'
import CanvasShortcutsPanel from '@/components/canvas/CanvasShortcutsPanel.vue'
import CanvasPromptBar from '@/components/canvas/CanvasPromptBar.vue'
import CanvasUpscaleBar from '@/components/canvas/CanvasUpscaleBar.vue'
import CanvasTrimBar from '@/components/canvas/CanvasTrimBar.vue'
import CanvasGenerationHistory from '@/components/canvas/CanvasGenerationHistory.vue'
import CanvasContextMenu from '@/components/canvas/CanvasContextMenu.vue'
import CanvasAgentPanel from '@/components/canvas/CanvasAgentPanel.vue'
import CanvasMembersDialog from '@/components/canvas/CanvasMembersDialog.vue'
import CloudCollabPanel from '@/components/canvas/CloudCollabPanel.vue'
import CanvasTaskCapsule from '@/components/canvas/CanvasTaskCapsule.vue'
import CanvasPresence from '@/components/canvas/CanvasPresence.vue'
import StudioStepBar from '@/components/studio/StudioStepBar.vue'
import StudioGuide from '@/components/studio/StudioGuide.vue'
import {
  currentStudioStep,
  firstUnfinishedRequired,
  inferStudioDone,
  nextScriptHistory,
  parseStudioAssets,
  planStudioDelete,
  parseStudioNotes,
  splitScriptChunks,
  splitScriptScenes,
  STUDIO_STEPS,
  type ScriptChunk
} from '@/components/studio/steps'
import { ACTION_LABEL, type AgentAction } from '@/components/canvas/agent'
import type { ContextItem } from '@/components/canvas/contextMenu'
import {
  CANVAS_ACTIONS,
  CANVAS_BUSY,
  type Stage3DData,
  mediaDisplaySize,
  ratioForPixels,
  recordVersion,
  VERSIONED_TYPES,
  type CanvasActions,
  type CanvasNodeData,
  type MediaVersion,
  type RenderCamera,
  type RenderScript,
  type RenderShot,
  type ShotRow,
  type Stage3DState
} from '@/components/canvas/actions'
import { capabilityOf, COLOR_FOR_TYPE, isNodeKind, NODE_KINDS, specOf, type NodeKind } from '@/components/canvas/nodeRegistry'
import { previewSrc, previewUrl } from '@/components/canvas/mediaThumb'
import {
  DEFAULT_APPEARANCE,
  readAppearance,
  writeAppearance,
  type AppearanceState
} from '@/components/canvas/appearance'
import type { CanvasToolMode } from '@/components/canvas/toolMode'
import { useGraphHistory } from '@/composables/useGraphHistory'
import { exportCanvasZip } from '@/utils/canvasFile'
import { compilePromptReferences } from '@/utils/referenceCompile'
import { CanvasCollab, type CollabNodeState, type CollabOp, type CollabPeer, type CollabStatus } from '@/utils/collab'
import { graphFingerprint } from '@/utils/fingerprint'
import { useAuthStore } from '@/stores/auth'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
/** 当前登录用户 id：用于区分「自己保存」的 saved 广播，避免自己触发自己的补存。 */
const currentUserId = computed(() => Number(auth.user?.id ?? 0))
const { screenToFlowCoordinate, fitView, zoomIn, zoomOut, setViewport, getViewport, setCenter, updateNode, findNode: findGraphNode } =
  useVueFlow()

/** macOS 上系统 Edit 菜单会吃掉 ⌘C/⌘V，画布节点复制粘贴改用 ⌥⌘C/⌥⌘V。 */
const IS_MAC = /mac/i.test(navigator.userAgent)

const canvasId = computed(() => Number(route.params.canvasId))
const stageRef = ref<HTMLElement | null>(null)
const fileInput = ref<HTMLInputElement | null>(null)
const searchInput = ref<HTMLInputElement | null>(null)

const nodes = ref<any[]>([])
const edges = ref<any[]>([])
const nodeTypes: Record<string, any> = markRaw(
  Object.fromEntries(NODE_KINDS.map((kind) => [kind, markRaw(CanvasNodeCard)]))
)

const loading = ref(true)
const projectId = ref<number | null>(null)
const projectName = ref('')
/** 当前项目绑了云端项目（协同项目）才需要把素材补传云存储 */
const isCollabProject = ref(false)
const publishingAssets = ref(false)
const canvasName = ref('')
const editingProject = ref(false)
const projectNameDraft = ref('')
const projectNameInput = ref<HTMLInputElement | null>(null)
const canvases = ref<Array<{ id: number; name: string }>>([])
const initialViewport = ref({ x: 0, y: 0, zoom: 1 })
/** 本次进入画布时服务端存着的视口；null 表示这张画布还没存过 */
let savedViewport: { x: number; y: number; zoom: number } | null = null
/** 正在还原视口：这期间的 viewport-change 不是用户操作，不触发保存 */
let restoringViewport = false
let viewportSaveTimer: ReturnType<typeof setTimeout> | null = null
const zoom = ref(1)
const minimapVisible = ref(false)

const selectedIds = ref<string[]>([])
const models = ref<Record<string, ModelView[]>>({})
const skills = ref<MySkillView[]>([])
const enabledSkills = computed(() => skills.value.filter((item) => item.enabled))

/** 文档导入：选文件 → 后端抽正文 → 写进节点（文本/技能节点写 text，其他写 prompt）。 */
const textFileInput = ref<HTMLInputElement | null>(null)
const textFileTarget = ref<string | null>(null)
const textFileBusy = ref(false)
const filePreview = ref<{ open: boolean; name: string; text: string }>({ open: false, name: '', text: '' })

function importTextFile(nodeId: string) {
  if (!ensureEditable() || !findNode(nodeId)) {
    return
  }
  textFileTarget.value = nodeId
  textFileInput.value?.click()
}

async function onTextFilePicked(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  const node = textFileTarget.value ? findNode(textFileTarget.value) : null
  textFileTarget.value = null
  if (!file || !node || textFileBusy.value) {
    return
  }
  textFileBusy.value = true
  try {
    const extracted = await fileApi.extractText(file)
    const writesText = node.data.type === 'TEXT' || node.data.type === 'SKILL'
    if (writesText) {
      node.data.text = extracted.text
    } else {
      node.data.prompt = extracted.text
      node.data.promptOpen = true
    }
    node.data.file = {
      name: extracted.name,
      chars: extracted.chars,
      truncated: extracted.truncated,
      format: extracted.format
    }
    if (!node.data.title) {
      node.data.title = extracted.name.replace(/\.[^.]+$/, '')
    }
    commit()
    const tooLong = extracted.chars > 60 * 1024
      ? '；正文超过 60KB，生成请求会被后端限位挡住，建议按场拆开'
      : ''
    ElMessage.success(`已导入 ${extracted.name}：${extracted.chars} 字${extracted.truncated ? '（超长已截断）' : ''}${tooLong}`)
  } catch (e) {
    notifyError(apiErrorMessage(e))
  } finally {
    textFileBusy.value = false
  }
}

/** 查看节点里上传文档的全文（只读，不参与生成）。 */
function viewNodeFile(nodeId: string) {
  const node = findNode(nodeId)
  if (!node) {
    return
  }
  const readsText = node.data.type === 'TEXT' || node.data.type === 'SKILL'
  const text = String(readsText ? node.data.text ?? '' : node.data.prompt ?? '')
  filePreview.value = {
    open: true,
    name: String(node.data.file?.name || node.data.title || '文件内容'),
    text
  }
}

/** 技能节点刚上传/导入技能后要立刻出现在下拉里：重新拉一次「我的技能」。 */
async function reloadSkills() {
  try {
    skills.value = await skillApi.mine()
  } catch (e) {
    notifyError(apiErrorMessage(e))
  }
}

const saveState = ref<'saved' | 'dirty' | 'saving' | 'conflict'>('saved')
/** 当前用户在该画布所属项目里的角色：VIEWER 只读，EDITOR/OWNER 可编辑 */
const canvasRole = ref('OWNER')
const canEdit = computed(() => canvasRole.value !== 'VIEWER')
/** 画布乐观锁版本，由服务端返回，保存时原样回传 */
const canvasVersion = ref(0)
/** 当前画布绑定的云端画布 id：实时 op 里带上，云端/对端据此拒绝跨画布串房间 */
const canvasCloudId = ref<number | null>(null)
/** 拉库版本已被别人推进：暂停自动保存，等用户决定重新载入还是覆盖 */
const saveConflict = ref(false)
/**
 * 云端已经写库、前端却没能刷新（load 失败）：暂停保存。
 * 否则会拿「旧内存 + 新版本号」覆盖云端，且后端不会报 409。
 */
const needsReload = ref(false)
/** 导出压缩包（含素材）时禁用按钮，避免重复点击 */
const exporting = ref(false)
const saveLabel = computed(() => {
  if (!canEdit.value) {
    return '只读'
  }
  if (needsReload.value) {
    return '请刷新页面同步云端'
  }
  if (saveState.value === 'conflict') {
    return '有冲突，已暂停保存'
  }
  return saveState.value === 'saving' ? '保存中…' : saveState.value === 'dirty' ? '有未保存改动' : '已保存'
})

const appearance = ref<AppearanceState>(readAppearance())
const toolMode = ref<CanvasToolMode>('box-select')
/**
 * libTV 式交互：普通滚轮只平移画布，按住缩放键才缩放。
 * 缩放每帧触发 Vue Flow 全图相交计算，资产多时明显卡顿，所以不再让普通滚轮直接缩放。
 * 缩放键按平台取：macOS 是 ⌘（Meta）；Windows 上 Meta 是 Win 键、按不到也按不惯，
 * 改用 Alt。空格键两边一致：按住切平移，松开回到原来的工具。
 * appearance.wheelZoom 保留为旧习惯开关（用户主动开启才生效）。
 */
const zoomWithWheel = computed(() => appearance.value.wheelZoom)
const isMacPlatform = /Mac|iPhone|iPad|iPod/.test(navigator.platform || navigator.userAgent)
const zoomActivationKey = computed(() =>
  // Windows 习惯：按住 Ctrl 滚轮才是缩放，普通滚轮是滚动画布
  zoomWithWheel.value ? null : (isMacPlatform ? 'Meta' : 'Control')
)

/**
 * Windows 上 Alt + 滚轮缩放。
 *
 * Vue Flow 内置的 zoom-activation-key 靠 keydown/keyup 记「Alt 是否按着」，
 * 窗口还没被点过、或者先按住 Alt 再点回窗口时，那次 keydown 根本没进页面，
 * 滚轮就退化成平移，得先点一下画布再重新按 Alt。
 * 这里在捕获阶段直接读 wheel 事件自带的 altKey（系统给的实时状态），
 * 不看焦点、不依赖键盘事件，任何时候按住 Alt 滚轮都能缩放。
 */
function onStageWheelCapture(event: WheelEvent) {
  // Windows：Ctrl + 滚轮 = 缩放（普通滚轮交给 Vue Flow 滚动画布）
  if (zoomWithWheel.value || isMacPlatform || !event.ctrlKey) {
    return
  }
  const target = event.target as HTMLElement | null
  if (target?.closest('input, textarea, select, [contenteditable="true"], .nowheel, .vue-flow__minimap')) {
    return
  }
  event.preventDefault()
  event.stopPropagation()
  const stage = stageRef.value
  if (!stage) {
    return
  }
  // getViewport 的坐标原点在 .vue-flow 容器左上角，缩放中心按它的 rect 算才不偏
  const host = stage.querySelector<HTMLElement>('.vue-flow') ?? stage
  const rect = host.getBoundingClientRect()
  const current = getViewport()
  // 和 d3-zoom 的 wheelDelta 同一套换算，缩放速度和内置行为保持一致
  const normalize = event.deltaMode === 1 ? 0.05 : event.deltaMode ? 1 : 0.002
  const zoom = Math.min(2.6, Math.max(0.12, current.zoom * Math.pow(2, -event.deltaY * normalize)))
  if (!Number.isFinite(zoom) || zoom === current.zoom) {
    return
  }
  const px = event.clientX - rect.left
  const py = event.clientY - rect.top
  const ratio = zoom / current.zoom
  setViewport(
    { x: px - (px - current.x) * ratio, y: py - (py - current.y) * ratio, zoom },
    { duration: 0 }
  )
}

const holdSpace = ref(false)
const toolBeforeSpace = ref<CanvasToolMode>('box-select')

const addOpen = ref(false)
const appearanceOpen = ref(false)
const shortcutsOpen = ref(false)
const historyOpen = ref(false)
const assetsVisible = ref(false)
const membersOpen = ref(false)
/** 已绑定云端的协作成员面板（成员 / 邀请码 / 待审申请） */
const cloudCollabOpen = ref(false)
/** 待审批的加入申请数量：顶栏「协作」按钮角标，只有云端项目所有者会 >0 */
const pendingJoinCount = ref(0)
/** 凭邀请码提交申请后，等创建者批准的弹窗与轮询 */
const joinWaitingOpen = ref(false)
const joinPendingCode = ref('')
const joinPendingProject = ref('')

/** 协作方式选择：局域网共享 / 云端创建 / 云端加入 */
const collabModeOpen = ref(false)
const cloudConnecting = ref(false)
const inviteResultOpen = ref(false)
const inviteCode = ref('')
const joinCollabOpen = ref(false)
const joinCode = ref('')

/** 协作说明提示：首次点击弹出说明；之后已绑定云端项目直接看成员，否则先选协作方式。 */
const COLLAB_TIP_KEY = 'soartv.collab.tip.v4.seen'
function openMembers() {
  // 已经是协同项目：点「协作」就是看成员/审批，不需要再讲一遍协作方式
  if (isCollabProject.value) {
    cloudCollabOpen.value = true
    return
  }
  let seen = false
  try {
    seen = localStorage.getItem(COLLAB_TIP_KEY) === '1'
  } catch {
    seen = false
  }
  const openAfterTip = () => {
    collabModeOpen.value = true
  }
  if (seen) {
    openAfterTip()
    return
  }
  ElMessageBox.confirm(
    '协作让多人实时编辑同一张画布，有两种方式：<br><br>' +
      '<b>局域网共享</b>：同一 Wi-Fi / 网线下，开启共享后把地址发给同事即可一起改。<br>' +
      '<b>云端协同</b>：不在同一网络时用这个。发起方创建邀请码，同事凭码<b>提交加入申请</b>，创建者在「协作」里<b>批准后</b>才会进入同一个项目一起改。<br><br>' +
      '云端协同时每人用自己的账号；项目内容自动同步，视频等素材走云存储。',
    '协作说明',
    {
      dangerouslyUseHTMLString: true,
      confirmButtonText: '知道了，选择方式',
      cancelButtonText: '取消',
      type: 'info'
    }
  )
    .then(() => {
      try {
        localStorage.setItem(COLLAB_TIP_KEY, '1')
      } catch {
        // localStorage 不可用时忽略，下次仍会提示
      }
      openAfterTip()
    })
    .catch(() => {})
}

/* ---------- 云端协作：待审申请实时提醒 ---------- */
let collabPollTimer: ReturnType<typeof setInterval> | null = null
let lastPendingJoinIds = new Set<number>()
/** 轮询请求序号：面板里刚批准/拒绝过时，丢弃还在路上的旧结果，避免角标回跳到旧数字。 */
let collabPollSeq = 0

function stopCollabPolling() {
  if (collabPollTimer) {
    clearInterval(collabPollTimer)
    collabPollTimer = null
  }
}

/**
 * 轮询待审批申请（5 秒一次）。云端项目所有者的画布才会真正有数据；
 * 发现新申请时弹通知，同时顶栏「协作」按钮上显示角标。
 */
async function refreshPendingJoins(notifyNew: boolean) {
  if (!projectId.value || !isCollabProject.value) {
    return
  }
  const seq = ++collabPollSeq
  try {
    const state = await desktopApi.cloudCollab(projectId.value)
    if (seq !== collabPollSeq) {
      return
    }
    if (!state.isOwner) {
      stopCollabPolling()
      pendingJoinCount.value = 0
      lastPendingJoinIds = new Set()
      return
    }
    const list = state.pending ?? []
    if (notifyNew) {
      const fresh = list.filter((item) => !lastPendingJoinIds.has(item.id))
      if (fresh.length > 0) {
        const who = fresh.slice(0, 2).map((item) => item.nickname || item.username).join('、')
        ElNotification({
          title: '有人申请加入协作',
          message: `${who}${fresh.length > 2 ? ` 等 ${fresh.length} 人` : ''}想加入「${projectName.value || '这个项目'}」，点顶部「协作」审批。`,
          type: 'info',
          duration: 9000
        })
      }
    }
    lastPendingJoinIds = new Set(list.map((item) => item.id))
    pendingJoinCount.value = list.length
  } catch {
    // 云端暂时不可达：下一轮再试，不打扰用户
  }
}

function startCollabPolling() {
  stopCollabPolling()
  if (!projectId.value || !isCollabProject.value) {
    pendingJoinCount.value = 0
    lastPendingJoinIds = new Set()
    return
  }
  void refreshPendingJoins(false)
  collabPollTimer = setInterval(() => void refreshPendingJoins(true), 5000)
}

/** 面板内批准/拒绝后由它回传数量：立即更新角标，并丢弃可能晚到的旧轮询结果。 */
function onPanelPendingCount(count: number) {
  pendingJoinCount.value = count
  collabPollSeq += 1
}

watch([projectId, isCollabProject], () => startCollabPolling())

/** 局域网共享：关掉方式选择，打开本地成员面板 */
function chooseLocalCollab() {
  collabModeOpen.value = false
  membersOpen.value = true
}

/** 云端创建协作：同步当前项目到云端并生成邀请码 */
async function startCloudCollab() {
  if (cloudConnecting.value) return
  cloudConnecting.value = true
  const loading = ElLoading.service({ text: '正在同步项目到云端…', background: 'rgba(0,0,0,.35)' })
  try {
    const r = await desktopApi.cloudStartInvite({ projectId: projectId.value })
    collabModeOpen.value = false
    inviteCode.value = r.code || ''
    inviteResultOpen.value = true
  } catch (e) {
    notifyError(apiErrorMessage(e))
  } finally {
    loading.close()
    cloudConnecting.value = false
  }
}

/** 复制邀请码 */
async function copyInviteCode() {
  if (!inviteCode.value) return
  try {
    await navigator.clipboard.writeText(inviteCode.value)
    ElMessage.success('邀请码已复制')
  } catch {
    ElMessage.info(`邀请码：${inviteCode.value}`)
  }
}

/** 打开加入协作弹窗 */
function openJoinCollab() {
  collabModeOpen.value = false
  joinCode.value = ''
  joinCollabOpen.value = true
}

/** 凭邀请码加入对方的云端项目：本地新建一个与云端同名的协同项目，不往当前画布塞内容 */
async function doJoinCollab() {
  if (cloudConnecting.value || !joinCode.value.trim()) return
  cloudConnecting.value = true
  const loading = ElLoading.service({ text: '正在加入协作…', background: 'rgba(0,0,0,.35)' })
  try {
    // 先把当前画布落库：加入后要切到协同项目，不保存会丢掉这边的改动
    if (saveState.value === 'dirty' && canEdit.value) {
      await save()
    }
    // projectId 传 null：后端凭码从云端拉取项目，在本地新建一个「与云端同名」的承接项目。
    // 传当前项目 id 会把对方的内容塞进这个本地画布，项目库里也不会多出协同项目。
    const code = joinCode.value.trim()
    const r = await desktopApi.cloudJoinInvite({ code, projectId: null })
    joinCollabOpen.value = false
    // 邀请码只提交了申请：不建本地项目、不拉数据，等创建者批准
    if (r.status === 'PENDING') {
      startJoinWaiting(code, r.cloudProjectName || '')
      return
    }
    ElMessage.success(`已加入「${r.cloudProjectName || r.projectName || '协作项目'}」`)
    const target = r.canvases?.[0]?.canvasId
    if (target) {
      router.push(`/canvas/${target}`)
      return
    }
    if (r.projectId != null) {
      const canvases = await projectApi.canvases(r.projectId)
      if (canvases.length > 0) {
        router.push(`/canvas/${canvases[0].id}`)
      }
    }
  } catch (e) {
    notifyError(apiErrorMessage(e))
  } finally {
    loading.close()
    cloudConnecting.value = false
  }
}

/* ---------- 加入申请：等创建者批准，批准后自动进入 ---------- */
let joinStatusTimer: ReturnType<typeof setTimeout> | null = null
let joinStatusAttempts = 0

function stopJoinStatusPolling() {
  if (joinStatusTimer) {
    clearTimeout(joinStatusTimer)
    joinStatusTimer = null
  }
}

function startJoinWaiting(code: string, project: string) {
  joinPendingCode.value = code
  joinPendingProject.value = project
  joinWaitingOpen.value = true
  joinStatusAttempts = 0
  stopJoinStatusPolling()
  ElMessage.info('已提交加入申请，等创建者批准后自动进入')
  const tick = async () => {
    if (!joinWaitingOpen.value) {
      return
    }
    try {
      const status = await desktopApi.cloudJoinStatus(code)
      if (status.status === 'JOINED') {
        stopJoinStatusPolling()
        joinWaitingOpen.value = false
        await finishApprovedJoin(code)
        return
      }
      if (status.status === 'REJECTED') {
        stopJoinStatusPolling()
        joinWaitingOpen.value = false
        ElMessage.warning('创建者拒绝了这次加入申请')
        return
      }
      if (status.status === 'NONE') {
        stopJoinStatusPolling()
        joinWaitingOpen.value = false
        ElMessage.info('申请已失效，请重新用邀请码加入')
        return
      }
    } catch {
      // 网络抖动：保持等待，下一轮再查
    }
    joinStatusAttempts += 1
    if (joinStatusAttempts >= 240) {
      // 3 秒 × 240 ≈ 12 分钟：再久就没必要一直占着弹窗
      stopJoinStatusPolling()
      joinWaitingOpen.value = false
      ElMessage.info('等待超时，之后可以用同一个邀请码重新申请')
      return
    }
    joinStatusTimer = setTimeout(tick, 3000)
  }
  joinStatusTimer = setTimeout(tick, 1500)
}

function cancelJoinWaiting() {
  stopJoinStatusPolling()
  joinWaitingOpen.value = false
}

/** 批准后把本地承接项目补上：云端此时会返回 JOINED，再走一次完整加入。 */
async function finishApprovedJoin(code: string) {
  const loading = ElLoading.service({ text: '已批准，正在进入协同项目…', background: 'rgba(0,0,0,.35)' })
  try {
    const r = await desktopApi.cloudJoinInvite({ code, projectId: null })
    ElMessage.success(`已加入「${r.cloudProjectName || r.projectName || '协作项目'}」`)
    const target = r.canvases?.[0]?.canvasId
    if (target) {
      router.push(`/canvas/${target}`)
      return
    }
    if (r.projectId != null) {
      const canvases = await projectApi.canvases(r.projectId)
      if (canvases.length > 0) {
        router.push(`/canvas/${canvases[0].id}`)
      }
    }
  } catch (e) {
    notifyError(apiErrorMessage(e))
  } finally {
    loading.close()
  }
}

/** 实时协同：在线成员（不含自己）与连接状态 */
const peers = ref<CollabPeer[]>([])
const collabStatus = ref<CollabStatus>('offline')
const collabTitle = computed(() => {
  if (collabStatus.value === 'connecting') {
    return '正在连接协同…'
  }
  if (collabStatus.value === 'offline') {
    return '协同已断开，改动仍会保存；恢复连接后自动续上'
  }
  return peers.value.length ? `${peers.value.length + 1} 人在线` : '仅你一人在线'
})
const assetsLoading = ref(false)
const assets = ref<AssetView[]>([])
/** 本项目所有画布的媒体节点：@ 引用用（不查素材库）。 */
const projectMedia = ref<Array<{ id: string; canvasId: number; canvasName: string; type: string; url: string; title: string }>>([])
/** 素材抽屉的两段：本画布里的媒体，和公用资产库。 */
const assetTab = ref<'canvas' | 'library'>('canvas')
const uploadingAsset = ref(false)
const assetMenu = ref<{
  open: boolean
  x: number
  y: number
  kind: 'node' | 'asset'
  id: string
  type: string
  url: string
  title: string
  assetId?: number | null
}>({ open: false, x: 0, y: 0, kind: 'node', id: '', type: 'IMAGE', url: '', title: '', assetId: null })

type MediaItem = { id: string; type: string; url: string; title: string; assetId?: number | null }

/** 画布上真正带画面的节点，抽屉第一段就列这些。 */
const canvasMedia = computed<MediaItem[]>(() =>
  nodes.value
    .filter((node) => ['IMAGE', 'VIDEO', 'AUDIO'].includes(node.data?.type) && node.data?.url)
    .map((node) => ({
      id: node.id,
      type: node.data.type as string,
      url: node.data.url as string,
      title: (node.data.title as string) || '',
      assetId: (node.data.assetId as number | null) ?? null
    }))
)

const assetUrls = computed(() => new Set(assets.value.map((item) => item.url)))
const canvasJobs = ref<JobView[]>([])
const dragging = ref(false)

const searchOpen = ref(false)
const searchQuery = ref('')

const menu = ref<{ open: boolean; x: number; y: number; nodeId: string | null; point: { x: number; y: number } }>({
  open: false,
  x: 0,
  y: 0,
  nodeId: null,
  point: { x: 0, y: 0 }
})

/** 拖动连线在空白处松手时弹出的「引用该节点生成」菜单。 */
const connectMenu = ref<{
  open: boolean
  x: number
  y: number
  /** 松手处的画布坐标，新节点就长在这里 */
  flow: { x: number; y: number }
  sourceId: string
  handleType: 'source' | 'target'
}>({ open: false, x: 0, y: 0, flow: { x: 0, y: 0 }, sourceId: '', handleType: 'source' })

/** 画布视口，用于把节点坐标换算成屏幕坐标（浮动提示词条要贴着节点下方）。 */
const vp = ref({ x: 0, y: 0, zoom: 1 })
/** 提示词放大编辑弹窗：打开时暂停画布快捷键，避免 Delete/Esc 误触发。 */
const promptEditorOpen = ref(false)
/**
 * 右键唤起菜单期间不弹提示词条：右键只是为了操作节点，提示词条会贴着节点下方出现，
 * 既挡住菜单视野，也让人以为右键带出了编辑框。下次左键交互时自动恢复。
 */
const promptBarMuted = ref(false)
const pickConnectFor = ref<string | null>(null)
function closePrompt() {
  promptEditorOpen.value = false
  pickConnectFor.value = null
  nodes.value.forEach((node) => {
    node.selected = false
  })
  selectedIds.value = []
}

function togglePickConnect() {
  const node = promptNode.value
  if (!node) {
    return
  }
  // 点选连线要点画布上的节点，放大编辑弹窗必须先收起来，否则挡住画布点不到
  if (pickConnectFor.value !== node.id) {
    promptEditorOpen.value = false
  }
  pickConnectFor.value = pickConnectFor.value === node.id ? null : node.id
  notify(
    pickConnectFor.value ? '点另一个节点，把它连到当前节点' : '已退出点选连线',
    'info'
  )
}

const promptNode = computed<Node | null>(() => {
  if (promptBarMuted.value || selectedIds.value.length !== 1) {
    return null
  }
  const node = nodes.value.find((item) => item.id === selectedIds.value[0]) ?? null
  if (!node || !capabilityOf(node.data.type)) {
    return null
  }
  // 本地上传的素材节点没有要生成的提示词，选中只做查看/整理，不弹提示词条；
  // 音视频分离出来的音频是成品，同样不需要提示词条
  const data = node.data as CanvasNodeData
  if (data.uploaded || data.extracted || data.trimmed) {
    return null
  }
  // 音频节点只有「新建的空节点」才需要提示词条（用来生成配音）；
  // 已经有产物的（上传、分离、素材库插入或旧数据没标记的）一律不弹
  if (data.type === 'AUDIO' && (data.url || '').trim()) {
    return null
  }
  // 超分节点没有提示词，只有配置（分辨率 + 开始超分）
  if (data.type === 'UPSCALE') {
    return null
  }
  return node
})

/** 超分节点选中时的配置浮条（没有提示词，只放模型/清晰度/开始）。 */
const upscaleNode = computed<Node | null>(() => {
  if (promptBarMuted.value || selectedIds.value.length !== 1) {
    return null
  }
  const node = nodes.value.find((item) => item.id === selectedIds.value[0]) ?? null
  return node && node.data.type === 'UPSCALE' ? node : null
})

/** 浮条跟随的节点：普通生成节点用提示词条，超分节点用配置条，同一套位置算法。 */
const floatingNode = computed(() => promptNode.value ?? upscaleNode.value)

const PROMPT_BAR_GAP = 12
const PROMPT_BAR_BOTTOM_MARGIN = 88

function promptBarLayout(node: Node) {
  const spec = specOf(node.data.type)
  const style = (node.style ?? {}) as Record<string, unknown>
  const width = Number.parseFloat(String(style.width ?? '')) || spec.size.width
  const height = Number.parseFloat(String(style.height ?? '')) || spec.size.height
  const view = vp.value
  const scale = view.zoom || 1
  const viewportWidth = window.innerWidth
  const viewportHeight = window.innerHeight
  const available = Math.max(320, viewportWidth - 80)
  // 放大编辑已改为独立弹窗，浮条不再需要「展开」态，固定按常规宽度排布。
  // 超分配置条内容少，收窄一些，不跟着节点宽度铺得太长。
  const barWidth = node.data.type === 'UPSCALE'
    ? Math.round(Math.min(560, Math.max(420, width * scale * 1.2), available))
    : Math.round(Math.min(960, Math.max(820, width * scale * 1.5), available))
  const barHeight = 340
  // 挂进打组的节点 position 是相对背板的，屏幕定位一律用绝对坐标
  const pos = absPos(node)
  const nodeBottom = view.y + (pos.y + height) * scale
  return { view, scale, width, height, viewportWidth, viewportHeight, barWidth, barHeight, nodeBottom, nodeX: pos.x }
}

const promptBarBox = computed(() => {
  const node = floatingNode.value
  if (!node) {
    return null
  }
  const { view, scale, width, viewportWidth, barWidth, nodeBottom, nodeX } = promptBarLayout(node)

  let left = view.x + (nodeX + width / 2) * scale - barWidth / 2
  left = Math.min(Math.max(12, left), Math.max(12, viewportWidth - barWidth - 12))

  // 始终贴在节点下方，不再翻到节点上方；空间不够时由 ensurePromptBarBelow 平移画布。
  const top = Math.max(12, nodeBottom + PROMPT_BAR_GAP)
  return { left: Math.round(left), top: Math.round(top), width: Math.round(barWidth) }
})

/** 下方放不下时把画布往上挪，保证提示词条仍显示在节点下方且不挡住节点。 */
function ensurePromptBarBelow() {
  const node = floatingNode.value
  if (!node) {
    return
  }
  const { view, scale, barHeight, nodeBottom, viewportHeight } = promptBarLayout(node)
  const maxTop = Math.max(64, viewportHeight - barHeight - PROMPT_BAR_BOTTOM_MARGIN)
  const overflow = nodeBottom + PROMPT_BAR_GAP - maxTop
  if (overflow <= 0) {
    return
  }
  setViewport({ x: view.x, y: view.y - overflow, zoom: scale }, { duration: 180 })
}

watch(
  () => floatingNode.value?.id ?? null,
  (id) => {
    if (id) {
      void nextTick(ensurePromptBarBelow)
    }
  }
)

/** @ 引用本项目所有画布里的图片/视频/音频节点（不查素材库）。 */
/** 当前画布上每个素材被加入参考的次数（@ 面板里的「常用」排序用）。 */
const mentionUsageCounts = computed<Record<string, number>>(() => {
  const map: Record<string, number> = {}
  for (const node of nodes.value) {
    const refs = (node.data as CanvasNodeData).references
    if (!Array.isArray(refs)) {
      continue
    }
    for (const ref of refs) {
      if (ref?.url) {
        map[ref.url] = (map[ref.url] ?? 0) + 1
      }
    }
  }
  return map
})

const promptMediaNodes = computed(() => {
  const items: Array<{ id: string; type: string; url: string; title: string }> = []
  const seen = new Set<string>()
  const typeOk = (type: string) => ['IMAGE', 'VIDEO', 'AUDIO'].includes(type)
  // 先把当前画布内存里的节点算进来：刚新建、还没落盘的节点也要能 @ 到
  for (const node of nodes.value) {
    if (node.id === promptNode.value?.id) {
      continue
    }
    const data = node.data as CanvasNodeData
    const url = String(data?.url || '')
    if (!url || !typeOk(String(data?.type)) || seen.has(url)) {
      continue
    }
    seen.add(url)
    items.push({ id: node.id, type: String(data.type), url, title: String(data.title || '') })
  }
  for (const item of projectMedia.value) {
    if (!item.url || !typeOk(item.type) || seen.has(item.url)) {
      continue
    }
    seen.add(item.url)
    items.push({
      // 就是当前画布里的节点时用节点本身的 id（@ 引用后能补连线）；
      // 其它画布的素材才带画布前缀，避免和本画布同名节点撞 id。
      id: item.canvasId === canvasId.value ? item.id : `canvas-${item.canvasId}-${item.id}`,
      type: item.type,
      url: item.url,
      title: item.title || item.canvasName || ''
    })
  }
  return items
})

/**
 * 当前节点「关联的资产」：所有连到它的上游媒体节点。
 * 提示词条里单独列一条，和手动加入的参考素材区分开，避免连了线却看不见。
 */
const promptLinkedAssets = computed<MediaItem[]>(() => {
  const node = promptNode.value
  if (!node) {
    return []
  }
  const seenUrl = new Set<string>()
  return edges.value
    .filter((edge) => edge.target === node.id)
    .map((edge) => nodes.value.find((item) => item.id === edge.source))
    .filter(
      (item): item is NonNullable<typeof item> =>
        !!item && ['IMAGE', 'VIDEO', 'AUDIO'].includes(item.data?.type) && !!item.data?.url
    )
    .filter((item) => {
      const url = item.data.url as string
      if (seenUrl.has(url)) {
        return false
      }
      seenUrl.add(url)
      return true
    })
    .map((item) => ({
      id: item.id,
      type: item.data.type as string,
      url: item.data.url as string,
      title: (item.data.title as string) || ''
    }))
})

const history = useGraphHistory(60)
let suppressHistory = false
let hydrated = false
let applyingHistory = false
let saveTimer: ReturnType<typeof setTimeout> | null = null
let historyTimer: ReturnType<typeof setTimeout> | null = null
let enteringNodeId: string | null = null
const pollTimers = new Map<string, ReturnType<typeof setTimeout>>()

const inspectedNode = computed<any | null>(() => {
  if (selectedIds.value.length !== 1) {
    return null
  }
  return nodes.value.find((node) => node.id === selectedIds.value[0]) ?? null
})

const nodeMenu = computed(() => (menu.value.nodeId ? nodes.value.find((n) => n.id === menu.value.nodeId) ?? null : null))

const searchResults = computed(() => {
  const keyword = searchQuery.value.trim().toLowerCase()
  const list = nodes.value.filter((node) => {
    if (!keyword) {
      return true
    }
    const title = (node.data.title || '').toLowerCase()
    const label = specOf(node.data.type).label.toLowerCase()
    const prompt = (node.data.prompt || '').toLowerCase()
    return title.includes(keyword) || label.includes(keyword) || prompt.includes(keyword)
  })
  return list.slice(0, 8)
})

const menuItems = computed<ContextItem[]>(() => {
  if (menu.value.nodeId) {
    const node = nodeMenu.value
    const items: ContextItem[] = []
    // 右键的节点在选区里且选区不止一个时，菜单按「整批」给操作（复制 / 下载 / 删除）。
    const batchSize = selectedIds.value.includes(menu.value.nodeId) ? selectedIds.value.length : 1
    if (batchSize > 1) {
      items.push({ section: `已选 ${batchSize} 个节点` })
      items.push({ id: 'duplicate', label: `创建副本（${batchSize} 个）`, icon: CopyDocument, shortcut: '⌘D' })
      items.push({ id: 'copy', label: `复制 ${batchSize} 个节点`, icon: CopyDocument, shortcut: '⌘C' })
      const downloadable = nodes.value.filter((n) => selectedIds.value.includes(n.id) && n.data.url).length
      if (downloadable > 1) {
        items.push({ id: 'download', label: `下载 ${downloadable} 个结果`, icon: Download })
      }
      items.push({ divider: true } as ContextItem)
      items.push({ id: 'delete', label: `删除 ${batchSize} 个节点`, icon: Delete, danger: true, shortcut: 'Delete' })
      return items
    }
    if (node && specOf(node.data.type).capability) {
      items.push({ id: 'generate', label: node.data.status === 'ERROR' ? '重新生成' : '生成', icon: MagicStick, shortcut: '⌘↵' })
      items.push({ id: 'duplicate', label: '创建副本', icon: CopyDocument, shortcut: '⌘D' })
      items.push({ id: 'copy', label: '复制节点', icon: CopyDocument, shortcut: '⌘C' })
      items.push({ id: 'copy-prompt', label: '复制提示词', icon: CopyDocument, disabled: !node.data.prompt })
    } else {
      items.push({ id: 'duplicate', label: '创建副本', icon: CopyDocument, shortcut: '⌘D' })
      items.push({ id: 'copy', label: '复制节点', icon: CopyDocument, shortcut: '⌘C' })
    }
    if (node?.data.url) {
      items.push({ id: 'download', label: '下载结果', icon: Download })
    }
    items.push({ divider: true } as ContextItem)
    items.push({ id: 'delete', label: '删除节点', icon: Delete, danger: true, shortcut: 'Delete' })
    return items
  }
  const creatable = (['IMAGE', 'VIDEO', 'TEXT', 'AUDIO'] as NodeKind[]).map((kind) => ({
    id: `add-${kind}`,
    label: specOf(kind).label,
    icon: specOf(kind).icon as ContextItem['icon']
  }))
  return [
    { section: '创作节点' },
    ...creatable,
    { id: 'add-director', label: '导演台', icon: Collection },
    { id: 'add-SCRIPT', label: specOf('SCRIPT').label, icon: specOf('SCRIPT').icon as ContextItem['icon'] },
    { section: '编排' },
    { id: 'add-SKILL', label: specOf('SKILL').label, icon: specOf('SKILL').icon as ContextItem['icon'] },
    { id: 'add-CONFIG', label: specOf('CONFIG').label, icon: specOf('CONFIG').icon as ContextItem['icon'] },
    { section: '导入资源' },
    { id: 'upload', label: '上传', icon: Upload },
    { id: 'history', label: '从生成历史选择', icon: Clock },
    { id: 'assets', label: '素材库', icon: FolderOpened },
    { section: '画布' },
    { id: 'paste', label: '粘贴', icon: CopyDocument, shortcut: '⌘V', disabled: !nodeClipboard.value },
    { id: 'select-all', label: '全选', icon: CopyDocument, shortcut: '⌘A' },
    { id: 'fit', label: '适应画布', icon: FullScreen, shortcut: '⌘0' },
    { id: 'search', label: '搜索节点', icon: Search, shortcut: '⌘F' }
  ]
})

/** 连线松手菜单（对齐 libTV）：上游已有产出，这里挑一个下游节点类型接着生成。 */
const connectMenuItems = computed<ContextItem[]>(() => {
  const upstream = connectMenu.value.handleType === 'target'
  const add = (kind: NodeKind): ContextItem => ({
    id: `add-${kind}`,
    label: specOf(kind).label,
    icon: specOf(kind).icon as ContextItem['icon']
  })
  return [
    { heading: true, label: upstream ? '添加上游输入' : '引用该节点生成' },
    add('TEXT'),
    add('IMAGE'),
    add('VIDEO'),
    { id: 'add-edit', label: '智能剪辑', icon: Scissor, badge: 'Beta', disabled: true },
    { id: 'add-director', label: '导演台', icon: Collection },
    { id: 'add-scan', label: '逐帧拉片', icon: Film, badge: 'SD 2.5', badgeTone: 'model', disabled: true },
    add('AUDIO'),
    { id: 'add-SCRIPT', label: '脚本', icon: Tickets, chevron: true },
    { divider: true } as ContextItem,
    { id: 'add-ref', label: '参考节点', icon: Connection, disabled: true }
  ]
})

function runConnectMenu(id: string) {
  const pending = connectMenu.value
  connectMenu.value.open = false
  if (!id.startsWith('add-')) {
    return
  }
  const kind = id.slice(4)
  if (kind === 'director') {
    const newId = addNode('STAGE3D', {}, pending.flow)
    if (pending.handleType === 'target') {
      connectNodes(newId, pending.sourceId)
    } else {
      connectNodes(pending.sourceId, newId)
    }
    stage3dNodeId.value = newId
    stage3dOpen.value = true
    return
  }
  if (!isNodeKind(kind)) {
    return
  }
  const newId = addNode(kind, {}, pending.flow)
  if (pending.handleType === 'target') {
    connectNodes(newId, pending.sourceId)
  } else {
    connectNodes(pending.sourceId, newId)
  }
  notify('已创建并连线', 'success')
}

/* ---------- 载入与保存 ---------- */
onMounted(async () => {
  window.addEventListener('keydown', onKeydown)
  window.addEventListener('keyup', onKeyup)
  window.addEventListener('pointerdown', closeFloating, true)
  window.addEventListener('pointerdown', rememberPointerAlt, true)
  window.addEventListener('pointerdown', onCanvasMenuPointerDown)
  window.addEventListener('pointerdown', onPointerDownUnmutePromptBar)
  window.addEventListener('pointerup', onPointerUpUnmutePromptBar)
  await load()
  // 云端有新内容时自动拉取（离线/漏 op 时不用手动对齐）
  cloudPullTimer = setInterval(() => void checkCloudPull(), 120_000)
})

onBeforeUnmount(() => {
  if (cloudPullTimer) {
    clearInterval(cloudPullTimer)
    cloudPullTimer = null
  }
  // 离开画布：只有本地库没被外部改过（版本与前端基准一致）才把未保存改动写回，
  // 否则页面里可能是旧内容（比如云端/别处已清理过），保存会把旧数据又推回去。
  // 推送云端时以库里的最新数据为准，不拿旧内存覆盖。
  if (hydrated && canEdit.value) {
    void (async () => {
      try {
        let libraryVersion: number | null = null
        try {
          const detail = await canvasApi.detail(canvasId.value)
          libraryVersion = detail?.canvas?.version ?? null
        } catch {
          // 拿不到库版本：保守起见不写回旧内存
        }
        const sameBase = libraryVersion != null && libraryVersion === canvasVersion.value
        if (saveState.value === 'dirty' && sameBase) {
          // save() 内部就是同步推云，成功才落库；这里不再额外 cloudPush 一次
          await save()
        }
        if (isCollabProject.value) {
          // 离开画布：检查有没有未推改动，有才推（后端按内容指纹判断，没改动不会白增版本）
          await desktopApi.cloudSyncIfChanged(canvasId.value)
        }
      } catch {
        // 离开时推送失败：后台定时扫描/下次保存会补
      }
    })()
  }
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener('keyup', onKeyup)
  window.removeEventListener('pointerdown', closeFloating, true)
  window.removeEventListener('pointerdown', rememberPointerAlt, true)
  window.removeEventListener('pointerdown', onCanvasMenuPointerDown)
  window.removeEventListener('pointerdown', onPointerDownUnmutePromptBar)
  window.removeEventListener('pointerup', onPointerUpUnmutePromptBar)
  if (saveTimer) {
    clearTimeout(saveTimer)
  }
  if (historyTimer) {
    clearTimeout(historyTimer)
  }
  if (viewportIdleTimer) {
    clearTimeout(viewportIdleTimer)
  }
  if (viewportIdleRaf) {
    cancelAnimationFrame(viewportIdleRaf)
  }
  if (viewportSaveTimer) {
    clearTimeout(viewportSaveTimer)
  }
  // 保存重试定时器必须清：否则离开画布后闭包仍持有 nodes/edges，
  // 每 3 秒继续发一次 save 请求（只有刷新整页才停）。
  if (saveRetryTimer) {
    clearTimeout(saveRetryTimer)
    saveRetryTimer = null
  }
  pollTimers.forEach((timer) => clearTimeout(timer))
  pollTimers.clear()
  stopCollabPolling()
  stopJoinStatusPolling()
  stopCollab()
})

function defaultData(type: string): CanvasNodeData {
  const data: CanvasNodeData = {
    type,
    title: '',
    status: 'IDLE',
    prompt: '',
    negativePrompt: '',
    modelKey: '',
    size: type === 'VIDEO' ? '1280x720' : '1792x1024',
    duration: '5',
    skillId: null,
    voice: 'alloy',
    format: 'mp3',
    text: '',
    url: '',
    assetId: null,
    jobId: null,
    progress: 0,
    error: '',
    promptOpen: false,
    quality: type === 'VIDEO' ? '720P' : type === 'AUDIO' ? '标准' : '2K',
    count: '1',
    referenceMode: 'all',
    // 生成音频默认开启（只有显式关掉才是 'off'）
    generateAudio: 'on',
    references: []
  }
  if (type === 'SCRIPT') {
    data.shots = []
  }
  if (type === 'CONFIG') {
    data.config = { size: '1024x1024', negativePrompt: '', suffix: '', prefix: '' }
  }
  return data
}

/** 早期 demo 数据里有 PROMPT / STORYBOARD / CHARACTER 等旧类型，
 *  没注册节点组件时会退化成 Vue Flow 默认节点，顶/底各挂一个白点端口，
 *  连线看着像跟卡片没接上。这里统一折算成现在的节点类型。 */
const LEGACY_TYPE: Record<string, NodeKind> = {
  PROMPT: 'TEXT',
  NOTE: 'TEXT',
  CHARACTER: 'IMAGE',
  STORYBOARD: 'SCRIPT',
  SHOT: 'IMAGE',
  ASSET: 'IMAGE'
}

function normalizeType(raw: string): NodeKind {
  return isNodeKind(raw) ? raw : LEGACY_TYPE[raw] ?? 'TEXT'
}

function toFlowNode(node: CanvasNodeDto): Node {
  const kind = normalizeType(node.type)
  const spec = specOf(kind)
  // 只要保存的宽高是有效正数就照用：竖屏节点只有 176 宽，用 spec.min（288）去校验
  // 会把 176×313 换成 384×313，看起来就是个正方形。
  let width = node.width && node.width > 0 ? Math.round(node.width) : spec.size.width
  let height = node.height && node.height > 0 ? Math.round(node.height) : spec.size.height
  // 只有真实的产物尺寸才覆盖保存的宽高；空节点保留用户保存时的尺寸
  // （选了 9:16 的竖屏节点、或手动调整过的尺寸，重新进入画布不会被改回横屏）。
  if (VERSIONED_TYPES.has(kind)) {
    const data = node.data as CanvasNodeData | null
    const display = mediaDisplaySize(data?.mediaSize)
    if (display) {
      width = display.width
      height = display.height
    }
  }
  const data = {
    ...defaultData(kind),
    ...(node.data ?? {}),
    type: kind,
    title: node.title ?? (node.data as any)?.title ?? '',
    status: node.status || 'IDLE'
  } as CanvasNodeData
  // 旧数据回填：媒体节点已有产物、但没有生成痕迹（无 jobId、无提示词）的都是
  // 本地上传/素材库插入的素材（含提取音频、截帧的衍生产物），选中不出提示词条。
  if (VERSIONED_TYPES.has(kind) && data.url && !data.jobId && !(data.prompt || '').trim()) {
    data.uploaded = true
  }
  // 打组成员：parentNode 存在 data 里，恢复父子关系后坐标按背板相对定位
  const parentKey = (data.parentNode as string | undefined) || undefined
  return {
    id: node.key,
    type: kind,
    position: { x: node.x, y: node.y },
    style: { width: `${width}px`, height: `${height}px` },
    data,
    parentNode: parentKey
  }
}

function toFlowEdge(edge: { key: string; source: string; target: string; sourceHandle?: string | null; targetHandle?: string | null }) {
  return {
    id: edge.key,
    source: edge.source,
    target: edge.target,
    sourceHandle: edge.sourceHandle ?? undefined,
    targetHandle: edge.targetHandle ?? undefined,
    ...EDGE_STYLE
  }
}

async function load() {
  loading.value = true
  selectedIds.value = []
  closeCanvasMenu()
  // 切画布 / 整图重载前先断开旧协同并丢掉待发差异：否则 nodes 被替换后 60ms 的
  // flush 会拿旧画布的基线把新画布整图算成一串 node.add/remove，广播进旧画布房间
  // （局域网成员、同浏览器标签页会直接应用 → 跨画布污染）。stopCollab 内部已清 flushTimer。
  stopCollab()
  // 上一张画布排着的防抖保存必须掐掉：否则切换画布后的第一枪会把新画布的
  // 视口/节点写成旧画布那一刻的状态
  if (viewportSaveTimer) {
    clearTimeout(viewportSaveTimer)
    viewportSaveTimer = null
  }
  if (saveTimer) {
    clearTimeout(saveTimer)
    saveTimer = null
  }
  let loaded = true
  try {
    // 必须先把模型缓存清掉再铺节点：节点挂载时会立刻请求模型，
    // 晚一步清空会把已经回来的结果 wipe 掉，卡片就一直显示「未配置模型」。
    models.value = {}
    const detail = await canvasApi.detail(canvasId.value)
    projectId.value = detail.canvas.projectId
    canvasName.value = detail.canvas.name
    // 记住这个项目最后打开的画布：从项目库再进来时回到这张，而不是永远第一张。
    // 后端持久化一份（App 重启端口变化时 localStorage 按 origin 隔离会丢，靠它兜底）。
    try {
      localStorage.setItem(`soartv.lastCanvas.${projectId.value}`, String(canvasId.value))
    } catch {
      // 隐身模式写不了，忽略
    }
    void projectApi.setLastCanvas(projectId.value, canvasId.value).catch(() => {})
    // 角色决定能不能写；版本号决定这次保存会不会把别人的改动盖掉
    canvasRole.value = detail.role || 'OWNER'
    canvasVersion.value = detail.canvas.version ?? 0
    canvasCloudId.value = detail.canvas.cloudCanvasId ?? null
    saveConflict.value = false
    // 新画布刚从库里读出来：清掉上一张画布残留的「未保存」状态，
    // 否则 autoCloudAlign 会因为 saveState=dirty 直接跳过、进入时不先拉云端
    saveState.value = 'saved'
    nodes.value = detail.nodes.map(toFlowNode)
    edges.value = detail.edges.map(toFlowEdge)
    // 老节点可能没有 mediaSize，异步探测产物真实比例后再校正一次节点高度。
    nodes.value.forEach((node) => fitNodeToMedia(node.id))
    // 超分节点尺寸跟关联视频节点保持一致（重新进入画布也要对齐）
    syncAllUpscaleSizes()
    savedViewport = null
    if (detail.canvas.viewport) {
      try {
        initialViewport.value = JSON.parse(detail.canvas.viewport)
        savedViewport = { ...initialViewport.value }
      } catch {
        initialViewport.value = { x: 0, y: 0, zoom: 1 }
      }
    }
    zoom.value = initialViewport.value.zoom || 1
    vp.value = { ...initialViewport.value }
    skillApi
      .mine()
      .then((rows) => (skills.value = rows))
      .catch(() => undefined)
    canvases.value = await projectApi.canvases(detail.canvas.projectId)
    void loadProjectMedia()
    const projects = await projectApi.list({ page: 1, size: 100 })
    const currentProject = projects.records.find((p) => p.id === detail.canvas.projectId)
    projectName.value = currentProject?.name ?? ''
    isCollabProject.value = !!currentProject?.cloudProjectId
    openProgress.phase = '加载本地内容'
    openProgress.percent = 45
    hydrated = false
    await nextTick()
    hydrated = true
    primeContentFingerprints()
    // 老音频节点是 16:9 建的：加载后统一到 21:9（图形数据会随这次加载自动保存）
    normalizeAudioNodeSizes()
    suppressHistory = true
    history.reset(snapshot())
    await nextTick()
    // 节点首次量尺寸会再触发一次 structureKey，等一下再放开，免得开局就多一步历史
    setTimeout(() => {
      suppressHistory = false
    }, 500)
    // 有上次保存的视口就显式还原（default-viewport 只在组件首次挂载时读一次，
    // 刷新或切换画布都不会重放，之前就是退回 (0,0,1)）；只有空白/新画布才自动适应
    if (savedViewport) {
      await applySavedViewport()
      // 保存的视口可能落在节点范围之外（比如另一台机器存了原点视口）：看不到任何节点就自动适应，
      // 否则用户会以为画布是空白的。
      if (nodes.value.length > 0 && !viewportCoversNodes()) {
        fitView({ padding: 0.16, duration: 280 })
      }
    } else if (nodes.value.length > 0) {
      setTimeout(() => fitView({ padding: 0.16, duration: 280 }), 120)
    }
    // 本地空画布且没绑云端（同名副本场景）：先按名字自动补绑一次，再对齐
    if (!detail.canvas.cloudCanvasId && isCollabProject.value) {
      try {
        const bind = await desktopApi.cloudAutoBind(canvasId.value)
        if (bind.bound) {
          detail.canvas.cloudCanvasId = bind.cloudCanvasId
        }
      } catch {
        // 补绑失败不阻塞打开
      }
    }
    // 协同画布打开后自动对齐一次云端：以云端/资产表里的地址为准，
    // 不用用户去找「云端对齐」按钮；这里等待完成，避免第一次进入时先看到空白画布
    openProgress.phase = '同步云端'
    openProgress.percent = 70
    // 每次进入画布都重新对比一次云端版本（切换画布后也要）
    cloudAlignDone = false
    await autoCloudAlign()
    openProgress.percent = 95
  } catch (e) {
    loaded = false
    notifyError(apiErrorMessage(e))
  } finally {
    loading.value = false
    openProgress.percent = 100
    openProgress.phase = '完成'
    setTimeout(() => {
      if (openProgress.percent >= 100) {
        openProgress.active = false
      }
    }, 260)
  }
  // 载入完成后再决定外壳：纯画布是默认，工作流画布自动进工作台
  applyInitialCanvasMode()
  // 刷新/重新进入画布时，轮询定时器是内存态、不会随画布恢复。
  // 把持久化的 RUNNING 节点按后端 job 真实状态对账，避免"生成成功却一直转圈"。
  void reconcileRunningJobs()
  // 任务胶囊：进入画布就拉本画布的任务；没有任务时组件自身不渲染
  void loadJobs()
  await nextTick()
  await applyEntryPreset()
  // 图铺好了再接协同：避免把「刚载入的整图」当成一批新增 op 广播出去
  startCollab()
  if (loaded) {
    needsReload.value = false
  }
  return loaded
}

/**
 * 对账所有卡在 RUNNING 的节点：查后端 job 真实状态并同步。
 * 覆盖三种历史遗留：job 已成功但状态没落库、产物没回填、刷新后轮询丢失。
 */
async function reconcileRunningJobs() {
  const pending = nodes.value.filter((node) => node.data.status === 'RUNNING' && node.data.jobId)
  if (!pending.length) {
    return
  }
  await Promise.all(
    pending.map(async (node) => {
      const jobId = Number(node.data.jobId)
      if (!jobId) {
        return
      }
      try {
        const job = await jobApi.get(jobId)
        // jobId 在各自本地库自增，跨机必然撞号：只有「本机这张画布、这个节点」的任务
        // 才允许拿来做对账，否则会把协作者的任务/产物套到自己节点上
        if (
          (job.canvasId != null && Number(job.canvasId) !== Number(canvasId.value)) ||
          (job.nodeKey && job.nodeKey !== node.id)
        ) {
          return
        }
        if (job.status === 'SUCCEEDED') {
          applyResult(node, job)
        } else if (job.status === 'FAILED' || job.status === 'CANCELED') {
          node.data.status = 'ERROR'
          node.data.error = job.errorMessage || '任务已取消（重新打开画布时同步）'
          commit()
        } else if (job.status === 'RUNNING' || job.status === 'QUEUED') {
          // 后端还在跑，续上轮询把结果接回来
          node.data.progress = job.progress ?? node.data.progress
          pollJob(jobId, node.id)
        }
      } catch {
        // 查不到 job：多半是协作者在对方机器上发起的任务（本机库里没有这条记录）。
        // 保持 RUNNING 不动，交给实时 node 事件 / 云端快照收敛。
        // 以前这里直接标 ERROR，会把对方正在生成的任务改成失败，还会把 ERROR 广播回去。
        return
      }
    })
  )
}

const ENTRY_TYPES = NODE_KINDS

/**
 * 还原上次的视口。Vue Flow 的 default-viewport 只在首次挂载时生效，
 * 所以这里显式 setViewport，并校验是否真的落地（画布尺寸未算好时会吃第一枪）。
 */
async function applySavedViewport() {
  const target = savedViewport
  if (!target) {
    return
  }
  restoringViewport = true
  const targetZoom = target.zoom || 1
  for (let attempt = 0; attempt < 4; attempt += 1) {
    await nextTick()
    setViewport({ x: target.x, y: target.y, zoom: targetZoom }, { duration: 0 })
    const now = getViewport()
    if (
      Math.abs(now.x - target.x) < 1 &&
      Math.abs(now.y - target.y) < 1 &&
      Math.abs(now.zoom - targetZoom) < 0.01
    ) {
      break
    }
    await new Promise((resolve) => setTimeout(resolve, 80))
  }
  zoom.value = targetZoom
  vp.value = { x: target.x, y: target.y, zoom: targetZoom }
  setTimeout(() => {
    restoringViewport = false
  }, 200)
}

/** 当前视口是否至少能看到一个节点：用来识别「存了一个远处的视口导致看起来空白」。 */
function viewportCoversNodes(): boolean {
  const v = getViewport()
  const zoom = v.zoom || 1
  const left = -v.x / zoom
  const top = -v.y / zoom
  const right = left + window.innerWidth / zoom
  const bottom = top + window.innerHeight / zoom
  return nodes.value.some((node) => {
    const x = Number(node.position?.x ?? 0)
    const y = Number(node.position?.y ?? 0)
    const width = parseFloat(String((node as any).style?.width ?? '')) || 200
    const height = parseFloat(String((node as any).style?.height ?? '')) || 200
    return x + width > left && x < right && y + height > top && y < bottom
  })
}

/** 平移/缩放停下 1.2 秒后存一次视口：只拖不生成，也要记住最后位置。 */
function scheduleViewportSave() {
  if (!hydrated || !canEdit.value || saveConflict.value) {
    return
  }
  if (viewportSaveTimer) {
    clearTimeout(viewportSaveTimer)
  }
  viewportSaveTimer = setTimeout(async () => {
    viewportSaveTimer = null
    try {
      // 视口只记位置：走轻量接口，不产生版本、不推云端快照
      await canvasApi.updateViewport(canvasId.value, JSON.stringify(getViewport()))
    } catch {
      // 记位置失败无所谓，下次滑动再试
    }
  }, 1200)
}

async function applyEntryPreset() {
  const raw = route.query.add
  const type = typeof raw === 'string' ? raw.toUpperCase() : ''
  if (!type || !ENTRY_TYPES.includes(type as NodeKind)) {
    return
  }
  if (!nodes.value.some((node) => node.data.type === type)) {
    addNode(type)
  }
  const query = { ...route.query }
  delete query.add
  await router.replace({ query })
}

function nodeSize(node: any) {
  const spec = specOf(node.data.type)
  const styleWidth = parseFloat(String(node.style?.width ?? ''))
  const styleHeight = parseFloat(String(node.style?.height ?? ''))
  return {
    width: Math.round(styleWidth || node.dimensions?.width || spec.size.width),
    height: Math.round(styleHeight || node.dimensions?.height || spec.size.height)
  }
}

function nodeDtoOf(node: any): CanvasNodeDto {
  const size = nodeSize(node)
  return {
    key: node.id,
    type: node.data.type,
    title: node.data.title ?? null,
    x: Math.round(node.position.x),
    y: Math.round(node.position.y),
    width: size.width,
    height: size.height,
    zIndex: 0,
    status: node.data.status ?? 'IDLE',
    data: { ...node.data }
  }
}

function edgeDtoOf(edge: any) {
  return {
    key: edge.id,
    source: edge.source,
    target: edge.target,
    sourceHandle: (edge.sourceHandle as string) ?? null,
    targetHandle: (edge.targetHandle as string) ?? null,
    label: typeof edge.label === 'string' ? edge.label : null,
    data: null
  }
}

/** 节点内容指纹（不含位置/状态/进度）：只有内容变化才更新 updatedAt，移动不算操作记录。 */
const contentFingerprints = new Map<string, string>()
function contentFingerprint(node: any): string {
  const data = node?.data ?? {}
  const { updatedAt, updatedBy, status, progress, error, jobId, genStage, ...rest } = data
  return JSON.stringify(rest)
}
function primeContentFingerprints() {
  contentFingerprints.clear()
  for (const node of nodes.value) {
    contentFingerprints.set(node.id, contentFingerprint(node))
  }
}
function stampContentUpdates() {
  const now = Date.now()
  const me = creatorTag()
  for (const node of nodes.value) {
    const fingerprint = contentFingerprint(node)
    const previous = contentFingerprints.get(node.id)
    if (previous === undefined) {
      contentFingerprints.set(node.id, fingerprint)
      continue
    }
    if (previous !== fingerprint) {
      contentFingerprints.set(node.id, fingerprint)
      node.data.updatedAt = now
      node.data.updatedBy = me
    }
  }
}

function serializeNodes(): CanvasNodeDto[] {
  return nodes.value.map(nodeDtoOf)
}

function serializeEdges() {
  return edges.value.map(edgeDtoOf)
}

function snapshot() {
  return JSON.stringify({ nodes: serializeNodes(), edges: serializeEdges() })
}

/* ---------- 实时协同 ---------- */

/** 这些字段是本机生成状态：同步过去只会让对方卡在假进度上，产物 url 才需要同步。 */
const SYNC_SKIP = new Set(['status', 'progress', 'error', 'jobId'])

interface NodeSync {
  x: number
  y: number
  w: number
  h: number
  data: Record<string, unknown>
}

let collab: CanvasCollab | null = null
let collabCanvasId = 0
/** >0 表示正在应用远端 op：此时不回发、不保存、不记历史 */
let remoteDepth = 0
let flushTimer: ReturnType<typeof setTimeout> | null = null
let syncBaseline = new Map<string, NodeSync>()
let edgeBaseline = new Set<string>()
let lastCursor: { x: number; y: number } | null = null

/** 远端选区的定位基准：节点在画布坐标系里的位置与尺寸。 */
const nodeBoxes = computed(() => {
  const boxes: Record<string, { x: number; y: number; width: number; height: number }> = {}
  for (const node of nodes.value) {
    const size = nodeSize(node)
    const pos = absPos(node)
    boxes[node.id] = { x: pos.x, y: pos.y, width: size.width, height: size.height }
  }
  return boxes
})

function initialOf(name: string) {
  return (name || '?').trim().slice(0, 1).toUpperCase()
}

function captureNode(node: any): NodeSync {
  const size = nodeSize(node)
  const data: Record<string, unknown> = {}
  for (const [key, value] of Object.entries(node.data ?? {})) {
    if (!SYNC_SKIP.has(key)) {
      data[key] = value
    }
  }
  return { x: Math.round(node.position.x), y: Math.round(node.position.y), w: size.width, h: size.height, data }
}

/** 基线 = 上一次同步后的状态，用来算差异，也用来避免把远端改动回发出去。 */
function rebuildBaseline() {
  syncBaseline = new Map()
  for (const node of nodes.value) {
    syncBaseline.set(node.id, captureNode(node))
  }
  edgeBaseline = new Set(edges.value.map((edge) => edge.id))
}

function sameValue(a: unknown, b: unknown) {
  return a === b || JSON.stringify(a) === JSON.stringify(b)
}

/** 把本地图差异翻译成节点级 op：只带变了的字段，拖动一个节点不会把整张画布发出去。 */
function flushCollabOps() {
  if (!collab || !collab.canSendOps) {
    rebuildBaseline()
    return
  }
  // 连接不可用时不要推进基线：这些差异必须留着，等重连后补发。
  // 原来这里照样更新基线，断线窗口内的改动就被当成「已同步」永久丢了。
  if (!collab.isOpen) {
    return
  }
  const ops: CollabOp[] = []
  const nextNodes = new Map<string, NodeSync>()
  for (const node of nodes.value) {
    const current = captureNode(node)
    nextNodes.set(node.id, current)
    const previous = syncBaseline.get(node.id)
    if (!previous) {
      ops.push({ k: 'node.add', id: node.id, node: nodeDtoOf(node) })
      continue
    }
    const patch: Extract<CollabOp, { k: 'node.patch' }> = { k: 'node.patch', id: node.id }
    if (previous.x !== current.x || previous.y !== current.y) {
      patch.pos = { x: current.x, y: current.y }
    }
    if (previous.w !== current.w || previous.h !== current.h) {
      patch.size = { w: current.w, h: current.h }
    }
    const dataPatch: Record<string, unknown> = {}
    for (const [key, value] of Object.entries(current.data)) {
      if (!sameValue(previous.data[key], value)) {
        dataPatch[key] = value
      }
    }
    for (const key of Object.keys(previous.data)) {
      if (!(key in current.data)) {
        // null 表示这个字段被删掉了：远端要跟着删，而不是留一个空串
        dataPatch[key] = null
      }
    }
    if (Object.keys(dataPatch).length) {
      patch.data = dataPatch
    }
    if (patch.pos || patch.size || patch.data) {
      ops.push(patch)
    }
  }
  for (const id of syncBaseline.keys()) {
    if (!nextNodes.has(id)) {
      ops.push({ k: 'node.remove', id })
    }
  }
  const nextEdges = new Set<string>()
  for (const edge of edges.value) {
    nextEdges.add(edge.id)
    if (!edgeBaseline.has(edge.id)) {
      ops.push({ k: 'edge.add', id: edge.id, edge: edgeDtoOf(edge) })
    }
  }
  for (const id of edgeBaseline) {
    if (!nextEdges.has(id)) {
      ops.push({ k: 'edge.remove', id })
    }
  }
  syncBaseline = nextNodes
  edgeBaseline = nextEdges
  for (const op of ops) {
    // 带上云端画布身份：云端房间/对端桥接据此拒绝别的画布串进来的内容
    ;(op as CollabOp & { canvasId?: number }).canvasId = canvasCloudId.value ?? undefined
    collab.send(op)
  }
}

/** 拖动时 deep watch 会连发几十次，攒 60ms 再算差异。 */
function scheduleCollabFlush() {
  if (flushTimer) {
    return
  }
  flushTimer = setTimeout(() => {
    flushTimer = null
    flushCollabOps()
  }, 60)
}

/** 节点还没到时先收到的 patch：等 node.add 到达后合并重放，不能直接丢。 */
const pendingPatches = new Map<string, Extract<CollabOp, { k: 'node.patch' }>>()

function mergePendingPatch(
  previous: Extract<CollabOp, { k: 'node.patch' }> | undefined,
  next: Extract<CollabOp, { k: 'node.patch' }>
): Extract<CollabOp, { k: 'node.patch' }> {
  if (!previous) {
    return next
  }
  return {
    k: 'node.patch',
    id: next.id,
    pos: next.pos ?? previous.pos,
    size: next.size ?? previous.size,
    data: { ...(previous.data ?? {}), ...(next.data ?? {}) }
  }
}

function applyRemoteOp(op: CollabOp) {
  switch (op.k) {
    case 'node.add': {
      if (nodes.value.some((node) => node.id === op.id)) {
        return
      }
      nodes.value.push(toFlowNode(op.node as CanvasNodeDto))
      // 之前因节点不存在被暂存的补丁，现在可以应用了
      const patch = pendingPatches.get(op.id)
      if (patch) {
        pendingPatches.delete(op.id)
        applyRemoteOp(patch)
      }
      break
    }
    case 'node.remove': {
      pendingPatches.delete(op.id)
      // 节点删了就把上云去重记录一起清掉，否则节点反复删建时这个 Map 只增不减
      publishRequestedAt.delete(op.id)
      nodes.value = nodes.value.filter((node) => node.id !== op.id)
      edges.value = edges.value.filter((edge) => edge.source !== op.id && edge.target !== op.id)
      break
    }
    case 'node.patch': {
      const node = nodes.value.find((item) => item.id === op.id)
      if (!node) {
        // patch 先于 node.add 到达（重连补发从中间开始 / 乱序）：暂存，等 add 到达再重放。
        // 直接 return 会让这个节点永久停在旧位置/旧字段。
        pendingPatches.set(op.id, mergePendingPatch(pendingPatches.get(op.id), op))
        return
      }
      if (op.pos) {
        node.position = { x: op.pos.x, y: op.pos.y }
      }
      if (op.size) {
        node.style = { ...(node.style ?? {}), width: `${op.size.w}px`, height: `${op.size.h}px` }
      }
      if (op.data) {
        for (const [key, value] of Object.entries(op.data)) {
          if (value === null) {
            delete node.data[key]
          } else {
            node.data[key] = value
          }
        }
      }
      break
    }
    case 'edge.add': {
      if (edges.value.some((edge) => edge.id === op.id)) {
        return
      }
      edges.value.push(toFlowEdge(op.edge as any))
      break
    }
    case 'edge.remove': {
      edges.value = edges.value.filter((edge) => edge.id !== op.id)
      break
    }
    case 'need-publish': {
      // 协作者播放不了这个节点的素材：自动把本机素材传上云（成功后回写 URL 并广播）
      void publishNodeAsset(op.id)
      break
    }
  }
}

/** 协作者请求上云：同一节点 1 分钟内只处理一次，避免失败时刷屏。 */
const publishRequestedAt = new Map<string, number>()
async function publishNodeAsset(nodeId: string) {
  const last = publishRequestedAt.get(nodeId) ?? 0
  if (Date.now() - last < 60_000) {
    return
  }
  publishRequestedAt.set(nodeId, Date.now())
  const node = nodes.value.find((item) => item.id === nodeId)
  const assetId = Number((node?.data as Record<string, unknown> | undefined)?.assetId ?? 0)
  if (!assetId) {
    return
  }
  try {
    await assetApi.publishCloud(assetId)
    notify('协作者请求的素材已上云', 'success')
    await load()
  } catch {
    // 上云失败：静默等自动补传（每 5 分钟重试，最多 5 次）
  }
}

/**
 * 生成状态由服务端广播（status / progress / jobId 都在 SYNC_SKIP 里，不走 op 流）：
 * 别人点的「生成」在我这边也要转圈、也要出结果，不能只有发起端看得见。
 */
function applyNodeState(state: CollabNodeState) {
  const node = nodes.value.find((item) => item.id === state.nodeKey)
  if (!node) {
    return
  }
  withRemote(() => {
    if (state.status) {
      node.data.status = state.status
      if (state.status === 'RUNNING' || state.status === 'DONE') {
        node.data.error = ''
      }
      if (state.status === 'DONE') {
        node.data.progress = 100
      }
    }
    if (typeof state.progress === 'number') {
      node.data.progress = state.progress
    }
    for (const [key, value] of Object.entries(state.data ?? {})) {
      node.data[key] = value
    }
  })
}

/** 应用远端改动期间把「回发 / 保存 / 历史」全部按住，等下一个 tick 再放开。 */
function withRemote(apply: () => void) {
  remoteDepth += 1
  try {
    apply()
  } finally {
    void nextTick(() => {
      remoteDepth = Math.max(0, remoteDepth - 1)
      if (remoteDepth === 0) {
        rebuildBaseline()
      }
    })
  }
}

function startCollab() {
  if (collab && collabCanvasId === canvasId.value) {
    return
  }
  stopCollab()
  collabCanvasId = canvasId.value
  // 本次连接是否已经进过一次房：首次进房后 load() 已经对齐过云端，
  // 只有重连才需要再对齐（见 onJoined）
  let joinedOnce = false
  collab = new CanvasCollab(canvasId.value, {
    onStatus: (status) => {
      collabStatus.value = status
    },
    onPeers: (list) => {
      peers.value = list
    },
    onOp: (op, from) => {
      if (from === collab?.clientId) {
        return
      }
      // 本地还有攒着没发的差异时先发出去，否则会被远端这笔改动顺手算进新基线
      if (flushTimer) {
        clearTimeout(flushTimer)
        flushTimer = null
        flushCollabOps()
      }
      withRemote(() => applyRemoteOp(op))
    },
    onNodeState: (state) => {
      applyNodeState(state)
    },
    onSaved: (version, by, nodeCount) => {
      if (!version) {
        return
      }
      // 不再把别人广播的版本号写进本机的 canvasVersion。
      // version 是「保存方本机库的写库次数」，两台机器独立计数、不可比；
      // 以前这里 Math.max 抬高它，结果是对方一保存，本机下一次保存必然 409
      // 「画布已被其他成员修改」。版本基准只由本机 save 的返回值/load 维护，
      // 内容是否真的不同交给下面的 checkCloudPull 按内容指纹判断。
      // 服务端把 saved 广播给全房间（含发送者本人）。不判断 by 的话，自己保存成功后
      // 只要状态还是 dirty 就会再 save() 一次，与去抖/重试叠加成连环保存。
      if (by && by === currentUserId.value) {
        return
      }
      if (saveConflict.value) {
        // 冲突其实是「两侧都在改」：对方的快照已包含转发过去的 op，
        // 用新版本号再存一次，把本地这份也落库，然后回到正常状态
        saveConflict.value = false
        saveState.value = 'saved'
        void save()
        return
      }
      if (saveState.value === 'dirty') {
        // 自己有没存完的改动：趁版本号是新的，补一次保存
        void save()
        return
      }
      if (isCollabProject.value && !saveConflict.value) {
        // 别人刚保存：云端内容可能与本地不同，立刻按内容指纹对齐一次（不整图重拉）
        void checkCloudPull()
      }
    },
    onPeerJoined: () => {
      // 有人进房：先把本地未保存的改动落库推云，别让对方拉到的还是旧数据
      if (saveState.value === 'dirty' && canEdit.value) {
        void save()
      }
    },
    onJoined: () => {
      // op 在线（进房 / 重连）的固定顺序：**先拉云端最新，再把本地差异补发出去**。
      // 反过来（先 flush 后拉取）会把断线期间的本地旧内容当成"要同步的改动"推上去，
      // 盖掉云端别人的修改；这里不能 rebuildBaseline（那会把当前状态当成已同步，差异就没了）。
      const first = !joinedOnce
      if (first) {
        joinedOnce = true
      }
      void (async () => {
        try {
          if (first) {
            // 首次进房对比一次云端：后加入/刚打开的成员先把云端最新补齐，再吃实时 op。
            await checkCloudPull()
          } else if (isCollabProject.value && saveState.value === 'saved' && !saveConflict.value) {
            // 重连：断线期间对方可能出了产物、终态事件也可能丢了，靠云端快照收敛回来。
            // 本地有未保存改动或处于冲突态时不动，免得 load() 把正在编辑的内容冲掉。
            cloudAlignDone = false
            await autoCloudAlign()
          }
        } finally {
          scheduleCollabFlush()
        }
      })()
    },
    onResync: () => {
      // 服务端历史补不齐（离线太久 / 服务端重启导致 seq 回退）：重新对齐。
      // 注意 load() 读的是【本地库】，里面没有断线期间丢失的远端 op；协同画布必须先把
      // 云端最新快照拉下来，否则「重新拉整图」拉回来的还是缺 op 的旧图。
      if (saveConflict.value) {
        return
      }
      if (saveState.value === 'dirty' && canEdit.value) {
        // 本地还有没保存的改动：先落库（版本对不上会走冲突条，交给用户决定）
        void save()
        return
      }
      void (async () => {
        if (isCollabProject.value) {
          cloudAlignDone = false
          await autoCloudAlign()
        }
        await load()
      })()
    },
    onEvicted: (message) => {
      ElMessage.error(message)
      canvasRole.value = 'VIEWER'
    }
  })
  collab.start()
  rebuildBaseline()
}

function stopCollab() {
  if (collab) {
    collab.stop()
    collab = null
  }
  peers.value = []
  collabStatus.value = 'offline'
  collabCanvasId = 0
  pendingPatches.clear()
  if (flushTimer) {
    clearTimeout(flushTimer)
    flushTimer = null
  }
}

function onStagePointerMove(event: PointerEvent) {
  // 平移/缩放时光标广播没有意义，还会在视口每帧变化时叠加序列化开销
  if (!collab || viewportMoving.value) {
    return
  }
  const point = screenToFlowCoordinate({ x: event.clientX, y: event.clientY })
  lastCursor = { x: Math.round(point.x), y: Math.round(point.y) }
  collab.presence(lastCursor, selectedIds.value)
}

function onStageLeave() {
  collab?.presence(null, selectedIds.value, true)
}

/** 只把结构相关的字段纳入历史对比，避免进度条刷新产生一堆无意义的历史步。 */
const structureKey = computed(() => {
  const brief = nodes.value.map((node) => {
    const { status, progress, error, jobId, ...rest } = node.data
    const size = nodeSize(node)
    return [node.id, node.data.type, Math.round(node.position.x), Math.round(node.position.y), size.width, size.height, rest]
  })
  const links = edges.value.map((edge) => [edge.id, edge.source, edge.target])
  return JSON.stringify({ brief, links })
})

const historyWatcher = watch(structureKey, () => {
  // 远端改动不该进本地撤销栈，否则 ⌘Z 会把别人的操作一起撤掉
  if (suppressHistory || applyingHistory || !hydrated || remoteDepth > 0) {
    return
  }
  scheduleHistory()
})

const graphWatcher = watch(
  () => [nodes.value, edges.value],
  () => {
    if (!hydrated) {
      return
    }
    // 远端改动照原样应用即可：对方会保存，自己不需要再存一遍
    if (remoteDepth > 0) {
      return
    }
    scheduleCollabFlush()
    // 冲突期间不再排自动保存：先把「载入最新 / 覆盖保存」的决定交给用户
    if (saveConflict.value) {
      return
    }
    saveState.value = 'dirty'
    if (saveTimer) {
      clearTimeout(saveTimer)
    }
    saveTimer = setTimeout(save, 900)
  },
  { deep: true }
)

function touch() {
  if (saveConflict.value) {
    return
  }
  saveState.value = 'dirty'
  if (saveTimer) {
    clearTimeout(saveTimer)
  }
  saveTimer = setTimeout(save, 900)
}

/** 保存进行中：避免去抖、onSaved、重试三条路径同时发 PUT 互相覆盖。 */
let saving = false
/** 云端拉取期间被挡下的保存：拉取结束后补发（只保留一个待执行） */
let alignSaveTimer: ReturnType<typeof setTimeout> | null = null

/**
 * 409 后自动修复：用本地库最新版本重试一次保存。
 *
 * <p>单人也会 409：本地库版本会被后台路径（云端对齐、桥接连上时的先拉后推、融合写库）
 * 悄悄推进，而前端的 canvasVersion 只在保存/加载时更新，跟不上就 CAS 失败。
 * 这时不需要让用户在「载入最新 / 覆盖保存」之间做选择：重试时带上库里的真实版本，
 * 后端推送前会先融合云端分叉——不同节点并集保留，同节点有基线时留「云端版」副本。
 *
 * <p>只有重试仍冲突（云端在保存期间又被别人推进）才弹冲突条。
 */
let autoMergeDepth = 0
async function retryAfterConflict(): Promise<boolean> {
  if (autoMergeDepth > 0) {
    return false
  }
  autoMergeDepth += 1
  try {
    const detail = await canvasApi.detail(canvasId.value)
    const latest = detail?.canvas?.version
    if (typeof latest !== 'number' || latest <= 0) {
      return false
    }
    canvasVersion.value = latest
    await save()
    // 重试成功就静默完成：不弹提示，避免和「正常保存」产生两套手感
    return !saveConflict.value
  } catch {
    return false
  } finally {
    autoMergeDepth -= 1
  }
}

/**
 * 保存整图。默认带 baseVersion 走乐观锁（服务端 CAS，别人先保存会 409）。
 * force=true 时丢掉版本比对，明确用本地这份覆盖服务端（用户手动确认过「覆盖保存」）。
 */
async function save(force = false) {
  if (!hydrated) {
    return
  }
  if (!canEdit.value) {
    saveState.value = 'saved'
    return
  }
  if (needsReload.value) {
    // 云端已写库但本地没刷新：这时保存会拿旧图 + 新版本号覆盖云端（后端不会报 409）
    saveState.value = 'dirty'
    return
  }
  if (cloudAlignRunning) {
    // 正在「先拉云端」：这时保存等于拿拉取前的旧内容去推，等拉取结束再存（不丢改动）
    if (!alignSaveTimer) {
      alignSaveTimer = setTimeout(() => {
        alignSaveTimer = null
        void save(force)
      }, 600)
    }
    saveState.value = 'dirty'
    return
  }
  if (saving) {
    return
  }
  saving = true
  saveState.value = 'saving'
  try {
    const payload: { nodes: CanvasNodeDto[]; edges: ReturnType<typeof serializeEdges>; viewport: string; baseVersion?: number } = {
      nodes: serializeNodes(),
      edges: serializeEdges(),
      viewport: JSON.stringify(getViewport())
    }
    // 只有「覆盖保存」才不带 baseVersion；日常保存必须带，否则后端走无校验分支，
    // 任何一方丢过 op 都会用落后整图静默覆盖对方。
    if (!force && canvasVersion.value > 0) {
      payload.baseVersion = canvasVersion.value
    }
    const result = await canvasApi.saveGraph(canvasId.value, payload)
    canvasVersion.value = result?.version ?? canvasVersion.value + 1
    saveConflict.value = false
    saveState.value = 'saved'
    saveRetryCount = 0
  } catch (e) {
    if (apiErrorStatus(e) === 409) {
      // 版本基准落后（别人先保存 / 后台对齐推进了本地库）：先用库里的真实版本自动重试一次，
      // 后端会先融合再推，单人或不改同一节点时不需要打扰用户。
      saving = false
      if (await retryAfterConflict()) {
        return
      }
      // 重试仍冲突（保存期间云端又被推进）：停下来交给用户决定
      saveConflict.value = true
      saveState.value = 'conflict'
      return
    }
    // 网络/服务端异常：后台静默重试，不弹提示打断操作
    console.warn('保存失败，稍后自动重试', e)
    saveState.value = 'dirty'
    scheduleSaveRetry()
  } finally {
    saving = false
  }
}

/** 保存失败后的静默重试（3 秒一次，最多 20 次，避免云端长时间不可达时无限打请求）。 */
let saveRetryTimer: ReturnType<typeof setTimeout> | null = null
let saveRetryCount = 0
function scheduleSaveRetry() {
  if (saveRetryTimer) {
    clearTimeout(saveRetryTimer)
  }
  if (saveRetryCount >= 20) {
    saveRetryCount = 0
    notifyError('保存失败：本地改动还在，请检查网络/云端连接后手动保存一次')
    return
  }
  saveRetryCount += 1
  saveRetryTimer = setTimeout(() => {
    saveRetryTimer = null
    void save(true)
  }, 3000)
}


/** 冲突后重新拉取服务端版本，本地未保存的改动会被丢弃（按钮上已写明）。 */
async function reloadFromServer() {
  saveConflict.value = false
  saveState.value = 'saved'
  await load()
  ElMessage.success('已载入最新版本')
}

/**
 * 手动重新同步（协作面板里的「重新同步」按钮）：只补差异，不整图重载。
 *
 * 先把本地改动落库（否则服务端还没有这些节点，会被当成"要多删"），
 * 然后对比服务端整图：补上本地缺的节点、移除服务端已删的节点；
 * 两边都有的节点一律不动 —— 保留当前位置、选中和撤销栈，不打断正在编辑的内容。
 */
/** 同步进度：面板按 percent 画进度条，phase 给当前动作。 */
const resyncProgress = reactive({ active: false, phase: '', percent: 0 })
/** 打开画布的进度遮罩：本地加载与云端对齐都完成后回到 100% 再关闭 */
const openProgress = reactive({ active: false, phase: '', percent: 0 })

function setResync(phase: string, percent: number) {
  resyncProgress.phase = phase
  resyncProgress.percent = percent
}

/**
 * 云端有没有「真实不同」的内容。
 *
 * 判据是规范化内容指纹（后端的 contentDiffers），不是版本号：对齐 / 融合 / 恢复都会抬
 * 版本号，内容却可能一字未变。本地自己还有未推上去的改动（localDirty）时先不整图覆盖本地，
 * 交给推送 / 融合收敛。只有老后端没有这些字段时才退回版本号比较（兼容用）。
 */
function cloudHasRealChanges(status: any): boolean {
  if (typeof status?.contentDiffers === 'boolean') {
    return status.contentDiffers && status.localDirty !== true
  }
  const cloudLatest = status?.cloudLatest ?? null
  const localBase = status?.localBase ?? 0
  return cloudLatest != null && cloudLatest > localBase
}

/** 每次打开画布自动对齐一次，避免重复触发。 */
let cloudAlignRunning = false
let cloudAlignDone = false
/** 定时自动拉取云端更新：只在自己没有未保存内容、且本地是云端子集时执行 */
let cloudPullTimer: ReturnType<typeof setInterval> | null = null

async function checkCloudPull() {
  if (!isCollabProject.value || cloudAlignRunning || saveState.value !== 'saved' || saveConflict.value) {
    return
  }
  if (typeof document !== 'undefined' && document.hidden) {
    return
  }
  // 与 autoCloudAlign 共用同一个「对齐中」标志：否则首次进房 checkCloudPull 与
  // load() 里的 autoCloudAlign 会并发拉取并写库，结果取决于竞态。
  cloudAlignRunning = true
  try {
    const status = await desktopApi.cloudSyncStatus(canvasId.value)
    if (!cloudHasRealChanges(status)) {
      return
    }
    // 本地版本落后于云端：直接拉取最新覆盖本地（云端权威），再刷新画布
    // 拉取期间给出进度提示，避免用户看到画布突然变化不知道发生了什么
    openProgress.active = true
    openProgress.phase = '拉取云端更新'
    openProgress.percent = 30
    try {
      const before = graphFingerprint(serializeNodes(), serializeEdges())
      await desktopApi.cloudMergeSnapshot(canvasId.value)
      if (graphFingerprint(serializeNodes(), serializeEdges()) !== before) {
        // 拉取期间用户编辑过：不能再用云端整图覆盖内存（后端已写库，保存时会走冲突流程）
        return
      }
      openProgress.phase = '刷新画布'
      openProgress.percent = 85
      const reloaded = await load()
      if (!reloaded) {
        needsReload.value = true
        notifyError('云端已拉取，但刷新画布失败：请刷新页面后再继续编辑')
        return
      }
      openProgress.percent = 100
      openProgress.phase = '完成'
    } finally {
      setTimeout(() => {
        openProgress.active = false
      }, 300)
    }
  } catch {
    // 云端暂不可达：下一轮再试
  } finally {
    cloudAlignRunning = false
  }
}

/**
 * 打开协同画布时静默对齐云端快照。
 *
 * 以云端地址为准：别端可能把 /files/ 本机路径写进了快照，
 * 这里对齐后如果修正了节点或补了节点，就重新载入一次，用户不用手动点。
 */
async function autoCloudAlign() {
  if (cloudAlignDone || cloudAlignRunning || !isCollabProject.value) {
    return
  }
  if (saveState.value !== 'saved' || saveConflict.value) {
    // 本地有未保存改动或冲突：先不动，免得云端整图覆盖正在编辑的内容
    cloudAlignDone = false
    return
  }
  cloudAlignRunning = true
  let aligned = true
  try {
    // 进入画布先对比云端版本与本地版本：只有云端更新才拉取，避免本地新内容被旧云端覆盖
    const status = await desktopApi.cloudSyncStatus(canvasId.value)
    if (!cloudHasRealChanges(status)) {
      cloudAlignDone = true
      return
    }
    openProgress.active = true
    openProgress.phase = '拉取云端更新'
    openProgress.percent = 40
    const before = graphFingerprint(serializeNodes(), serializeEdges())
    const r = await desktopApi.cloudMergeSnapshot(canvasId.value)
    if (graphFingerprint(serializeNodes(), serializeEdges()) !== before) {
      // 拉取期间用户编辑过：保留本地改动，不覆盖内存，也不推进前端版本基准
      cloudAlignDone = false
      aligned = false
      ElMessage.warning('云端有更新，但拉取期间你有新的编辑：已保留本地改动，保存时会提示处理')
      return
    }
    openProgress.phase = '刷新画布'
    openProgress.percent = 85
    cloudAlignDone = true
    // 对齐内部会给本地版本 +1：把前端基准同步过来，否则下一次保存会被误判成冲突
    if (typeof r.localVersion === 'number') {
      canvasVersion.value = r.localVersion
    }
    // 云端是权威：无论有没有新增都重读一次本地，避免「拉取完成但画布还是旧的」
    const reloaded = await load()
    if (!reloaded) {
      // 后端已写库、前端还是旧图：禁止继续保存，否则会旧图 + 新版本号覆盖云端
      needsReload.value = true
      aligned = false
      notifyError('云端已拉取，但刷新画布失败：请刷新页面后再继续编辑')
      return
    }
    // 明确告诉用户这次拉取到底做了什么（之前静默，节点没变化时用户以为拉取失败了）
    const parts: string[] = []
    if (r.addedNodes) parts.push(`补入 ${r.addedNodes} 个节点`)
    if (r.addedEdges) parts.push(`补入 ${r.addedEdges} 条连线`)
    if (r.removedNodes) parts.push(`按云端移除 ${r.removedNodes} 个节点`)
    if (r.skippedDeleted) parts.push(`按删除记录跳过 ${r.skippedDeleted} 个`)
    if (parts.length) {
      ElMessage.success(`云端对齐完成：${parts.join('、')}`)
    } else {
      ElMessage.info(`云端已是最新（第 ${r.cloudVersion ?? '—'} 版），本地内容没有需要补的`)
    }
  } catch (e) {
    // 云端不可达/对齐失败：明确提示原因，别让用户以为画布是空的
    aligned = false
    cloudAlignDone = true
    notifyError(`云端对齐失败：${apiErrorMessage(e)}`)
  } finally {
    cloudAlignRunning = false
    if (openProgress.active) {
      openProgress.percent = 100
      // 失败时不能还写「完成」：之前 user 看到进度到 100% 以为拉取成功，
      // 实际后端因为推送 duplicate 整单失败，画布什么都没变。
      openProgress.phase = aligned ? '完成' : '云端对齐失败'
      setTimeout(() => {
        if (openProgress.percent >= 100) {
          openProgress.active = false
        }
      }, 260)
    }
  }
}

/**
 * 云端对齐：拉云端最新快照，与本地按节点 key 取并集（本地已有节点保留），
 * 合并结果写回本地、再推回云端。用于跨网络协作者丢过节点、本机服务端也没有的情况。
 */
async function mergeCloudSnapshot() {
  if (resyncProgress.active) {
    return
  }
  resyncProgress.active = true
  setResync('准备同步', 8)
  try {
    // 先把本地改动落库：删除/移动有了新版本号，云端旧快照才不会覆盖回来
    if (saveState.value === 'dirty' && canEdit.value) {
      setResync('保存本地改动', 16)
      await save()
    }
    setResync('读取云端快照', 30)
    const result = await desktopApi.cloudMergeSnapshot(canvasId.value)
    setResync('重新载入画布', 75)
    await load()
    setResync('完成', 100)
    if (result.addedNodes || result.addedEdges || result.fixedNodes) {
      const parts: string[] = []
      if (result.addedNodes) parts.push(`补入 ${result.addedNodes} 个节点`)
      if (result.addedEdges) parts.push(`补入 ${result.addedEdges} 条连线`)
      if (result.fixedNodes) parts.push(`更新 ${result.fixedNodes} 个节点的媒体地址`)
      if (result.assetsQueued) parts.push(`后台补下载 ${result.assetsQueued} 个云端素材`)
      if (result.skippedDeleted) parts.push(`跳过 ${result.skippedDeleted} 个已删除的节点/连线`)
      ElMessage.success(`云端对齐完成：${parts.join('、')}`)
    } else if ((result.cloudVersion ?? 0) <= (result.localVersion ?? 0)) {
      ElMessage.info('本地已是最新（云端没有更新的版本，删除/修改不会被回退）')
    } else {
      if (result.skippedDeleted) {
        ElMessage.info(`本地已包含云端的全部节点（跳过 ${result.skippedDeleted} 个已删除的）`)
      } else {
        ElMessage.info('本地已包含云端的全部节点')
      }
    }
    if (result.needsPublisher) {
      ElMessage.warning(
        `仍有 ${result.needsPublisher} 个媒体是对方机器的本机路径，本机打不开：需要生成方点一次「素材上云」`
      )
    }
  } catch (e) {
    notifyError(apiErrorMessage(e))
  } finally {
    setTimeout(() => {
      resyncProgress.active = false
      resyncProgress.percent = 0
      resyncProgress.phase = ''
    }, 900)
  }
}

async function resyncFromServer() {
  if (resyncProgress.active) {
    return
  }
  if (saveConflict.value) {
    ElMessage.warning('画布有未处理的冲突，先点「载入最新」或「覆盖保存」再同步')
    return
  }
  resyncProgress.active = true
  setResync('准备同步', 6)
  try {
    // 本地还没保存的改动先落库，否则服务端整图还是旧的，比对时会把已删的节点补回来
    if (saveState.value === 'dirty' && canEdit.value) {
      setResync('保存本地改动', 10)
      await save()
    }
    setResync('读取服务端画布', 18)
    const detail = await canvasApi.detail(canvasId.value)

    setResync('比对节点', 32)
    const localNodeKeys = new Set(nodes.value.map((node) => node.id))
    const localEdgeIds = new Set(edges.value.map((edge) => edge.id))
    const remoteNodeKeys = new Set(detail.nodes.map((item) => item.key))
    const remoteEdgeIds = new Set(detail.edges.map((item) => item.key))

    const pendingPull = detail.nodes.filter((item) => !localNodeKeys.has(item.key))
    let pulledNodes = 0
    for (const remote of pendingPull) {
      nodes.value.push(toFlowNode(remote))
      pulledNodes += 1
      // 节点多时让进度条跟着走，避免看起来卡在 32%
      setResync(`拉取节点 ${pulledNodes}/${pendingPull.length}`, 32 + Math.round((pulledNodes / Math.max(1, pendingPull.length)) * 28))
    }
    let pulledEdges = 0
    const pendingPullEdges = detail.edges.filter((item) => !localEdgeIds.has(item.key))
    for (const remote of pendingPullEdges) {
      edges.value.push(toFlowEdge(remote))
      pulledEdges += 1
    }

    // 两边都有的节点：本地没有未保存改动时，用服务端那份覆盖内容有差异的
    // （op 丢失时节点还在、但位置/标题/产物地址是旧的，只比 key 发现不了）
    let updatedNodes = 0
    if (saveState.value === 'saved') {
      const remoteNodeMap = new Map(detail.nodes.map((item) => [item.key, item]))
      const next: typeof nodes.value = []
      for (const local of nodes.value) {
        const remote = remoteNodeMap.get(local.id)
        if (!remote) {
          next.push(local)
          continue
        }
        const fresh = toFlowNode(remote)
        const localDigest = JSON.stringify({
          x: Math.round(local.position.x),
          y: Math.round(local.position.y),
          w: (local.style as Record<string, unknown> | undefined)?.width,
          h: (local.style as Record<string, unknown> | undefined)?.height,
          data: local.data
        })
        const remoteDigest = JSON.stringify({
          x: Math.round(fresh.position.x),
          y: Math.round(fresh.position.y),
          w: (fresh.style as Record<string, unknown> | undefined)?.width,
          h: (fresh.style as Record<string, unknown> | undefined)?.height,
          data: fresh.data
        })
        if (localDigest !== remoteDigest) {
          next.push(fresh)
          updatedNodes += 1
        } else {
          next.push(local)
        }
      }
      if (updatedNodes > 0) {
        nodes.value = next
      }
    }

    const pushedNodes = nodes.value.filter((node) => !remoteNodeKeys.has(node.id)).length
    const pushedEdges = edges.value.filter((edge) => !remoteEdgeIds.has(edge.id)).length

    canvasVersion.value = Math.max(canvasVersion.value, detail.canvas.version ?? 0)
    nodes.value.forEach((node) => fitNodeToMedia(node.id))
    rebuildBaseline()
    setResync('整理画布', 70)

    if (!pulledNodes && !pulledEdges && !pushedNodes && !pushedEdges && !updatedNodes) {
      setResync('已一致', 100)
      ElMessage.info('本地与服务端已经一致')
      return
    }
    const parts: string[] = []
    if (pulledNodes) parts.push(`拉取 ${pulledNodes} 个节点`)
    if (pulledEdges) parts.push(`拉取 ${pulledEdges} 条连线`)
    if (updatedNodes) parts.push(`更新 ${updatedNodes} 个节点内容`)
    if (!canEdit.value) {
      // 只读成员只能拉，不能把本地改动推上去
      setResync('完成', 100)
      ElMessage.success(parts.length ? `已同步：${parts.join('，')}` : '本地与服务端已经一致')
      return
    }
    setResync('写回服务端', 84)
    await save()
    if (pushedNodes) parts.push(`推送 ${pushedNodes} 个本地节点`)
    if (pushedEdges) parts.push(`推送 ${pushedEdges} 条本地连线`)
    setResync('完成', 100)
    ElMessage.success(`已同步：${parts.join('，')}`)
  } finally {
    // 留一小段让 100% 可见，随后收起进度条
    setTimeout(() => {
      resyncProgress.active = false
      resyncProgress.percent = 0
      resyncProgress.phase = ''
    }, 900)
  }
}



/**
 * 协同项目：把项目素材批量转传云存储，并把画布节点里写死的本机 /files 地址换成云端地址。
 * 协作者机器上没有这些文件，节点不换成云端地址他们只会看到黑图。
 */
async function publishProjectAssets() {
  if (!projectId.value || publishingAssets.value) {
    return
  }
  publishingAssets.value = true
  try {
    const result = await assetApi.publishAllCloud(projectId.value)
    const nodeHint = result.nodesUpdated > 0 ? `，画布上 ${result.nodesUpdated} 个节点已换成云端地址` : ''
    if (result.published > 0 && result.failed === 0) {
      ElMessage.success(`已上传 ${result.published} 个素材到云存储${nodeHint}`)
    } else if (result.published > 0) {
      ElMessage.warning(`上传 ${result.published} 个成功，${result.failed} 个失败${nodeHint}`)
    } else if (result.failed > 0) {
      ElMessage.error(result.errors[0] || `上传失败（${result.failed} 个）`)
    } else {
      ElMessage.info(result.skipped > 0 ? '素材都已在云端或无需上传' : '这个项目还没有素材')
    }
    // 后端已把节点地址改写进库；本地这份也必须换，
    // 否则下一次保存会用内存里的旧地址把它盖回本机路径，协作者又看不到图
    if (result.rewrites && Object.keys(result.rewrites).length > 0) {
      applyUrlRewrites(result.rewrites)
    }
  } catch (error) {
    ElMessage.error(apiErrorMessage(error))
  } finally {
    publishingAssets.value = false
  }
}

/** 递归替换节点 data 里命中的地址（url、thumbUrl、versions 里的都覆盖），返回是否改过。 */
function replaceUrlsIn(value: unknown, rewrites: Record<string, string>): boolean {
  if (!value || typeof value !== 'object') {
    return false
  }
  if (Array.isArray(value)) {
    let changed = false
    for (const item of value) {
      changed = replaceUrlsIn(item, rewrites) || changed
    }
    return changed
  }
  let changed = false
  const target = value as Record<string, unknown>
  for (const key of Object.keys(target)) {
    const current = target[key]
    if (typeof current === 'string') {
      const next = rewrites[current]
      if (next) {
        target[key] = next
        changed = true
      }
    } else {
      changed = replaceUrlsIn(current, rewrites) || changed
    }
  }
  return changed
}

/**
 * 上云后把本地节点上的旧地址换掉。只改字段值、不重铺节点：
 * 协同按字段级 patch 广播，协作者那边会跟着变成云端地址，不用等重新打开。
 */
function applyUrlRewrites(rewrites: Record<string, string>) {
  let touched = 0
  for (const node of nodes.value) {
    if (replaceUrlsIn(node.data, rewrites)) {
      touched += 1
    }
  }
  if (touched > 0) {
    scheduleCollabFlush()
  }
}

/** 冲突后仍然要保留本地这份：不带版本比对直接覆盖，并把版本推到服务端新值。 */
async function overwriteFromLocal() {
  if (!canEdit.value) {
    return
  }
  try {
    await ElMessageBox.confirm(
      '将用当前画布覆盖服务器上的最新版本，其他人的改动会丢失。确认继续？',
      '覆盖保存',
      { type: 'warning', confirmButtonText: '覆盖', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  await save(true)
  if (!saveConflict.value) {
    ElMessage.success('已覆盖为当前版本')
  }
}

/** 导出类型：图片 / 视频 / 音频，可多选。 */
const EXPORT_TYPE_OPTIONS = [
  { id: 'image', label: '图片', hint: '节点图、参考图、截图' },
  { id: 'video', label: '视频', hint: '生成的视频、参考视频' },
  { id: 'audio', label: '音频', hint: '配音、参考音频' }
]
const exportDialogOpen = ref(false)
const exportTypes = ref<string[]>(['image', 'video', 'audio'])
const exportRunning = ref(false)
const exportPercent = ref(0)
const exportPhase = ref('准备中')
const exportDone = ref(0)
const exportTotal = ref(0)

/** 打开导出对话框（类型默认全选）。 */
function exportCanvas() {
  if (exporting.value) {
    return
  }
  exportTypes.value = ['image', 'video', 'audio']
  exportPercent.value = 0
  exportPhase.value = '准备中'
  exportDone.value = 0
  exportTotal.value = 0
  exportDialogOpen.value = true
}

/** 开始导出：先落库，再交给后台任务打包，边轮询边更新进度条。 */
async function runExport() {
  if (exportRunning.value || !exportTypes.value.length) {
    return
  }
  exportRunning.value = true
  exportPercent.value = 0
  exportPhase.value = '保存画布…'
  try {
    await save()
    // 服务端版本已被别人推进时导出的会是旧图，先让用户处理冲突
    if (saveConflict.value) {
      ElMessage.warning('画布有未解决的冲突，请先「载入最新」或「覆盖保存」再导出')
      return
    }
    await exportCanvasZip(canvasId.value, canvasName.value, exportTypes.value, (done, total, phase) => {
      exportDone.value = done
      exportTotal.value = total
      exportPhase.value = phase
      exportPercent.value = total > 0 ? Math.min(100, Math.round((done / total) * 100)) : 0
    })
    exportPercent.value = 100
    ElMessage.success('画布已导出为压缩包')
    exportDialogOpen.value = false
  } catch (e) {
    notifyError(apiErrorMessage(e))
  } finally {
    exportRunning.value = false
  }
}

function scheduleHistory() {
  if (historyTimer) {
    clearTimeout(historyTimer)
  }
  historyTimer = setTimeout(() => {
    history.push(snapshot())
  }, 320)
}

function commit() {
  if (suppressHistory || applyingHistory) {
    return
  }
  // 统一交给防抖入口：commit 自己再压一次会让同一次改动记两步，⌘Z 看起来没反应
  scheduleHistory()
  touch()
}

// 同一个画布组件内切换画板时路由参数会变，组件被复用，需要主动重新载入。
watch(
  () => route.params.canvasId,
  (next, prev) => {
    if (next && prev && next !== prev) {
      load()
    }
  }
)

function undo() {
  const raw = history.undo()
  if (!raw) {
    return
  }
  applySnapshot(raw)
}

function redo() {
  const raw = history.redo()
  if (!raw) {
    return
  }
  applySnapshot(raw)
}

function applySnapshot(raw: string) {
  applyingHistory = true
  suppressHistory = true
  try {
    const parsed = JSON.parse(raw) as { nodes: CanvasNodeDto[]; edges: any[] }
    nodes.value = parsed.nodes.map(toFlowNode)
    edges.value = parsed.edges.map(toFlowEdge)
    selectedIds.value = []
  } finally {
    nextTick(() => {
      applyingHistory = false
      setTimeout(() => {
        suppressHistory = false
      }, 60)
    })
  }
  touch()
}

/* ---------- 节点操作 ---------- */

/** 只读成员的结构性操作统一在这里拦一下，顺手提示一次（不反复刷屏）。 */
let readonlyHintAt = 0
function ensureEditable(): boolean {
  if (canEdit.value) {
    return true
  }
  if (Date.now() - readonlyHintAt > 3000) {
    readonlyHintAt = Date.now()
    ElMessage.warning('你对这个项目只有只读权限，改动不会保存')
  }
  return false
}

/** 节点创建者标记的配色：同一个 userId 在任何一端都得到同一个颜色 */
const CREATOR_COLORS = ['#6ea8ff', '#f0a35e', '#7cc98d', '#c58cf0', '#e8799e', '#5fc7c7', '#d4b95e', '#9aa4f5']

function colorOfCreator(userId: number): string {
  return CREATOR_COLORS[Math.abs(Math.trunc(userId)) % CREATOR_COLORS.length]
}

/** 给新建节点打上「谁建的」标记：协同画布上按人显示不同颜色的小徽标 */
function creatorTag(): { id: number; name: string; color: string } | null {
  const user = auth.user
  if (!user) {
    return null
  }
  const name = (user.nickname || user.username || '').trim()
  if (!name) {
    return null
  }
  return { id: user.id, name, color: colorOfCreator(user.id) }
}

/**
 * 新建节点跟随「上一个节点」的尺寸：优先当前选中的那个（用户刚调过它的宽高），
 * 没有单选就用画布上最后一个节点；都没有才回退到类型默认尺寸。
 */
function referenceNodeSize(): { width: number; height: number } | null {
  const selected = nodes.value.filter((node) => node.selected)
  const ref = selected.length === 1 ? selected[0] : nodes.value[nodes.value.length - 1]
  if (!ref) {
    return null
  }
  const size = nodeSize(ref)
  return size.width > 0 && size.height > 0 ? size : null
}

/** 音频节点不跟随上一个节点：固定 21:9，宽度取图片节点默认宽度的 3/4。 */
const AUDIO_NODE_SIZE = (() => {
  const width = Math.round(specOf('IMAGE').size.width * 0.75)
  return { width, height: Math.round((width * 9) / 21) }
})()

/** 旧画布里的音频节点统一成 21:9（新建时已固定，这里把历史数据也纠正过来）。 */
function normalizeAudioNodeSizes() {
  let changed = false
  for (const node of nodes.value) {
    if (node.data.type !== 'AUDIO') {
      continue
    }
    const style = node.style as Record<string, unknown> | undefined
    const width = Number.parseFloat(String(style?.width ?? ''))
    const height = Number.parseFloat(String(style?.height ?? ''))
    if (!width || !height || Math.abs(width / height - 21 / 9) < 0.02) {
      continue
    }
    node.style = { ...(node.style ?? {}), width: `${AUDIO_NODE_SIZE.width}px`, height: `${AUDIO_NODE_SIZE.height}px` }
    changed = true
  }
  return changed
}

function addNode(type: string, preset: Partial<CanvasNodeData> = {}, position?: { x: number; y: number },
                 sizeOverride?: { width: number; height: number }) {
  const spec = specOf(type)
  // 新建节点沿用「上一个媒体节点」的生成参数（画幅/清晰度/时长/数量）：
  // 在一排 9:16 竖屏镜头里新加一个，不该又回到 16:9。
  const reference = [...nodes.value]
    .reverse()
    .find((item) => ['IMAGE', 'VIDEO', 'AUDIO'].includes(item.data?.type))
  const inherited: Partial<CanvasNodeData> = {}
  if (reference && ['IMAGE', 'VIDEO', 'AUDIO'].includes(type)) {
    const refData = reference.data as CanvasNodeData
    if (refData.size) inherited.size = refData.size
    if (refData.quality) inherited.quality = refData.quality
    if (refData.duration) inherited.duration = refData.duration
    if (refData.count) inherited.count = refData.count
  }
  // 节点尺寸跟着继承来的画幅走：9:16 就建竖屏节点，别出现「显示 9:16、节点是横屏」。
  const inheritedDisplay = inherited.size ? mediaDisplaySize(inherited.size) : null
  const size = sizeOverride ?? (type === 'AUDIO' ? AUDIO_NODE_SIZE : inheritedDisplay ?? referenceNodeSize() ?? spec.size)
  const rect = stageRef.value?.getBoundingClientRect()
  const center = position
    ? position
    : rect
      ? screenToFlowCoordinate({ x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 })
      : { x: 120, y: 120 }
  const offset = (nodes.value.length % 5) * 26
  const id = `${type.toLowerCase()}-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 5)}`
  const node: Node = {
    id,
    type,
    position: { x: Math.round(center.x - size.width / 2 + offset), y: Math.round(center.y - size.height / 2 + offset) },
    style: { width: `${size.width}px`, height: `${size.height}px` },
    data: {
      ...defaultData(type),
      title: '',
      ...inherited,
      ...preset,
      createdBy: preset.createdBy ?? creatorTag()
    }
  }
  // 选中态以 Vue Flow 的 node.selected 为准：直接在模型节点上标记，
  // 否则下方 selected 位图 watcher 会用全 false 位图把选中清掉，新节点不出浮层。
  nodes.value.forEach((item) => {
    if (item.selected) {
      item.selected = false
    }
  })
  nodes.value.push({ ...node, selected: true })
  ensureModels(type)
  commit()
  return id
}

function createFromMenu(type: NodeKind) {
  if (!ensureEditable()) {
    return
  }
  addNode(type)
  addOpen.value = false
}

function ensureModels(type: string) {
  const capability = capabilityOf(type)
  if (!capability || models.value[capability]) {
    return
  }
  modelApi
    .models(capability)
    .then((rows) => (models.value[capability] = rows))
    .catch((e) => notifyError(apiErrorMessage(e)))
}

function modelsFor(type: string) {
  const capability = capabilityOf(type)
  return capability ? models.value[capability] ?? [] : []
}

/** 线型对齐 libTV：细的贝塞尔曲线，两端从端口中心（正好是节点边框）起笔，不留缝。 */
const EDGE_STYLE = {
  type: 'default',
  animated: false,
  pathOptions: { curvature: 0.42 },
  style: { strokeWidth: 1.25 }
} as const

/** 连线 id 独立生成，不拼接两端节点 id，避免长度随节点 id 膨胀。 */
function edgeId() {
  return `e-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 8)}`
}

/**
 * 生成配置连到媒体节点时，把画幅/时长/负面词直接写进节点。
 *
 * <p>以前这些只在真正生成时由 collectContext 覆盖，节点卡片上还显示默认值，
 * 看起来像「连了配置却没继承」。现在连线当场落到节点数据上，显示与生成参数一致。
 * TEXT / AUDIO 不吃画幅，跳过。
 */
function applyConfigToNode(sourceId: string, targetId: string) {
  applyConfigFields(sourceId, targetId, ['size', 'negativePrompt'])
}

/** 只应用指定的字段：改负面词时不该把用户手调过的画幅又盖回去。返回是否真的改过。 */
function applyConfigFields(sourceId: string, targetId: string, fields: string[]): boolean {
  const source = findNode(sourceId)
  const target = findNode(targetId)
  if (!source || source.data.type !== 'CONFIG' || !target) {
    return false
  }
  const config = source.data.config as
    | { size?: string; negativePrompt?: string }
    | undefined
  const type = target.data.type
  if (!config || (type !== 'IMAGE' && type !== 'VIDEO')) {
    return false
  }
  let applied = false
  if (fields.includes('size') && config.size && target.data.size !== config.size) {
    target.data.size = config.size
    // 卡片比例跟着画幅走：9:16 的节点不该还是横屏
    syncNodeRatio(targetId, config.size)
    applied = true
  }
  if (fields.includes('negativePrompt') && config.negativePrompt && target.data.negativePrompt !== config.negativePrompt) {
    target.data.negativePrompt = config.negativePrompt
    applied = true
  }
  return applied
}

/** 上一次同步出去的生成配置：改配置时只推变化的字段，不覆盖手工调整。 */
const configSyncSnapshot = new Map<string, string>()

/** 生成配置改了值：把变化的字段推给已连着的下游媒体节点，节点显示与生成参数保持一致。 */
function syncConfigChange(configNodeId: string) {
  const config = findNode(configNodeId)?.data?.config as Record<string, string> | undefined
  if (!config) {
    return
  }
  const keys = ['size', 'negativePrompt']
  const signature = keys.map((key) => String(config[key] ?? '')).join('|')
  const prev = configSyncSnapshot.get(configNodeId)
  configSyncSnapshot.set(configNodeId, signature)
  if (prev === signature) {
    return
  }
  const previous = (prev ?? '').split('|')
  const changed = keys.filter((key, index) => String(config[key] ?? '') !== (previous[index] ?? ''))
  if (!changed.length) {
    return
  }
  let applied = false
  for (const edge of edges.value.filter((item) => item.source === configNodeId)) {
    if (applyConfigFields(configNodeId, edge.target, changed)) {
      applied = true
    }
  }
  if (applied) {
    commit()
  }
}

// 配置节点改一个字段，就推给下游；打开旧画布时也会跑一次，把「连了却没继承」的节点补正。
watch(
  () =>
    nodes.value
      .filter((node) => node.data?.type === 'CONFIG')
      .map((node) => `${node.id}|${node.data.config?.size ?? ''}|${node.data.config?.negativePrompt ?? ''}`)
      .join('~'),
  () => {
    for (const node of nodes.value) {
      if (node.data?.type === 'CONFIG') {
        syncConfigChange(node.id)
      }
    }
  }
)

function connectNodes(source: string | null | undefined, target: string | null | undefined, sourceHandle?: string | null, targetHandle?: string | null) {
  if (!source || !target || source === target) {
    return false
  }
  if (edges.value.some((edge) => edge.source === source && edge.target === target)) {
    return false
  }
  edges.value.push({
    id: edgeId(),
    source,
    target,
    sourceHandle: sourceHandle ?? undefined,
    targetHandle: targetHandle ?? undefined,
    ...EDGE_STYLE
  })
  applyConfigToNode(source, target)
  commit()
  return true
}

/** 拖线过程中记下起点，松手落在节点任意位置都能连上（Vue Flow 默认只认端口）。 */
let draggedFrom: { nodeId: string; handleType: string } | null = null
let lastConnectAt = 0

function onConnectStart(params: { nodeId?: string | null; handleType?: string | null }) {
  draggedFrom = params.nodeId ? { nodeId: params.nodeId, handleType: params.handleType ?? 'source' } : null
}

function onConnect(params: { source?: string | null; target?: string | null; sourceHandle?: string | null; targetHandle?: string | null }) {
  if (!ensureEditable()) {
    return
  }
  lastConnectAt = Date.now()
  connectNodes(params.source, params.target, params.sourceHandle, params.targetHandle)
}

function onConnectEnd(event: MouseEvent | TouchEvent | undefined) {
  const from = draggedFrom
  draggedFrom = null
  if (!event || !from || Date.now() - lastConnectAt < 160) {
    return
  }
  const point = 'changedTouches' in event ? event.changedTouches[0] : event
  if (!point) {
    return
  }
  const hit = document.elementFromPoint(point.clientX, point.clientY)
  // 落在 Dock / 顶栏这类浮层上不算画布空白，避免误弹菜单
  if (hit?.closest('.dock, .canvas-top, .sidebar')) {
    return
  }
  const target = hit?.closest('.vue-flow__node')
  const nodeId = target?.getAttribute('data-id')
  if (nodeId && nodeId !== from.nodeId) {
    const linked =
      from.handleType === 'target' ? connectNodes(nodeId, from.nodeId) : connectNodes(from.nodeId, nodeId)
    if (linked) {
      notify('已连线', 'success')
    }
    return
  }
  if (nodeId === from.nodeId) {
    return
  }
  // 空白处松手：在落点弹出「引用该节点生成」，选完就在那里长出新节点并连上
  connectMenu.value = {
    open: true,
    x: Math.round(point.clientX + 10),
    y: Math.round(point.clientY + 10),
    flow: screenToFlowCoordinate({ x: point.clientX, y: point.clientY }),
    sourceId: from.nodeId,
    handleType: from.handleType === 'target' ? 'target' : 'source'
  }
}

/**
 * 选中状态以 Vue Flow 的 node.selected 为准（它负责处理 ⌘/Ctrl/Shift 点选、
 * 框选、Esc 取消），这里只把它同步到 selectedIds，供底部 Dock、删除、复制读。
 */
function syncSelectionFromNodes() {
  selectedIds.value = nodes.value.filter((node) => node.selected).map((node) => node.id)
}

function applySelection(ids: string[]) {
  const set = new Set(ids)
  nodes.value.forEach((node) => {
    const on = set.has(node.id)
    if (!!node.selected !== on) {
      node.selected = on
    }
  })
  selectedIds.value = [...ids]
}

// Vue Flow 1.x 没有 selection-change 事件，框选/点选只会改 node.selected，
// 这里监听选中位图，把结果同步给 selectedIds（Dock、删除、复制都读它）。
watch(
  () => nodes.value.reduce((mask, node) => `${mask}${node.selected ? '1' : '0'}`, ''),
  () => syncSelectionFromNodes()
)

function onNodeClick(payload: { node: Node; event: MouseEvent | TouchEvent }) {
  clearEdgeFocus()
  // 批量关联：把选中的节点都连到点中的目标节点
  if (batchConnectActive.value) {
    if (payload.node.type === 'FRAME' || selectedIds.value.includes(payload.node.id)) {
      return
    }
    batchConnectActive.value = false
    const sources = nodes.value.filter(
      (n) => selectedIds.value.includes(n.id) && n.type !== 'FRAME'
    )
    let linked = 0
    for (const source of sources) {
      if (connectNodes(source.id, payload.node.id)) {
        linked++
      }
    }
    const label = (payload.node.data.title as string) || specOf(payload.node.data.type).label
    notify(linked ? `已把 ${linked} 个节点连到「${label}」` : '这些连线已经存在', linked ? 'success' : 'info')
    return
  }
  if (pickConnectFor.value && payload.node.id !== pickConnectFor.value) {
    const target = pickConnectFor.value
    pickConnectFor.value = null
    if (connectNodes(payload.node.id, target)) {
      notify('已连线', 'success')
    } else {
      notify('这两个节点已经连过了', 'info')
    }
    return
  }
  // 选中集合交给 watch(nodes.selected) 同步，这里不再写死成单选，
  // 否则 Ctrl/Shift 点选出来的多选会被这一行清掉。
  // 但多选状态下单击其中一个（没按修饰键），收敛成只选它，符合直觉。
  const native = payload.event as MouseEvent
  const additive = !!(native && (native.metaKey || native.ctrlKey || native.shiftKey))
  if (!additive && selectedIds.value.length > 1) {
    applySelection([payload.node.id])
  }
  ensureModels(payload.node.data.type)
  closePanels()
}

function onPaneClick() {
  clearEdgeFocus()
  applySelection([])
  closePanels()
}

/** 拖动过程中胶囊与提示词条都不出现，松手（dragStop 重新选中）后才回来。 */
const nodeDragging = ref(false)

/* ---------- 拖动对齐参照线 ---------- */

/** 参照线位置（flow 坐标）：x=竖线所在列，y=横线所在行，null 表示当前没有对齐。 */
const guides = ref<{ x: number | null; y: number | null }>({ x: null, y: null })
/** 吸附半径（flow 坐标），缩放时会跟着变屏幕像素，够用。 */
const SNAP_DISTANCE = 8


/** 拖动开始时把其余节点的对齐线快照下来：拖动期间它们不会变，不必每帧重算。 */
let snapLineCache: Array<{ id: string; xs: number[]; ys: number[] }> | null = null

/** 最近一次 pointerdown 是否按着 Alt：Alt + 拖动节点 = 复制一份。 */
let pointerAlt = false
function rememberPointerAlt(event: PointerEvent) {
  pointerAlt = event.altKey
}
/** 本次拖动是否为 Alt 复制：记录原节点与起点，松手时回位并在落点放副本。 */
let altDrag: { id: string; start: { x: number; y: number }; alt: boolean } | null = null

function onNodeDragStart(payload?: { node?: Node; nodes?: Node[] }) {
  nodeDragging.value = true
  const dragged = payload?.node
  if (dragged && (payload?.nodes?.length ?? 1) === 1) {
    altDrag = {
      id: dragged.id,
      start: { x: dragged.position.x, y: dragged.position.y },
      alt: pointerAlt
    }
  } else {
    altDrag = null
  }
  promptBarDragDirty = true
  snapLineCache = nodes.value.map((node) => ({ id: node.id, ...nodeAlignLines(node) }))
  // 拖动一次会有几十帧：这两处 watch 每帧都会整图 stringify / deep 遍历，
  // 资产越多越重。拖动期间暂停，松手时统一补算一次即可。
  historyWatcher.pause()
  graphWatcher.pause()
}

/** 节点绝对坐标：挂组的成员按父背板位置换算。 */
function absPos(n: Node) {
  const parentKey = n.data.parentNode as string | undefined
  if (parentKey) {
    const parent = nodes.value.find((item) => item.id === parentKey)
    if (parent) {
      return { x: parent.position.x + n.position.x, y: parent.position.y + n.position.y }
    }
  }
  return { x: n.position.x, y: n.position.y }
}

/** 节点对齐线候选：左/中/右 与 上/中/下（绝对坐标）。 */
function nodeAlignLines(n: Node) {
  const spec = specOf(String(n.type))
  const style = (n.style ?? {}) as Record<string, unknown>
  const w = Number.parseFloat(String(style.width ?? '')) || spec.size.width
  const h = Number.parseFloat(String(style.height ?? '')) || spec.size.height
  const p = absPos(n)
  return {
    xs: [p.x, p.x + w / 2, p.x + w],
    ys: [p.y, p.y + h / 2, p.y + h]
  }
}

function onNodeDrag({ node, nodes: draggedNodes }: { node: Node; nodes: Node[] }) {
  if (!canEdit.value || draggedNodes.length > 1) {
    guides.value = { x: null, y: null }
    return
  }
  // 整组拖动不做吸附：多节点组合各自找线会互相拉扯
  const snap = computeSnap(node)
  guides.value = { x: snap.gx, y: snap.gy }
  // 拖动中只做视觉吸附（每次 mousemove 会被拖拽重算覆盖，最终落点由 dragStop 保证）
  if (snap.dx) {
    node.position.x += snap.dx
  }
  if (snap.dy) {
    node.position.y += snap.dy
  }
}

/** 在其余节点中找最近的边/中心对齐线，返回吸附位移与参照线位置。 */
function computeSnap(node: Node): { dx: number; dy: number; gx: number | null; gy: number | null } {
  const self = nodeAlignLines(node)
  const selfMinX = Math.min(...self.xs)
  const selfMaxX = Math.max(...self.xs)
  const selfMinY = Math.min(...self.ys)
  const selfMaxY = Math.max(...self.ys)
  let bestX: { delta: number; at: number } | null = null
  let bestY: { delta: number; at: number } | null = null
  const others = snapLineCache ?? nodes.value.map((n) => ({ id: n.id, ...nodeAlignLines(n) }))
  for (const other of others) {
    if (other.id === node.id) {
      continue
    }
    const otherLines = other
    // 先按对齐线整体范围粗筛：离得远的节点不可能吸附，跳过 3×3 内层循环。
    const nearX = Math.max(...otherLines.xs) >= selfMinX - SNAP_DISTANCE
      && Math.min(...otherLines.xs) <= selfMaxX + SNAP_DISTANCE
    const nearY = Math.max(...otherLines.ys) >= selfMinY - SNAP_DISTANCE
      && Math.min(...otherLines.ys) <= selfMaxY + SNAP_DISTANCE
    if (!nearX && !nearY) {
      continue
    }
    if (nearX) {
      for (const x of self.xs) {
        for (const cx of otherLines.xs) {
          const d = cx - x
          if (Math.abs(d) <= SNAP_DISTANCE && (!bestX || Math.abs(d) < Math.abs(bestX.delta))) {
            bestX = { delta: d, at: cx }
          }
        }
      }
    }
    if (nearY) {
      for (const y of self.ys) {
        for (const cy of otherLines.ys) {
          const d = cy - y
          if (Math.abs(d) <= SNAP_DISTANCE && (!bestY || Math.abs(d) < Math.abs(bestY.delta))) {
            bestY = { delta: d, at: cy }
          }
        }
      }
    }
  }
  return { dx: bestX?.delta ?? 0, dy: bestY?.delta ?? 0, gx: bestX?.at ?? null, gy: bestY?.at ?? null }
}

function onNodeDragStop(payload: { node: Node; nodes: Node[] }) {
  nodeDragging.value = false
  snapLineCache = null
  // Alt + 拖动：原节点回原位，在落点复制一份（保留连线）
  const altCopy = altDrag && altDrag.alt && altDrag.id === payload.node.id && payload.nodes.length <= 1
  const altOrigin = altCopy && altDrag ? altDrag.start : null
  const altOffset = altOrigin
    ? { x: payload.node.position.x - altOrigin.x, y: payload.node.position.y - altOrigin.y }
    : null
  altDrag = null
  if (altOrigin && altOffset) {
    payload.node.position.x = altOrigin.x
    payload.node.position.y = altOrigin.y
    const modelNode = nodes.value.find((item) => item.id === payload.node.id)
    if (modelNode) {
      modelNode.position.x = altOrigin.x
      modelNode.position.y = altOrigin.y
    }
    const copied = cloneNodesWithEdges([payload.node.id], altOffset)
    if (copied.length) {
      applySelection(copied)
      commit()
      notify('已复制节点', 'success')
      guides.value = { x: null, y: null }
      return
    }
  }
  // 松手时最终吸附：事件流末尾可能丢帧，落点必须保证对齐。
  // 渲染跟 payload 节点走，保存跟模型节点走，两边都要改。
  if (canEdit.value && payload.nodes.length === 1) {
    const snap = computeSnap(payload.node)
    if (snap.dx || snap.dy) {
      payload.node.position.x += snap.dx
      payload.node.position.y += snap.dy
      const modelNode = nodes.value.find((item) => item.id === payload.node.id)
      if (modelNode && modelNode !== payload.node) {
        modelNode.position.x = payload.node.position.x
        modelNode.position.y = payload.node.position.y
      }
    }
  }
  guides.value = { x: null, y: null }
  // 松手才选中被拖的节点：胶囊在松开时出现（按下/拖动过程中不出现）。
  // 整组拖动（nodes.length > 1）时保留原多选，不收敛。
  if (payload.nodes.length <= 1) {
    applySelection([payload.node.id])
  }
  // 拖完顺手静音提示词条：移动节点是在摆版面，不是要改内容，
  // 松手就弹出编辑框既挡视线又容易误触。点一下节点（左键）才恢复。
  promptBarMuted.value = true
  // 恢复拖动期间暂停的两处全图 watch，并补一次协作差异。
  // resume 后 watch 内部的调度可能自己补一帧，这里的显式调用由 60ms 定时器合并，不会重复发。
  historyWatcher.resume()
  graphWatcher.resume()
  scheduleCollabFlush()
  commit()
}

/** 平移/缩放期间临时关掉浮层毛玻璃，避免每帧重新采样整块背景。停手 140ms 后恢复。 */
const viewportMoving = ref(false)
let viewportIdleTimer: ReturnType<typeof setTimeout> | null = null
let viewportIdleRaf = 0

/* ---------- 连线点击：高亮 → 剪刀 → 取消关联 ---------- */
const edgeFocus = ref<{ id: string; x: number; y: number } | null>(null)
const edgeScissor = ref(false)

function paintEdge(edgeId: string, on: boolean) {
  const edge = edges.value.find((item) => item.id === edgeId)
  if (!edge) {
    return
  }
  edge.style = on
    ? { ...EDGE_STYLE.style, strokeWidth: 2.4, stroke: 'var(--cv-accent)' }
    : { ...EDGE_STYLE.style }
}

function clearEdgeFocus() {
  if (edgeFocus.value) {
    paintEdge(edgeFocus.value.id, false)
  }
  edgeFocus.value = null
  edgeScissor.value = false
}

function onEdgeClick(payload: { event: MouseEvent | TouchEvent; edge: { id: string } }) {
  const id = payload.edge?.id
  if (!id) {
    return
  }
  const event = payload.event as MouseEvent
  if (edgeFocus.value?.id === id) {
    // 第二次点同一条线：在点击处给出剪刀
    edgeScissor.value = true
    edgeFocus.value = { id, x: event.clientX, y: event.clientY }
    return
  }
  clearEdgeFocus()
  edgeFocus.value = { id, x: event.clientX, y: event.clientY }
  paintEdge(id, true)
}

/** 剪断连线：删边 + 把对应资产从目标节点的参考里移除。 */
function cutEdge() {
  const focus = edgeFocus.value
  if (!focus) {
    return
  }
  const edge = edges.value.find((item) => item.id === focus.id)
  edgeFocus.value = null
  edgeScissor.value = false
  if (!edge) {
    return
  }
  const source = findNode(edge.source)
  const target = findNode(edge.target)
  if (target && Array.isArray(target.data.references) && source?.data.url) {
    target.data.references = target.data.references.filter(
      (item: { url?: string }) => item?.url !== source.data.url
    )
  }
  edges.value = edges.value.filter((item) => item.id !== edge.id)
  commit()
  notify('已取消关联，并从参考里移除', 'success')
}

function onViewportChange(viewport: { x: number; y: number; zoom: number }) {
  zoom.value = viewport.zoom
  vp.value = { x: viewport.x, y: viewport.y, zoom: viewport.zoom }
  if (restoringViewport) {
    // 还原视口过程中触发的变更不是用户操作，不排保存
    return
  }
  scheduleViewportSave()
  if (!viewportMoving.value) {
    viewportMoving.value = true
  }
  if (viewportIdleTimer) {
    clearTimeout(viewportIdleTimer)
  }
  viewportIdleTimer = setTimeout(() => {
    viewportIdleTimer = null
    // 放到下一帧恢复，让最后一帧的 transform 先落地，避免毛玻璃回来时闪一下
    viewportIdleRaf = requestAnimationFrame(() => {
      viewportMoving.value = false
    })
  }, 140)
}

/* ---------- 多选胶囊工具栏 / 打组 / 批量关联 ---------- */

const groupMenuOpen = ref(false)
const batchConnectActive = ref(false)

/** 多选节点的包围盒（flow 坐标）。 */
const selectionBox = computed(() => {
  if (selectedIds.value.length < 2 || nodeDragging.value) {
    return null
  }
  let minX = Infinity
  let minY = Infinity
  let maxX = -Infinity
  let maxY = -Infinity
  for (const id of selectedIds.value) {
    const node = nodes.value.find((item) => item.id === id)
    if (!node) continue
    const size = nodeSize(node)
    const p = absPos(node)
    minX = Math.min(minX, p.x)
    minY = Math.min(minY, p.y)
    maxX = Math.max(maxX, p.x + size.width)
    maxY = Math.max(maxY, p.y + size.height)
  }
  if (!Number.isFinite(minX)) {
    return null
  }
  return { minX, minY, maxX, maxY }
})

/** 选区胶囊的屏幕定位。 */
const selectionCapsule = computed(() => {
  const box = selectionBox.value
  if (!box || !canEdit.value) {
    return null
  }
  const zoom = vp.value.zoom
  return {
    left: vp.value.x + box.minX * zoom,
    top: vp.value.y + box.minY * zoom,
    width: (box.maxX - box.minX) * zoom,
    height: (box.maxY - box.minY) * zoom
  }
})

const hasGroupedSelection = computed(() =>
  nodes.value.some(
    (node) => selectedIds.value.includes(node.id) && (node.type === 'FRAME' || node.data.parentNode)
  )
)

watch([selectedIds, nodeDragging], () => {
  groupMenuOpen.value = false
  if (batchConnectActive.value && selectedIds.value.length < 2) {
    batchConnectActive.value = false
  }
})

// 兜底：拖动被异常中断（例如 Esc 取消）时也要放开 watcher，避免保存/协作永久停摆。
watch(nodeDragging, (dragging, wasDragging) => {
  if (wasDragging && !dragging) {
    historyWatcher.resume()
    graphWatcher.resume()
  }
})

function groupSelection() {
  if (!ensureEditable() || selectedIds.value.length < 2) {
    return
  }
  groupMenuOpen.value = false
  const members = nodes.value.filter(
    (n) => selectedIds.value.includes(n.id) && n.type !== 'FRAME'
  )
  if (members.length < 2) {
    notify('至少选中两个内容节点才能打组', 'info')
    return
  }
  const boxes = members.map((n) => {
    const size = nodeSize(n)
    const p = absPos(n)
    return { n, x: p.x, y: p.y, w: size.width, h: size.height }
  })
  const pad = 28
  const titleSpace = 40
  const minX = Math.min(...boxes.map((b) => b.x)) - pad
  const minY = Math.min(...boxes.map((b) => b.y)) - titleSpace
  const maxX = Math.max(...boxes.map((b) => b.x + b.w)) + pad
  const maxY = Math.max(...boxes.map((b) => b.y + b.h)) + pad
  const groupIndex = nodes.value.filter((n) => n.type === 'FRAME').length + 1
  const id = `frame-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 5)}`
  // 挂组：成员坐标转成相对背板，顶层 parentNode 才是 Vue Flow 认的父子关系
  for (const b of boxes) {
    b.n.parentNode = id
    b.n.data.parentNode = id
    b.n.position.x -= minX
    b.n.position.y -= minY
  }
  nodes.value.push({
    id,
    type: 'FRAME',
    position: { x: minX, y: minY },
    style: { width: `${maxX - minX}px`, height: `${maxY - minY}px` },
    data: { ...defaultData('FRAME'), title: `Group ${groupIndex}` }
  })
  commit()
  notify(`已打组为 Group ${groupIndex}，拖动背板可整组移动`, 'success')
}

function ungroupSelection() {
  if (!ensureEditable()) {
    return
  }
  groupMenuOpen.value = false
  const frames = nodes.value.filter((n) => n.type === 'FRAME' && selectedIds.value.includes(n.id))
  if (!frames.length) {
    notify('选区里没有可解散的组', 'info')
    return
  }
  const freed: string[] = []
  for (const frame of frames) {
    for (const child of nodes.value) {
      if (child.data.parentNode !== frame.id) continue
      child.position.x += frame.position.x
      child.position.y += frame.position.y
      delete child.parentNode
      delete child.data.parentNode
      freed.push(child.id)
    }
  }
  const frameIds = new Set(frames.map((f) => f.id))
  nodes.value = nodes.value.filter((n) => !frameIds.has(n.id))
  nodes.value.forEach((n) => {
    n.selected = freed.includes(n.id)
  })
  selectedIds.value = freed
  commit()
  notify('已解散打组', 'success')
}

function downloadSelection() {
  const media = nodes.value.filter((n) => selectedIds.value.includes(n.id) && n.data.url)
  if (!media.length) {
    notify('选区里没有可下载的媒体产物', 'info')
    return
  }
  media.forEach((n) => downloadNode(n.id))
}

async function saveSelectionToAssets() {
  const media = nodes.value.filter(
    (n) => selectedIds.value.includes(n.id) && n.data.url && !n.data.assetId
  )
  if (!media.length) {
    notify('选区里的产物都已入库，或没有媒体', 'info')
    return
  }
  for (const n of media) {
    await uploadMediaToAssets({
      id: n.id,
      url: n.data.url as string,
      title: (n.data.title as string) || ''
    })
  }
}

function startBatchConnect() {
  if (!ensureEditable() || selectedIds.value.length < 2) {
    return
  }
  batchConnectActive.value = true
  notify(`点一个目标节点，把选中的 ${selectedIds.value.length} 个节点都连到它；Esc 取消`, 'info')
}

function removeNode(nodeId: string) {
  const plan = studioMode.value ? planStudioDelete(nodes.value, [nodeId]) : null
  if (plan?.blocked) {
    ElMessage.warning(plan.blocked)
    return
  }
  const node = nodes.value.find((item) => item.id === nodeId)
  if (studioMode.value && node?.data?.studioRole === 'storyboardSkill') {
    // 技能节点可以删，但要说明后果：已铺的分镜会失去技能，重新点「分镜」会自动重建
    void ElMessageBox.confirm(
      '删除「分镜执行」技能节点后，已铺的分镜节点会失去技能；重做分镜时会自动重建。确定删除吗？',
      '删除分镜技能节点',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' }
    )
      .then(() => dropNodes(new Set([nodeId])))
      .catch(() => undefined)
    return
  }
  if (plan?.cascade.length) {
    // 删剧本会连带删掉内容与版本记录，先说清楚再删
    void ElMessageBox.confirm(
      '删除剧本节点会把剧本正文和改稿记录一起删掉，之后需要重新粘贴。确定删除吗？',
      '删除剧本节点',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' }
    )
      .then(() => dropNodes(new Set([nodeId, ...plan.cascade])))
      .catch(() => undefined)
    return
  }
  dropNodes(new Set([nodeId, ...(plan?.cascade ?? [])]))
}

/** 真正从画布里摘掉一批节点（含连线），供删除路径共用。 */
function dropNodes(drop: Set<string>) {
  nodes.value = nodes.value.filter((node) => !drop.has(node.id))
  edges.value = edges.value.filter((edge) => !drop.has(edge.source) && !drop.has(edge.target))
  selectedIds.value = selectedIds.value.filter((id) => !drop.has(id))
  commit()
}

function deleteSelection() {
  if (!ensureEditable() || !selectedIds.value.length) {
    return
  }
  const plan = studioMode.value ? planStudioDelete(nodes.value, [...selectedIds.value]) : null
  if (plan?.blocked) {
    ElMessage.warning(plan.blocked)
    return
  }
  dropNodes(new Set([...selectedIds.value, ...(plan?.cascade ?? [])]))
}

/**
 * 克隆节点并带上关联关系（对齐参考项目）：
 * - 内部边（两端都在被复制集合里）：两端 id 都映射到副本；
 * - 入边（外部节点 → 被复制节点）：保留原上游，只把目标换成副本，等于副本沿用同一份参考来源；
 * - 出边（被复制节点 → 外部节点）：不复制，避免让原有下游突然引用副本。
 */
function cloneNodesWithEdges(sourceIds: string[], offset: { x: number; y: number }): string[] {
  const sources = sourceIds
    .map((id) => nodes.value.find((node) => node.id === id))
    .filter((node): node is Node => !!node)
  if (!sources.length) {
    return []
  }
  const stamp = Date.now().toString(36)
  const idMap = new Map<string, string>()
  const newIds: string[] = []
  sources.forEach((source, index) => {
    const newId = `${source.data.type.toLowerCase()}-${stamp}-${index}-${Math.random().toString(36).slice(2, 5)}`
    idMap.set(source.id, newId)
    newIds.push(newId)
    const copy = JSON.parse(JSON.stringify(source.data)) as CanvasNodeData
    copy.status = 'IDLE'
    copy.progress = 0
    copy.error = ''
    copy.jobId = null
    // 副本保留复制来的产物（旧视频/图片/音频照常显示）；
    // 打上 duplicated 标记：生成成功后会把这一批旧产物清掉，只留新生成的。
    copy.duplicated = true
    copy.status = 'DONE'
    copy.progress = 100
    copy.error = ''
    copy.jobId = null
    copy.genStage = ''
    copy.uploading = false
    // 副本加后缀，一眼能分清来源
    copy.title = copy.title?.trim() ? `${copy.title.trim()}_副本` : copy.title
    // 副本算当前用户建的（复制别人的节点后，标记跟着变成自己）
    copy.createdBy = creatorTag()
    const size = nodeSize(source)
    nodes.value.push({
      id: newId,
      type: source.type,
      position: { x: source.position.x + offset.x, y: source.position.y + offset.y },
      style: { width: `${size.width}px`, height: `${size.height}px` },
      data: copy
    })
  })

  const copiedSet = new Set(sources.map((node) => node.id))
  // 副本的组归属：父背板也一起复制了就挂新背板，否则脱离原组转绝对坐标
  for (const newId of newIds) {
    const node = nodes.value.find((item) => item.id === newId)
    if (!node) continue
    const parentKey = node.data.parentNode as string | undefined
    if (!parentKey) continue
    const mapped = idMap.get(parentKey)
    if (mapped) {
      node.data.parentNode = mapped
    } else {
      const parent = sources.find((s) => s.id === parentKey)
      if (parent) {
        node.position.x += parent.position.x
        node.position.y += parent.position.y
      }
      delete node.data.parentNode
    }
  }
  const nodeExists = (id: string) => nodes.value.some((node) => node.id === id)
  const newEdges: any[] = []
  edges.value.forEach((edge) => {
    if (copiedSet.has(edge.source) && copiedSet.has(edge.target)) {
      newEdges.push({
        ...edge,
        id: edgeId(),
        source: idMap.get(edge.source) ?? edge.source,
        target: idMap.get(edge.target) ?? edge.target
      })
    } else if (copiedSet.has(edge.target) && !copiedSet.has(edge.source) && nodeExists(edge.source)) {
      // 上游 → 副本：把源节点上游的连线也接到副本上
      newEdges.push({ ...edge, id: edgeId(), target: idMap.get(edge.target) ?? edge.target })
    } else if (copiedSet.has(edge.source) && !copiedSet.has(edge.target) && nodeExists(edge.target)) {
      // 副本 → 下游：下游连线也带到副本上
      newEdges.push({ ...edge, id: edgeId(), source: idMap.get(edge.source) ?? edge.source })
    }
  })
  edges.value.push(...newEdges)
  // 参考素材里指向画布节点的，补一条副本的上游连线
  linkCopiedReferences(newIds)
  return newIds
}

function duplicateNode(nodeId: string) {
  const newIds = cloneNodesWithEdges([nodeId], { x: 44, y: 44 })
  if (!newIds.length) {
    return
  }
  selectedIds.value = [newIds[0]]
  commit()
}

/* ---------- 复制 / 粘贴（⌘C / ⌘V） ---------- */
interface ClipboardNode {
  id: string
  type: string
  position: { x: number; y: number }
  style: Record<string, unknown>
  data: CanvasNodeData
}
interface CanvasClipboard {
  nodes: ClipboardNode[]
  edges: Array<{ source: string; target: string; sourceHandle?: string | null; targetHandle?: string | null }>
}

const CLIPBOARD_KEY = 'soartv.canvas.clipboard'
const nodeClipboard = ref<CanvasClipboard | null>(null)
let pasteCount = 0

function readClipboardFromStorage(): CanvasClipboard | null {
  try {
    const raw = localStorage.getItem(CLIPBOARD_KEY)
    return raw ? (JSON.parse(raw) as CanvasClipboard) : null
  } catch {
    return null
  }
}

function copySelection() {
  if (!ensureEditable()) {
    return
  }
  const ids = new Set(selectedIds.value)
  if (!ids.size) {
    return
  }
  const picked = nodes.value.filter((node) => ids.has(node.id))
  const clip: CanvasClipboard = {
    nodes: picked.map((node) => ({
      id: node.id,
      type: String(node.type),
      position: { x: node.position.x, y: node.position.y },
      style: { ...((node.style ?? {}) as Record<string, unknown>) },
      data: JSON.parse(JSON.stringify(node.data)) as CanvasNodeData
    })),
    edges: edges.value
      .filter((edge) => ids.has(edge.source) && ids.has(edge.target))
      .map((edge) => ({
        source: edge.source,
        target: edge.target,
        sourceHandle: edge.sourceHandle ?? null,
        targetHandle: edge.targetHandle ?? null
      }))
  }
  nodeClipboard.value = clip
  pasteCount = 0
  try {
    // 存一份到 localStorage：刷新或换画布后还能粘贴
    localStorage.setItem(CLIPBOARD_KEY, JSON.stringify(clip))
  } catch {
    // 隐身模式写不了，忽略
  }
  notify(`已复制 ${clip.nodes.length} 个节点`, 'success')
}

function pasteClipboard() {
  if (!ensureEditable()) {
    return
  }
  const clip = nodeClipboard.value ?? readClipboardFromStorage()
  if (!clip || !clip.nodes.length) {
    notify('剪贴板里没有可粘贴的节点', 'info')
    return
  }
  nodeClipboard.value = clip
  pasteCount += 1
  // 粘到当前视口中心，连续粘贴依次错开
  const center = screenToFlowCoordinate({ x: window.innerWidth / 2, y: window.innerHeight / 2 })
  const minX = Math.min(...clip.nodes.map((item) => item.position.x))
  const minY = Math.min(...clip.nodes.map((item) => item.position.y))
  const offsetX = center.x - minX + (pasteCount - 1) * 28
  const offsetY = center.y - minY + (pasteCount - 1) * 28
  const stamp = Date.now().toString(36)
  const idMap = new Map<string, string>()
  const newIds: string[] = []

  clip.nodes.forEach((item, index) => {
    const newId = `${String(item.type).toLowerCase()}-${stamp}-${index}-${Math.random().toString(36).slice(2, 5)}`
    idMap.set(item.id, newId)
    newIds.push(newId)
    const data = JSON.parse(JSON.stringify(item.data)) as CanvasNodeData
    data.title = data.title?.trim() ? `${data.title.trim()}_copy` : data.title
    // 粘贴出来的节点算当前用户建的
    data.createdBy = creatorTag()
    // 粘贴出来的副本：带着旧产物（视频/图片/音频照常显示），
    // 但打上 duplicated 标记——生成成功后把旧产物清掉，只留新生成的。
    data.duplicated = true
    data.status = data.url ? 'DONE' : 'IDLE'
    data.progress = data.url ? 100 : 0
    data.error = ''
    data.jobId = null
    let x = item.position.x
    let y = item.position.y
    const parentKey = data.parentNode as string | undefined
    if (parentKey) {
      const mapped = idMap.get(parentKey)
      if (mapped) {
        data.parentNode = mapped
      } else {
        const sourceParent = clip.nodes.find((node) => node.id === parentKey)
        if (sourceParent) {
          x += sourceParent.position.x
          y += sourceParent.position.y
        }
        delete data.parentNode
      }
    }
    nodes.value.push({
      id: newId,
      type: item.type,
      position: { x: x + offsetX, y: y + offsetY },
      style: { ...item.style },
      data
    })
  })

  clip.edges.forEach((edge) => {
    const source = idMap.get(edge.source)
    const target = idMap.get(edge.target)
    if (!source || !target) {
      return
    }
    edges.value.push({
      id: edgeId(),
      source,
      target,
      sourceHandle: edge.sourceHandle ?? undefined,
      targetHandle: edge.targetHandle ?? undefined,
      ...EDGE_STYLE
    })
  })

  // 粘贴集合以外的连线（源节点的上游/下游）也带到副本上：
  // 之前只复制「两端都选中」的边，粘贴出来的副本和原来连着的节点就断开了。
  const pastedIds = new Set(clip.nodes.map((item) => item.id))
  const addedPairs = new Set(edges.value.map((edge) => `${edge.source}->${edge.target}`))
  edges.value.forEach((edge) => {
    const sourceIn = pastedIds.has(edge.source)
    const targetIn = pastedIds.has(edge.target)
    if (!sourceIn && !targetIn) {
      return
    }
    if (sourceIn && targetIn) {
      // 集合内部的边前面已经复制过
      return
    }
    const source = idMap.get(edge.source) ?? edge.source
    const target = idMap.get(edge.target) ?? edge.target
    if (!nodes.value.some((item) => item.id === source) || !nodes.value.some((item) => item.id === target)) {
      return
    }
    const pair = `${source}->${target}`
    if (addedPairs.has(pair)) {
      return
    }
    addedPairs.add(pair)
    edges.value.push({ ...edge, id: edgeId(), source, target })
  })

  linkCopiedReferences(newIds)
  applySelection(newIds)
  commit()
  notify(`已粘贴 ${newIds.length} 个节点`, 'success')
}

/** 副本的参考素材若就是画布节点，补一条连线，保证「参考栏」和画布关联对得上。 */
function linkCopiedReferences(copies: string[]) {
  for (const id of copies) {
    const node = nodes.value.find((item) => item.id === id)
    const refs = Array.isArray(node?.data.references) ? node.data.references : []
    for (const ref of refs) {
      const sourceId = String(ref?.id ?? '')
      if (!sourceId || sourceId === id) {
        continue
      }
      if (!nodes.value.some((item) => item.id === sourceId)) {
        continue
      }
      connectNodes(sourceId, id)
    }
  }
}

function duplicateSelection() {
  if (!ensureEditable()) {
    return
  }
  const newIds = cloneNodesWithEdges([...selectedIds.value], { x: 44, y: 44 })
  if (!newIds.length) {
    return
  }
  selectedIds.value = newIds
  commit()
}

/** 节点改名后，把所有引用它的地方改成新名字（参考素材名 + @[ref:旧名] token）。 */
function renameReferences(nodeId: string, from: string, to: string) {
  const node = findNode(nodeId)
  const url = (node?.data.url as string) || ''
  let changed = false
  for (const item of nodes.value) {
    const refs = (item.data as CanvasNodeData).references
    if (Array.isArray(refs)) {
      for (const ref of refs) {
        const hitName = from && ref?.name === from
        const hitUrl = url && ref?.url === url
        if ((hitName || hitUrl) && ref?.name !== to) {
          ref.name = to
          changed = true
        }
      }
    }
    const prompt = (item.data as CanvasNodeData).prompt
    if (typeof prompt === 'string' && from && to && prompt.includes(`@[ref:${from}]`)) {
      ;(item.data as CanvasNodeData).prompt = prompt.split(`@[ref:${from}]`).join(`@[ref:${to}]`)
      changed = true
    }
  }
  if (changed) {
    commit()
  }
}

function resizeNode(nodeId: string, width: number, height: number) {
  const node = findGraphNode(nodeId) ?? findNode(nodeId)
  if (!node) {
    return
  }
  const spec = specOf(node.data.type)
  const style = {
    ...(node.style ?? {}),
    width: `${Math.round(Math.max(spec.min.width, width))}px`,
    height: `${Math.round(Math.max(spec.min.height, height))}px`
  }
  node.style = style
  updateNode(nodeId, { style })
}

/** 按画幅同步媒体节点宽高：横屏基准宽 352、竖屏取一半，另一边按比例推算。 */
function syncNodeRatio(nodeId: string, size: string) {
  const node = findNode(nodeId)
  if (!node || !VERSIONED_TYPES.has(node.data.type)) {
    return
  }
  const display = mediaDisplaySize(size)
  if (!display) {
    return
  }
  const style = { ...(node.style ?? {}), width: `${display.width}px`, height: `${display.height}px` }
  node.style = style
  updateNode(nodeId, { style })
}

const mediaSizePromises = new Map<string, Promise<string | null>>()

/** 读取图片/视频产物的真实像素尺寸，用来把节点比例调到和画面一致。 */
function detectMediaSize(url: string, type: 'IMAGE' | 'VIDEO'): Promise<string | null> {
  const cached = mediaSizePromises.get(url)
  if (cached) {
    return cached
  }
  const pending = new Promise<string | null>((resolve) => {
    let settled = false
    const finish = (width: number, height: number) => {
      if (settled) {
        return
      }
      settled = true
      resolve(width > 0 && height > 0 ? `${width}x${height}` : null)
    }
    if (type === 'IMAGE') {
      // 量比例只为了宽高比，用降采样后的预览图当探针：整张 4K 原图解码一次要几十毫秒，
      // 开画布时几十个节点一起量就是几秒主线程，而这只是想知道它是 16:9 还是 9:16。
      previewSrc(url)
        .then((probe) => {
          const image = new Image()
          image.onload = () => finish(image.naturalWidth, image.naturalHeight)
          image.onerror = () => {
            // 后端还没有缩略图接口（旧版本）时退回原图量一次，别让老节点丢比例
            if (probe === url) {
              finish(0, 0)
              return
            }
            const fallback = new Image()
            fallback.onload = () => finish(fallback.naturalWidth, fallback.naturalHeight)
            fallback.onerror = () => finish(0, 0)
            fallback.src = url
          }
          image.src = probe
        })
        .catch(() => finish(0, 0))
    } else {
      const video = document.createElement('video')
      video.preload = 'metadata'
      video.muted = true
      video.onloadedmetadata = () => {
        finish(video.videoWidth, video.videoHeight)
        video.removeAttribute('src')
        video.load()
      }
      video.onerror = () => finish(0, 0)
      video.src = url
    }
  })
  mediaSizePromises.set(url, pending)
  return pending
}

/** 产物挂上节点后：按真实尺寸重设显示比例，不改写生成参数 size。 */
async function fitNodeToMedia(nodeId: string) {
  const node = findNode(nodeId)
  if (!node || !node.data.url || !VERSIONED_TYPES.has(node.data.type)) {
    return
  }
  // 产物比例已经落库就别再量：量一次等于把原图解码一遍，几百个节点就是几秒白卡
  if (/^\d+x\d+$/.test(String(node.data.mediaSize || ''))) {
    return
  }
  const url = node.data.url
  const type = node.data.type as 'IMAGE' | 'VIDEO'
  const size = await detectMediaSize(url, type)
  if (!size) {
    return
  }
  const current = findNode(nodeId)
  if (!current || current.data.url !== url) {
    return
  }
  current.data.mediaSize = size
  syncNodeRatio(nodeId, size)
  syncUpscaleSizesForVideo(nodeId)
  commit()
}

/** 超分节点尺寸跟着直接上游的视频节点走（重新进入画布后保持一致）。 */
function syncUpscaleNodeSize(node: any) {
  if (!node || node.data.type !== 'UPSCALE') {
    return
  }
  const source = directUpstreamNodes(node.id).find((item) => item.data.type === 'VIDEO')
  if (!source) {
    return
  }
  const size = nodeSize(source)
  const current = nodeSize(node)
  if (current.width === size.width && current.height === size.height) {
    return
  }
  const style = { ...(node.style ?? {}), width: `${size.width}px`, height: `${size.height}px` }
  node.style = style
  updateNode(node.id, { style })
}

/** 一次把画布上所有超分节点对齐到它们关联的视频节点尺寸。 */
function syncAllUpscaleSizes() {
  nodes.value.filter((node) => node.data.type === 'UPSCALE').forEach((node) => syncUpscaleNodeSize(node))
}

/** 某个视频节点尺寸变了（例如按真实分辨率校正后），同步它下游的超分节点。 */
function syncUpscaleSizesForVideo(videoId: string) {
  edges.value
    .filter((edge) => edge.source === videoId)
    .forEach((edge) => syncUpscaleNodeSize(findNode(edge.target)))
}

function currentZoom() {
  return getViewport().zoom || 1
}

function selectAll() {
  applySelection(nodes.value.map((node) => node.id))
}

/* ---------- 生成 ---------- */

function findNode(nodeId: string) {
  return nodes.value.find((node) => node.id === nodeId) ?? null
}

function upstreamNodes(nodeId: string): any[] {
  const result: any[] = []
  const seen = new Set<string>([nodeId])
  const queue = [nodeId]
  while (queue.length) {
    const current = queue.shift()!
    edges.value
      // 分镜板到分镜组是画布上的展开关系，不是生成输入：跳过，别把整场镜头表带进请求
      .filter(
        (edge) =>
          edge.target === current && findNode(edge.source)?.data?.studioRole !== 'storyboard'
      )
      .forEach((edge) => {
        if (seen.has(edge.source)) {
          return
        }
        seen.add(edge.source)
        const source = findNode(edge.source)
        if (source) {
          result.push(source)
          queue.push(source.id)
        }
      })
  }
  return result
}

/** 直接连到该节点的上游（不递归）：参考素材只该收用户亲手连上的那些。 */
function directUpstreamNodes(nodeId: string): any[] {
  return edges.value
    .filter(
      (edge) =>
        edge.target === nodeId && findNode(edge.source)?.data?.studioRole !== 'storyboard'
    )
    .map((edge) => findNode(edge.source))
    .filter((item): item is NonNullable<typeof item> => !!item)
}

function buildParams(data: CanvasNodeData) {
  // 提示词条里平铺的配置项都会随生成任务一起提交，服务商不认的字段由后端忽略。
  const common = {
    quality: data.quality || '',
    count: Number(data.count || 1) || 1,
    negativePrompt: data.negativePrompt || '',
    referenceMode: data.referenceMode || 'all',
    // 带类型提交：后端据此把素材分进 images / videos / audios，
    // 否则视频会被当成「参考图」发给上游，直接被判格式不支持。
    // 没有地址的引用不是素材（云端没返回 / 节点产物被清空），直接删掉，不提交给模型；
    // 有地址但取不到文件的情况不在这里删——后端提交前会校验并阻断，列表里保持原样。
    references: (data.references ?? [])
      .filter((item) => !!String(item?.url ?? '').trim())
      .map((item) => ({ id: item.id, url: item.url, type: item.type, name: item.name }))
  }
  switch (data.type) {
    case 'IMAGE':
      return {
        ...common,
        size: data.size ?? '1792x1024',
        // 比例字段单独提交：多数服务商文档要求 aspect_ratio 是 16:9 这类枚举，像素走 size。
        ratio: (data.ratio as string) || ratioForPixels(data.size) || '16:9'
      }
    case 'VIDEO': {
      // 时长范围由参数面板按模型档位校正（插件模型是 4~30，Muse 这类能到 60），
      // 这里只取整、不再硬夹 5~15：硬夹会把「选 30 秒」悄悄提交成 15 秒，
      // 生成的视频自然只有 15 秒。
      const duration = Math.max(1, Math.round(Number(data.duration) || 5))
      const ratio = (data.ratio as string) || ratioForPixels(data.size) || '16:9'
      return {
        ...common,
        size: data.size ?? '1280x720',
        duration: String(duration),
        ratio,
        // 网关的 resolution 是 480p/720p/1080p 这种枚举，不是像素 size
        resolution: String(data.quality || '720P').toLowerCase(),
        aspectRatio: ratio,
        // libTV 式「生成音频」开关：默认开启，只有显式关掉才是 false
        audio: data.generateAudio !== 'off'
      }
    }
    case 'AUDIO':
      return { ...common, voice: data.voice ?? 'alloy', format: data.format ?? 'mp3' }
    default:
      return common
  }
}

/**
 * 没有地址的引用不是素材（云端素材没返回、节点产物被清空）：生成前直接从参考列表删掉。
 * 有地址但取不到文件的情况不在这里处理——那种要保留在列表里，由后端提交前校验并阻断。
 */
function dropReferencesWithoutUrl(node: Node) {
  const refs = node.data.references
  if (!Array.isArray(refs) || !refs.length) {
    return
  }
  const kept = refs.filter((item) => !!String(item?.url ?? '').trim())
  if (kept.length !== refs.length) {
    node.data.references = kept
    touch()
  }
}

/**
 * 分镜节点的文字上游：把直连的 TEXT 节点正文拼成【场景要素】块，放在剧本前面。
 *
 * <p>场景图只是视觉依据（空间长什么样），场景图要素/空间骨架是文字依据（方位、锚点、坐标）。
 * 两份一起进请求，模型才不用从图里猜尺度，也不至于另编一套坐标。
 * 节点标题会当块名（例如「场景要素 · 维修间」），没标题时用「场景要素」。
 */
function sceneDocBlocks(nodeId: string, type: string): string[] {
  if (type !== 'SCRIPT') {
    return []
  }
  return directUpstreamNodes(nodeId)
    .filter((item) => item.data?.type === 'TEXT' && String(item.data.text ?? '').trim())
    .map((item) => `【${item.data.title || '场景要素'}】\n${String(item.data.text).trim()}`)
}

/** 把上游「生成配置」「技能」节点合并进来，让连线真正影响生成参数。 */
function collectContext(nodeId: string) {
  const node = findNode(nodeId)!
  const ups = upstreamNodes(nodeId)
  const config = ups.find((item) => item.data.type === 'CONFIG')?.data.config as
    | { size?: string; negativePrompt?: string; suffix?: string; prefix?: string }
    | undefined
  // 只有分镜板继承官方分镜技能；视频/图片/文本/站位图一律不继承上游技能
  const storyboardBoard =
    String(node.data.studioRole ?? '') === 'storyboard' && node.data.type === 'TEXT'
  const skillNode = storyboardBoard ? ups.find((item) => item.data.type === 'SKILL') : undefined
  // 分镜节点还要带上「场景要素」：上游文本节点给出方位、锚点与坐标，
  // 和场景图（视觉依据）一起给模型，才算拿到同一套空间，摆位与分镜才不各说各话。
  // 生成配置的「统一前缀」排在最前，「统一后缀」接在最后：一段素材、一层要求、一段任务。
  // 技能节点上的「补充本次任务要求」也要进请求：以前写了不生效，只在界面上看着像生效。
  // 资产图连着剧本技能节点，但剧本全文不能进图片提示词：只连链路，不搬正文
  const isStudioAsset = ['char', 'scene', 'prop'].includes(String(node.data.studioRole ?? ''))
  /** 参考素材用途：场景只取空间，角色只取形象，音频只取音色与台词 */
  const usageOf = (role: string, name: string, type?: string) => {
    if (type === 'AUDIO') {
      return `仅用于${name || '该角色'}的音色与指定台词`
    }
    if (role === 'scene') {
      return '仅采用空间布局、建筑与光线，不采用图中人物'
    }
    if (role === 'char') {
      return `仅控制${name || '该角色'}的五官、发型与面部比例；不得将身份、面部特征、体型或轮廓转移到场景中任何其他人物身上`
    }
    if (role === 'stageref') {
      return '仅用于人物站位与空间关系（谁在哪、朝哪、手接触什么），不采用该图的景别、机位与构图，也不采用图中人物长相与服装'
    }
    return undefined
  }
  // 只有分镜文本板用 storyboardRequest；分镜组现在是视频卡，走自己的 prompt
  const storyboardText =
    String(node.data.studioRole ?? '') === 'storyboard' && node.data.type === 'TEXT'
  // 分镜节点的提示词框显示的是分镜结果；真正提交给模型的是 storyboardRequest（系统指令 + 本场剧本）
  const basePrompt = storyboardText
    ? String(node.data.storyboardRequest ?? node.data.prompt ?? '')
    : String(node.data.prompt ?? '')
  const skillNote = storyboardBoard ? String(skillNode?.data?.text ?? '').trim() : ''
  const promptParts = [
    config?.prefix?.trim(),
    ...sceneDocBlocks(nodeId, node.data.type),
    basePrompt.trim(),
    skillNote,
    config?.suffix?.trim()
  ].filter(Boolean) as string[]
  const params: Record<string, unknown> = { ...buildParams(node.data) }
  if (config?.size && node.data.type !== 'AUDIO' && node.data.type !== 'TEXT') {
    params.size = config.size
  }
  if (config?.negativePrompt) {
    params.negativePrompt = config.negativePrompt
  }
  // 连线上的上游素材就是这次生成的关联资产，作为参考素材一起提交（图片/视频/音频都收）：
  // 之前只收图片和视频，音频连线被丢掉，模型拿不到参考音频。
  // 只收「直接连线」的素材：递归上游会把上游节点的自己的参考素材也带进来
  // （例如 32-2 → 32-2-尾帧视频 → 生成节点，32-2 本身没连过来却被算成参考视频）。
  // 分镜脚本节点（SCRIPT）也收：文本任务要把场景图/角色图交给模型「看」，才有看图分镜。
  if (['IMAGE', 'VIDEO', 'AUDIO'].includes(node.data.type) || node.data.type === 'SCRIPT' || storyboardText) {
    // 没有地址的媒体节点（产物被清空 / 云端还没同步回来）不算参考素材：跳过，
    // 不从列表里硬塞一条空项，也不因为它挡住整次生成。
    // 文本任务只收图片：视频/音频在对话接口里没有对应结构，后端也会忽略。
    const wanted = node.data.type === 'SCRIPT' || storyboardText
      ? ['IMAGE']
      : ['IMAGE', 'VIDEO', 'AUDIO']
    const refOf = (item: any) => ({
      url: item.data.url as string,
      type: item.data.type,
      name: String(item.data.title || ''),
      usage: usageOf(String(item.data.studioRole ?? ''), String(item.data.title || ''), item.data.type)
    })
    const linked = directUpstreamNodes(nodeId)
      .filter((item) => wanted.includes(item.data.type) && item.data.url)
      .map(refOf)
    // 分镜按剧本引入角色与场景：标题里的名字出现在剧本里才带上，不无差别塞图
    if (storyboardText) {
      const script = String(node.data.storyboardRequest ?? node.data.text ?? '')
      for (const item of nodes.value) {
        const role = String(item.data?.studioRole ?? '')
        if (item.data?.type !== 'IMAGE' || !item.data?.url || !['char', 'scene'].includes(role)) {
          continue
        }
        const name = String(item.data?.title ?? '').replace(/^[^·]*·\s*/, '').trim()
        if (name && script.includes(name)) {
          const ref = refOf(item)
          if (!linked.some((entry) => entry.url === ref.url)) {
            linked.push(ref)
          }
        }
      }
    }
    if (linked.length) {
      const merged = new Map<string, { url: string; type?: string; name?: string }>()
      for (const item of (params.references as Array<{ url?: string; type?: string; name?: string }>) ?? []) {
        if (item?.url) {
          merged.set(item.url, item as { url: string; type?: string; name?: string })
        }
      }
      for (const item of linked) {
        if (!merged.has(item.url)) {
          merged.set(item.url, item)
        }
      }
      params.references = [...merged.values()]
    }
  }
  // 参考素材编译（对齐 BeefTV）：@ 引用换成「图片1 / 音频2」编号，并在提示词前
  // 补一段【参考素材对照】，模型按编号认素材，改名/同名/顺序变化都不会串。
  // 提交前只拦「有地址但地址本身不可用」（例如 blob: 这种前端临时地址）：
  // 有地址却取不到文件（本地缺失 / 云端 404）由后端提交前校验并阻断，列表保持原样。
  const refs = (params.references as Array<{
    url?: string
    name?: string
    type?: string
    usage?: string
  }> | undefined) ?? []
  const badScheme = refs.find((item) => {
    const url = String(item?.url ?? '').trim()
    return !!url && !/^(https?:\/\/|data:|\/files\/|\/uploads\/)/i.test(url)
  })
  if (badScheme) {
    throw new Error(`参考素材「${badScheme.name || '未命名素材'}」的地址不可用（${String(badScheme.url).trim()}）：已阻止生成，请重新上传或更换素材`)
  }
  let prompt = promptParts.join('\n')
  if (Array.isArray(params.references)) {
    const refs = params.references as Array<{
      id?: string
      url: string
      type?: string
      name?: string
      usage?: string
    }>
    prompt = rescueMentionedReferences(prompt, refs)
    const nodeByUrl = new Map(
      nodes.value.filter((item) => item.data?.url).map((item) => [String(item.data.url), item])
    )
    // 同一张图被多条边/多个节点引用时只保留一次，避免参考里重复出现
    const seenRefUrls = new Set<string>()
    const uniqueRefs = refs.filter((item) => {
      const url = String(item.url ?? '')
      if (!url || seenRefUrls.has(url)) {
        return false
      }
      seenRefUrls.add(url)
      return true
    })
    const refsWithUsage = uniqueRefs.map((item) => {
      if (item.usage) {
        return item
      }
      const source = nodeByUrl.get(String(item.url))
      return {
        ...item,
        usage:
          usageOf(
            String(source?.data?.studioRole ?? ''),
            String(item.name ?? ''),
            item.type
          ) ?? undefined
      }
    })
    const originalPrompt = String(node.data.prompt ?? '')
    const compiled = compilePromptReferences(prompt, refsWithUsage)
    if (compiled.errors.length) {
      throw new Error(compiled.errors[0])
    }
    if (compiled.warnings.length) {
      ElMessage.warning(compiled.warnings[0])
    }
    // usage 只用于拼对照段，不提交给上游
    params.references = compiled.references.map(({ id, url, type, name }) => ({ id, url, type, name }))
    const hasLegend = prompt.includes('【参考素材对照】')
    prompt = compiled.legend && !hasLegend
      ? `${compiled.legend}\n\n${compiled.prompt}`
      : compiled.prompt
    // 参考素材对照写回节点供核对，但正文保持作者写的 @名字，不能写回编译后的 @图片N
    if (compiled.legend && !hasLegend && node.data.type !== 'TEXT' && originalPrompt) {
      node.data.prompt = `${compiled.legend}\n\n${originalPrompt}`
    }
  }
  // 资产图自己就带着技能拆出来的提示词，不再把「场景与资产」方法套到单张图上
  // 自身显式选的技能保留；从上游继承只允许分镜板
  const skillId = node.data.skillId ?? (storyboardBoard ? (skillNode?.data.skillId ?? null) : null)
  return { prompt, params, skillId: skillId ?? undefined }
}

/**
 * 让事件循环走一圈：节点遮罩上的流程文字改完要先渲染出来，再往下走下一步。
 * 120ms 对几十秒的视频生成可以忽略，但足够让人看清「提取资产 → 核对字段」。
 */
/**
 * 生成前自动补齐：提示词里 @ 了、但不在本次参考里的素材。
 *
 * <p>@ 的 token 是历史文本，参考素材条可能被协同同步/手动移除改过，两者会对不上；
 * 素材只要还在画布节点或资产库里，就按 url 找回来补进参考，避免整次生成被
 * 「引用已失效」卡住。真的找不到的素材仍然交给编译报错（不静默丢引用）。
 */
function rescueMentionedReferences(
  prompt: string,
  refs: Array<{ id?: string; url: string; type?: string; name?: string }>
): string {
  const known = new Set(refs.map((item) => String(item.url ?? '').trim()).filter(Boolean))
  const fileName = (value: string) => {
    const clean = value.split('?')[0].split('#')[0]
    const parts = clean.split('/')
    return (parts[parts.length - 1] || '').toLowerCase()
  }
  // token 里可能是素材上云前的 /files/... 路径，跟节点/资产现在的 https 地址不同；
  // 只按 url 精确匹配会找不到，这里再按文件名兜一次（同一文件上云后文件名不变）。
  const findMedia = (url: string) => {
    const name = fileName(url)
    const node = nodes.value.find((n) => {
      const value = String(n.data?.url ?? '').trim()
      return value === url || (name !== '' && fileName(value) === name)
    })
    if (node && node.data?.url) {
      return {
        url: String(node.data.url),
        type: String(node.data.type ?? ''),
        name: String(node.data.title ?? '')
      }
    }
    const asset = assets.value.find((a) => {
      const value = String(a.url ?? '').trim()
      return value === url || (name !== '' && fileName(value) === name)
    })
    if (asset?.url) {
      return { url: String(asset.url), type: String(asset.type ?? ''), name: String(asset.name ?? '') }
    }
    return null
  }
  let out = prompt
  const tokenRe = /@\[ref:([^\]]+)\]/g
  let match: RegExpExecArray | null
  while ((match = tokenRe.exec(prompt))) {
    const tokenUrl = match[1].trim()
    if (!tokenUrl || known.has(tokenUrl)) {
      continue
    }
    const found = findMedia(tokenUrl)
    if (!found) {
      continue
    }
    refs.push({
      url: found.url,
      type: found.type || undefined,
      name: found.name || undefined
    })
    known.add(found.url)
    // 旧 token 换成素材现在的地址，否则编译时按 token 找不到素材、又会被判失效
    if (found.url !== tokenUrl) {
      out = out.split(`@[ref:${tokenUrl}]`).join(`@[ref:${found.url}]`)
    }
  }
  return out
}

function yieldToPaint() {
  return new Promise((resolve) => setTimeout(resolve, 120))
}

async function generate(nodeId: string) {
  const node = findNode(nodeId)
  if (!node) {
    return
  }
  const capability = capabilityOf(node.data.type)
  if (!capability) {
    return
  }
  const pool = modelsFor(node.data.type)
  // 节点没单独指定模型时，必须用「设置里的默认模型」；没有默认模型就提示去设置，
  // 不回退到列表第一个——列表第一个可能是别家渠道的模型，生成会莫名换模型。
  const model = pool.find((item) => item.modelKey === node.data.modelKey)
    ?? pool.find((item) => item.isDefault)
  if (!model) {
    ElMessage.warning('先在「设置 → 默认模型」里给这个能力指定默认模型，或在该节点上选一个模型')
    return
  }
  if (!model) {
    ElMessage.warning('先在设置里添加可用模型渠道')
    return
  }
  // 参考素材编译失败（引用指向已删除/已移除的素材）要挡住生成，别把错误引用发出去
  let context: ReturnType<typeof collectContext>
  try {
    // 先删掉没有地址的引用（不是素材），再从节点/连线提取这次要提交的资产
    dropReferencesWithoutUrl(node)
    context = collectContext(nodeId)
  } catch (e) {
    ElMessage.warning(apiErrorMessage(e) || '参考素材有问题，先调整后再生成')
    return
  }
  if (!context.prompt) {
    ElMessage.warning('先填写提示词')
    node.data.promptOpen = true
    return
  }
  node.data.modelKey = model.modelKey
  node.data.status = 'RUNNING'
  node.data.progress = 6
  node.data.genStage = 'assets'
  node.data.error = ''
  node.data.jobId = null
  // 提交生成后收起提示词编辑框与提示词条：接下来是进度和产物，
  // 编辑框压在上面既挡结果也容易误改。要改内容点一下节点即可重新打开。
  closePrompt()
  promptBarMuted.value = true
  touch()
  // 提取资产：上游连线上的图片/视频、技能与配置节点，已在上面的 collectContext 里读齐
  await yieldToPaint()
  node.data.genStage = 'fields'
  touch()
  // 核对字段：模型、画幅、时长、参考素材已在 buildParams 里对齐，接下来提交
  await yieldToPaint()
  node.data.genStage = 'submit'
  touch()
  try {
    const job = await jobApi.create({
      capability,
      channelId: model.channelId,
      modelKey: model.modelKey,
      prompt: context.prompt,
      params: context.params,
      projectId: projectId.value,
      canvasId: canvasId.value,
      nodeKey: node.id,
      skillId: context.skillId
    })
    node.data.jobId = job.id
    node.data.genStage = 'waiting'
    touch()
    upsertJob(job)
    pollJob(job.id, node.id)
  } catch (e) {
    node.data.status = 'ERROR'
    node.data.genStage = ''
    node.data.error = apiErrorMessage(e)
    ElMessage.error(node.data.error)
  }
}

function pollJob(jobId: number, nodeId: string) {
  const started = Date.now()
  const tick = async () => {
    const node = findNode(nodeId)
    // 节点没了、或者 jobId 已经换过（取消后清空 / 重新发起），这一轮就作废
    if (!node || Number(node.data.jobId ?? 0) !== jobId) {
      pollTimers.delete(nodeId)
      return
    }
    try {
      const job = await jobApi.get(jobId)
      // 同一个防撞号校验：查回来的不是本机这张画布的任务就停，别拿它覆盖节点
      if (
        (job.canvasId != null && Number(job.canvasId) !== Number(canvasId.value)) ||
        (job.nodeKey && job.nodeKey !== nodeId)
      ) {
        pollTimers.delete(nodeId)
        return
      }
      upsertJob(job)
      if (job.status === 'SUCCEEDED') {
        applyResult(node, job)
        pollTimers.delete(nodeId)
        return
      }
      if (job.status === 'CANCELED') {
        // 取消是用户主动行为，节点回到可再次生成的状态，不画成红色错误
        node.data.status = 'IDLE'
        node.data.progress = 0
        node.data.jobId = null
        node.data.genStage = ''
        node.data.error = ''
        pollTimers.delete(nodeId)
        commit()
        return
      }
      if (job.status === 'FAILED') {
        node.data.status = 'ERROR'
        node.data.genStage = ''
        node.data.error = job.errorMessage || '生成失败'
        ElMessage.error(node.data.error)
        pollTimers.delete(nodeId)
        commit()
        return
      }
      node.data.progress = job.progress ?? node.data.progress
    } catch (e) {
      node.data.status = 'ERROR'
      node.data.genStage = ''
      node.data.error = apiErrorMessage(e)
      pollTimers.delete(nodeId)
      return
    }
    if (Date.now() - started < 20 * 60 * 1000) {
      pollTimers.set(nodeId, setTimeout(tick, 1800))
    }
  }
  pollTimers.set(nodeId, setTimeout(tick, 1200))
}

function applyResult(node: any, job: JobView) {
  // 只有分镜文本板吃分镜结果；分镜组现在是视频卡，不回填镜头表
  const storyboardNode =
    String(node.data.studioRole ?? '') === 'storyboard' && node.data.type === 'TEXT'
  node.data.status = 'DONE'
  node.data.progress = 100
  node.data.genStage = ''
  // 成功了一定要把上一次的报错清掉：否则检查器里还挂着旧错误，看起来像这次也失败了
  node.data.error = ''
  // 分镜文本节点显示提示词，不把模型返回的 JSON 塞进卡片
  if (!storyboardNode) {
    node.data.text = job.resultText ?? node.data.text
  }
  if (job.resultAssetUrl) {
    // 复制来的副本：第一次生成成功后，旧产物（连同版本历史）全部清掉，
    // 节点上只保留这次新生成的视频/图片/音频。
    if (node.data.duplicated) {
      node.data.versions = []
      node.data.versionIndex = 0
      node.data.assetId = null
      node.data.mediaSize = ''
      node.data.duplicated = false
    }
    recordVersion(node.data, job.resultAssetUrl, job.resultAssetId ?? node.data.assetId ?? null)
    fitNodeToMedia(node.id)
  }
  // 拆场结果节点：模型回的是资产清单 JSON，按 assets[] 自动摆一批资产卡
  if (node.data.studioRole === 'assets' && job.resultText) {
    applyStudioAssets(node.id, job.resultText)
  }
  // 分镜结果按当前档位拆成多个文本节点；旧的 SCRIPT 节点仍走原来的单节点逻辑
  if (storyboardNode && job.resultText) {
    applyStoryboardGroups(node, parseStoryboard(job.resultText))
  } else if (node.data.type === 'SCRIPT' && job.resultText) {
    const parsed = parseStoryboard(job.resultText)
    if (parsed.shots.length) {
      node.data.shots = parsed.shots
      node.data.title = node.data.title || '分镜脚本'
    }
    if (parsed.sceneId) {
      node.data.sceneId = parsed.sceneId
    }
    if (parsed.sceneName) {
      node.data.sceneName = parsed.sceneName
    }
    if (parsed.layout) {
      node.data.layout = parsed.layout
    }
    if (parsed.render) {
      node.data.render = parsed.render
    }
    if (parsed.notes) {
      node.data.notes = parsed.notes
    }
    // 分镜带出了导演台脚本/空间骨架：自动建一个已摆好的导演台节点，人只需微调
    if (parsed.stage3d) {
      node.data.stage3d = parsed.stage3d
      ensureStage3DNode(node.id, parsed.stage3d, parsed.sceneName)
    }
  }
  if (!storyboardNode) {
    ElMessage.success('生成完成')
  }
  commit()
  loadJobs()
}

function ensureWhiteModelPlanNode(root: any, plans: WhiteModelPlan[], groups: StoryboardGroup[]) {
  // 白膜改在导演台里做：不再建白膜节点，旧的清掉
  const existing = edges.value
    .filter((edge) => edge.source === root.id)
    .map((edge) => findNode(edge.target))
    .filter((item) => item?.data?.studioRole === 'whitemodel')
  if (existing.length) {
    dropNodes(new Set(existing.map((item) => item!.id)))
  }
  root.data.whiteModels = plans
}

/** 重生成白膜脚本：把当前组的镜头与执行单发给文本模型，重出 tracks 并写回分镜节点。 */
const whiteModelRegenerating = ref(false)
const whiteModelDialogOpen = ref(false)
const whiteModelPromptDraft = ref('')
const whiteModelTracksDraft = ref('')
const whiteModelResult = ref('')
const whiteModelError = ref('')
const whiteModelModelKey = ref('')
const whiteModelTarget = ref<{ rootId: string; groupNo: number } | null>(null)

/** 组装白膜脚本请求：当前导演台对应组的镜头与机位、原执行单。 */
function buildWhiteModelMessage(): { message: string; rootId: string; groupNo: number } | null {
  const stageNode = stage3dNodeId.value ? findNode(stage3dNodeId.value) : null
  const scriptId = (stageNode?.data?.scriptNodeId as string | undefined) ?? null
  const root = scriptId ? findNode(scriptId) : null
  if (!root) {
    notify('找不到分镜节点', 'error')
    return null
  }
  const stageId = String(stageNode?.data?.stageId ?? '')
  const boardKey = String(root.data?.boardKey ?? '')
  const groups = nodes.value.filter(
    (item) =>
      item.data?.studioRole === 'storyboard' &&
      String(item.data?.boardKey ?? '') === boardKey &&
      item.data?.shots?.length &&
      (!stageId || String(item.data?.stageId ?? '') === stageId)
  )
  if (!groups.length) {
    notify('当前导演台没有对应分镜组', 'info')
    return null
  }
  const plans = (root.data?.whiteModels as WhiteModelPlan[] | undefined) ?? []
  const group = groups[0]
  const groupNo = Number(group.data?.storyboardNo ?? 1)
  const plan = plans.find((item) => item.storyboard === groupNo)
  const message = [
    '按下面的分镜组重新生成白膜录制轨迹，只输出 JSON，不要解释。',
    '输出格式：{"tracks":[{"no":镜号,"holdMs":毫秒,"from":{"position":[x,y,z],"target":[x,y,z],"fov":角度},"to":{"position":[x,y,z],"target":[x,y,z],"fov":角度},"people":[{"name":"角色名","fromPosition":[x,y,z],"toPosition":[x,y,z],"pose":"stand"}]}]}',
    '要求：只给需要预演的镜号；机位必须照抄下面每镜给出的 from/to，不要改；只补人物的 fromPosition/toPosition 与 pose；坐标单位米，人物原点在脚底。',
    '硬性要求：除剧本明确站定不动的角色外，toPosition 必须与 fromPosition 不同，位移方向与距离照剧本（走几步、退到哪、扑向哪）；不要给所有人相同坐标。',
    `分镜组：${String(group.data?.title ?? '')}`,
    ...(plan?.prompt ? [`原白膜执行单：${plan.prompt}`] : []),
    '镜头表（镜号 | 时长 | 景别 | 机位 from → to | 画面/动作）：',
    ...((group.data?.shots ?? []) as ShotRow[]).map((shot) => {
      const renderShot = (group.data?.render as RenderScript | undefined)?.shots?.find(
        (item) => Number(item.no) === Number(shot.no)
      )
      const camera = renderShot
        ? `from ${JSON.stringify(renderShot.from)} → to ${JSON.stringify(renderShot.to)}`
        : '无'
      return `${shot.label ?? shot.no} | ${shot.duration}s | ${shot.shotSize} | ${camera} | ${
        shot.videoPrompt || shot.description || ''
      }`
    })
  ].join('\n')
  return { message, rootId: root.id, groupNo }
}

function openWhiteModelDialog() {
  const built = buildWhiteModelMessage()
  if (!built) {
    return
  }
  whiteModelTarget.value = { rootId: built.rootId, groupNo: built.groupNo }
  whiteModelPromptDraft.value = built.message
  whiteModelResult.value = ''
  whiteModelError.value = ''
  const root = findNode(built.rootId)
  const plans = (root?.data?.whiteModels as WhiteModelPlan[] | undefined) ?? []
  const plan = plans.find((item) => item.storyboard === built.groupNo)
  whiteModelTracksDraft.value = plan?.tracks?.length
    ? JSON.stringify({ tracks: plan.tracks }, null, 2)
    : ''
  whiteModelDialogOpen.value = true
}

async function runWhiteModelGeneration() {
  const target = whiteModelTarget.value
  if (!target || !whiteModelPromptDraft.value.trim() || whiteModelRegenerating.value) {
    return
  }
  whiteModelRegenerating.value = true
  whiteModelResult.value = ''
  whiteModelError.value = ''
  try {
    const res = await agentApi.complete({
      system: '你是分镜白膜轨迹生成器，只输出合法 JSON：{"tracks":[...]}，不要 markdown、不要解释。',
      message: whiteModelPromptDraft.value,
      modelKey: whiteModelModelKey.value || undefined
    })
    whiteModelResult.value = String(res.reply ?? '')
    const text = whiteModelResult.value
    const start = text.indexOf('{')
    const end = text.lastIndexOf('}')
    if (start < 0 || end <= start) {
      throw new Error('模型没返回可解析的 JSON')
    }
    const parsed = JSON.parse(text.slice(start, end + 1)) as { tracks?: unknown }
    const tracks = toWhiteModelTracks(parsed.tracks)
    if (!tracks?.length) {
      throw new Error('tracks 为空或格式不对')
    }
    whiteModelTracksDraft.value = JSON.stringify({ tracks }, null, 2)
    const root = findNode(target.rootId)
    if (!root) {
      throw new Error('分镜节点已不存在')
    }
    const plans = (root.data?.whiteModels as WhiteModelPlan[] | undefined) ?? []
    root.data.whiteModels = plans.some((item) => item.storyboard === target.groupNo)
      ? plans.map((item) => (item.storyboard === target.groupNo ? { ...item, tracks } : item))
      : [...plans, { storyboard: target.groupNo, shots: tracks.map((item) => item.no), tracks }]
    commit()
    ElMessage.success(`白膜脚本已写回：${tracks.length} 镜`)
  } catch (e) {
    whiteModelError.value = apiErrorMessage(e) || (e as Error)?.message || '生成失败'
  } finally {
    whiteModelRegenerating.value = false
  }
}

/** 手改 tracks 后直接保存写回，不调用模型。 */
function saveWhiteModelTracks() {
  const target = whiteModelTarget.value
  if (!target) {
    return
  }
  try {
    const text = whiteModelTracksDraft.value.trim()
    const start = text.indexOf('{')
    const end = text.lastIndexOf('}')
    const parsed = JSON.parse(start >= 0 && end > start ? text.slice(start, end + 1) : text) as {
      tracks?: unknown
    }
    const tracks = toWhiteModelTracks(parsed.tracks ?? parsed)
    if (!tracks?.length) {
      throw new Error('tracks 为空或格式不对')
    }
    const root = findNode(target.rootId)
    if (!root) {
      throw new Error('分镜节点已不存在')
    }
    const plans = (root.data?.whiteModels as WhiteModelPlan[] | undefined) ?? []
    root.data.whiteModels = plans.some((item) => item.storyboard === target.groupNo)
      ? plans.map((item) => (item.storyboard === target.groupNo ? { ...item, tracks } : item))
      : [...plans, { storyboard: target.groupNo, shots: tracks.map((item) => item.no), tracks }]
    commit()
    whiteModelError.value = ''
    ElMessage.success(`轨迹已保存：${tracks.length} 镜`)
  } catch (e) {
    whiteModelError.value = (e as Error)?.message || '轨迹格式不对'
  }
}

/** 从现有分镜数据重建站位图：不调用模型、不重跑分镜。 */
function rebuildStageRefs() {
  const stageNode = stage3dNodeId.value ? findNode(stage3dNodeId.value) : null
  const rootId = (stageNode?.data?.scriptNodeId as string | undefined) ?? null
  const root = rootId ? findNode(rootId) : null
  if (!root) {
    notify('找不到分镜节点', 'error')
    return
  }
  const boardKey = String(root.data?.boardKey ?? '')
  const groups: StoryboardGroup[] = nodes.value
    .filter(
      (item) =>
        item.data?.studioRole === 'storyboard' &&
        String(item.data?.boardKey ?? '') === boardKey &&
        item.data?.shots?.length
    )
    .sort((a, b) => Number(a.data?.shotGroup ?? 0) - Number(b.data?.shotGroup ?? 0))
    .map((item) => ({
      no: Number(item.data?.storyboardNo ?? item.data?.shotGroup ?? 1),
      stageId: String(item.data?.stageId ?? ''),
      duration: Number(item.data?.storyboardDuration ?? 0),
      shots: (item.data?.shots ?? []) as ShotRow[],
      from: item.data?.storyboardFrom,
      to: item.data?.storyboardTo,
      render: (item.data?.render ?? null) as RenderScript | null,
      stage3d: null
    }))
  const stages = nodes.value
    .filter((item) => item.data?.type === 'STAGE3D' && item.data?.scriptNodeId === root.id)
    .map((item) => ({
      id: String(item.data?.stageId ?? ''),
      name: String(item.data?.stageName ?? ''),
      data: item.data?.stage3d as Stage3DData
    }))
  if (!groups.length || !stages.length) {
    notify('没有可重建的数据：先确认分镜与导演台节点在画布上', 'info')
    return
  }
  // 先删掉旧的站位图节点（含串场的），再按当前规则重建
  const old = nodes.value.filter((item) => item.data?.studioRole === 'stageref')
  if (old.length) {
    dropNodes(new Set(old.map((item) => item.id)))
  }
  ensureStateImageNodes(root, stages, groups)
  commit()
  ElMessage.success(`站位图已重建：${nodes.value.filter((item) => item.data?.studioRole === 'stageref').length} 张`)
}

/** 当前导演台对应分镜组的白膜提示词（执行单），给导演台内展示。 */
const stageWhiteModelPrompt = computed(() => {
  const node = stage3dNodeId.value ? findNode(stage3dNodeId.value) : null
  const scriptId = (node?.data?.scriptNodeId as string | undefined) ?? null
  const root = scriptId ? findNode(scriptId) : null
  if (!root) {
    return ''
  }
  const stageId = String(node?.data?.stageId ?? '')
  const boardKey = String(root.data?.boardKey ?? '')
  const groups = nodes.value.filter(
    (item) =>
      item.data?.studioRole === 'storyboard' &&
      String(item.data?.boardKey ?? '') === boardKey &&
      (!stageId || String(item.data?.stageId ?? '') === stageId)
  )
  const plans = (root.data?.whiteModels as WhiteModelPlan[] | undefined) ?? []
  return plans
    .filter((plan) => !stageId || groups.some((group) => Number(group.data?.storyboardNo) === plan.storyboard))
    .map((plan) => String(plan.prompt ?? '').trim())
    .filter(Boolean)
    .join('\n\n')
})
/**
 * 分镜板布局按画布图排：总分镜节点在左，白膜计划、各分镜组、导演台在右列自上而下展开，
 * 站位图与派生视频继续放在更右（各自的排版逻辑负责）。
 */
function layoutStoryboardBoards() {
  const boards = nodes.value.filter((node) => node.data?.studioRole === 'storyboard')
  const byKey = new Map<string, any[]>()
  for (const board of boards) {
    const key = String(board.data?.boardKey ?? board.id)
    const list = byKey.get(key) ?? []
    list.push(board)
    byKey.set(key, list)
  }
  const script = studioNode('script')
  const boardW = specOf('VIDEO').size.width
  const boardH = specOf('VIDEO').size.height
  const whiteH = specOf('IMAGE').size.height
  const stageH = specOf('STAGE3D').size.height
  const baseX = script ? Math.round(script.position.x) + 1600 : 1800
  let y = script ? Math.round(script.position.y) : 200
  for (const list of byKey.values()) {
    const groups = [...list].sort((a, b) => Number(a.data?.shotGroup ?? 0) - Number(b.data?.shotGroup ?? 0))
    const root = groups[0]
    root.position = { x: baseX, y }
    // 右列顺序固定：白膜计划 → 各分镜组（视频卡）→ 导演台（与画布图一致）
    const colX = baseX + boardW + 120
    const children = edges.value
      .filter((edge) => edge.source === root.id)
      .map((edge) => findNode(edge.target))
      .filter((item): item is NonNullable<typeof item> => !!item)
    let childY = y
    const white = children.find((item) => item.data?.studioRole === 'whitemodel')
    if (white) {
      white.position = { x: colX, y: childY }
      childY += whiteH + 48
    }
    for (const group of groups.filter((item) => item.id !== root.id)) {
      group.position = { x: colX, y: childY }
      childY += boardH + 64
    }
    for (const stage of children.filter((item) => item.data?.type === 'STAGE3D')) {
      stage.position = { x: colX, y: childY }
      childY += Math.max(stageH, boardH) + 48
    }
    y = childY + 48
  }
}

/**
 * 站位参考图：每个走位状态建一个 IMAGE 节点（prompt 用模型给的 imagePrompt），
 * 连场景图当参考、连到引用该状态的分镜组；导演台只负责摆位。
 */
function ensureStateImageNodes(
  root: any,
  stages: Array<{ id: string; name?: string; data: Stage3DData }>,
  groups: StoryboardGroup[]
) {
  const scene = directUpstreamNodes(root.id).find(
    (item) => item.data?.type === 'IMAGE' && item.data?.url
  )
  const boardKey = String(root.data?.boardKey ?? '')
  const groupNodes = nodes.value.filter(
    (item) => item.data?.studioRole === 'storyboard' && String(item.data?.boardKey ?? '') === boardKey
  )
  const stageNodes = nodes.value.filter(
    (item) => item.data?.type === 'STAGE3D' && item.data?.scriptNodeId === root.id
  )
  const charNodes = nodes.value.filter(
    (item) =>
      item.data?.type === 'IMAGE' &&
      item.data?.url &&
      String(item.data?.studioRole ?? '') === 'char'
  )
  const refs: Array<Record<string, unknown>> = []
  let seq = 0
  for (const group of groups) {
    const groupNode = groupNodes.find(
      (item) => Number(item.data?.storyboardNo ?? item.data?.shotGroup ?? 0) === group.no
    )
    const stageNode = stageNodes.find((item) => String(item.data?.stageId ?? '') === group.stageId)
    // 站位图直接取本组全景/远景镜头，最多两张
    const panShots = (group.shots ?? [])
      .filter((shot) => /全景|远景/.test(String(shot.shotSize ?? '')))
      .slice(0, 2)
    for (const shot of panShots) {
      // 两块分镜板的 stageId/组号可能相同，必须带上分镜板 id，否则站位图会串场
      const key = `ref:${root.id}:${group.stageId ?? ''}:${group.no}:${shot.no}`
      const prompt = String(shot.videoPrompt || shot.description || '').trim()
      if (!prompt) {
        continue
      }
      let imageNode = nodes.value.find((item) => item.data?.stateRefKey === key)
      if (!imageNode) {
        const anchor = stageNode ?? root
        const origin = absPos(anchor)
        const size = nodeSize(anchor)
        const img = specOf('IMAGE').size
        const id = addNode(
          'IMAGE',
          {
            title: `站位 ${group.no}-${shot.no}`,
            prompt,
            promptOpen: false,
            studioRole: 'stageref',
            stateRefKey: key,
            stageId: group.stageId,
            groupNo: group.no,
            shotNo: shot.no
          },
          {
            x: origin.x + size.width + 120 + img.width / 2,
            y: origin.y + seq * (img.height + 48) + img.height / 2
          }
        )
        imageNode = findNode(id)
        if (imageNode && scene) {
          edges.value.push({ id: edgeId(), source: scene.id, target: imageNode.id, ...EDGE_STYLE })
        }
        if (imageNode) {
          for (const char of charNodes) {
            const name = String(char.data?.title ?? '').replace(/^[^·]*·\s*/, '').trim()
            if (name && prompt.includes(name)) {
              edges.value.push({ id: edgeId(), source: char.id, target: imageNode.id, ...EDGE_STYLE })
            }
          }
        }
      }
      seq += 1
      if (imageNode) {
        refs.push({
          stageId: group.stageId,
          groupNo: group.no,
          shotNo: shot.no,
          nodeId: imageNode.id
        })
        if (
          groupNode &&
          !edges.value.some((edge) => edge.source === imageNode!.id && edge.target === groupNode.id)
        ) {
          edges.value.push({ id: edgeId(), source: imageNode.id, target: groupNode.id, ...EDGE_STYLE })
        }
      }
    }
  }
  root.data.stateRefs = refs
}

/** @ 引用全部删掉时，断开这张图到当前节点的连线。 */
function releaseReferenceEdge(name: string) {
  const node = promptNode.value
  if (!node) {
    return
  }
  const target = String(name)
  const edge = edges.value.find((item) => {
    if (item.target !== node.id) {
      return false
    }
    const source = findNode(item.source)
    const title = String(source?.data?.title ?? '').replace(/^[^·]*·\s*/, '').trim()
    return source?.data?.type === 'IMAGE' && title === target
  })
  if (edge) {
    edges.value = edges.value.filter((item) => item !== edge)
    commit()
  }
}

/** 清掉旧契约给单个分镜组自动建的导演台/白膜（升级到整场一个后，组下游不该再挂这些）。 */
function dropLegacyGroupNodes(board: any) {
  const drop = new Set<string>()
  for (const edge of edges.value.filter((item) => item.source === board.id)) {
    const target = findNode(edge.target)
    if (!target) {
      continue
    }
    if (target.data?.type === 'STAGE3D' && String(target.data?.scriptNodeId ?? '') === board.id) {
      drop.add(target.id)
    } else if (
      target.data?.studioRole === 'whitemodel' &&
      String(target.data?.title ?? '').startsWith('白膜 · ')
    ) {
      drop.add(target.id)
    }
  }
  if (drop.size) {
    dropNodes(drop)
  }
}

/**
 * 一场分镜生成完：整场导演台与白膜计划提到顶层（与分镜组同级），
 * 分镜组只带自己的镜头表、入出点（stateId + cameraId）与白膜脚本。
 */
function applyStoryboardGroups(node: any, parsed: StoryboardOutput) {
  if (!parsed.shots.length) {
    node.data.text = ''
    notify('分镜结果里没解析到镜头表：打开节点可看模型全文', 'error')
    return
  }
  // 分镜分组只认模型输出的 storyboards[]。旧扁平契约没有分镜层级，不再由前端按秒数猜组：
  // 整场作为一个分镜组；要让一场多分镜，模型必须按契约输出 storyboards[]。
  const groups: StoryboardGroup[] = parsed.groups.length
    ? parsed.groups
    : [{
        no: 1,
        duration: parsed.shots.reduce((sum, shot) => sum + Math.max(1, Number(shot.duration) || 5), 0),
        shots: parsed.shots,
        stage3d: parsed.stage3d,
        render: parsed.render
      }]
  const boardKey = String(node.data.boardKey ?? '')
  const siblings = nodes.value
    .filter(
      (item) =>
        item.data?.studioRole === 'storyboard' &&
        String(item.data?.boardKey ?? '') === boardKey &&
        item.id !== node.id &&
        item.data?.storyboardContainer !== true
    )
    .sort((a, b) => Number(a.data?.shotGroup ?? 0) - Number(b.data?.shotGroup ?? 0))
  // 总分镜节点只做这一集的总汇：组节点（视频卡）全部从它展开，由它派生
  const targets = siblings
  const sceneName = parsed.sceneName || String(node.data.sceneName ?? '')
  node.data.storyboardContainer = true
  node.data.shotGroup = -1
  node.data.shots = []
  node.data.render = null
  // 总汇节点显示整集分镜提示词（各组镜头按顺序拼成一段），不再留空
  // 总汇只把各组模型给的提示词按顺序连起来，不改写任何字
  node.data.prompt = groups
    .map((group) => String(group.videoPrompt ?? '').trim())
    .filter(Boolean)
    .join('\n\n')
  node.data.text = ''
  node.data.sceneName = sceneName
  // 总分镜节点 = node：导演台、白膜计划与所有分镜组都从它展开
  node.data.storyboards = groups.map((group) => ({
    no: group.no,
    name: group.name,
    duration: group.duration,
    from: group.from,
    to: group.to
  }))
  node.data.whiteModels = parsed.whiteModels
  node.data.storyboardContract = parsed.contract
  groups.forEach((group, index) => {
    const shots = group.shots
    const baseTitle = String(node.data.title ?? '分镜').replace(/^分镜( \d+)? · /, '')
    const title = groups.length > 1 ? `分镜 ${group.no} · ${baseTitle}` : String(node.data.title ?? '分镜')
    let target = targets[index]
    if (!target) {
      const videoSize = specOf('VIDEO').size
      const x = Math.round(node.position.x) + index * (videoSize.width + 48)
      const y = Math.round(node.position.y)
      const id = addNode(
        // 分镜组就是这一组的视频卡（与画布图一致）：镜头表与提示词挂在 data 上
        'VIDEO',
        {
          studioRole: 'storyboard',
          boardKey,
          chunkIndex: node.data.chunkIndex,
          sceneIndex: node.data.sceneIndex,
          sceneNo: node.data.sceneNo,
          sceneId: node.data.sceneId,
          sceneName,
          shotGroup: index,
          title,
          prompt: '',
          promptOpen: false,
          text: '',
          storyboardRequest: node.data.storyboardRequest
        },
        { x: x + videoSize.width / 2, y: y + videoSize.height / 2 }
      )
      target = findNode(id) ?? undefined
    }
    if (!target) {
      return
    }
    if (!target.data.url) {
      target.data.status = 'IDLE'
      target.data.progress = 0
    }
    target.data.genStage = ''
    target.data.error = ''
    target.data.shotGroup = index
    target.data.storyboardNo = group.no
    target.data.storyboardDuration = group.duration
    target.data.storyboardFrom = group.from
    target.data.storyboardTo = group.to
    target.data.stageId = group.stageId ?? stages[0]?.id ?? ''
    target.data.shots = shots
    target.data.title = title
    // 提示词由模型整段输出，前端原样落上去，不再自己拼镜头行/保持一致/禁止项
    target.data.prompt = group.videoPrompt ?? ''
    target.data.text = ''
    target.data.sceneName = sceneName
    target.data.render = group.render
    // 组视频卡按本组时长生成
    target.data.duration = String(Math.max(1, Math.round(group.duration)))
    if (parsed.notes) {
      target.data.notes = parsed.notes
    }
    // 首帧按组回填：重做先清空，旧结构给每组建的白膜/导演台也一并清掉
    target.data.whiteModel = undefined
    dropLegacyGroupNodes(target)
    // 画布上从总分镜节点拉一条展开线；生成上下文会跳过它（见 upstreamNodes）
    if (!edges.value.some((edge) => edge.source === node.id && edge.target === target.id)) {
      edges.value.push({ id: edgeId(), source: node.id, target: target.id, ...EDGE_STYLE })
    }
    // 组卡生成时要有场景图参考：把总分镜节点上的图片入边复制一份到组
    for (const edge of edges.value.filter((item) => item.target === node.id)) {
      const upstream = findNode(edge.source)
      if (!upstream || upstream.data?.type !== 'IMAGE') {
        continue
      }
      if (!edges.value.some((item) => item.source === edge.source && item.target === target!.id)) {
        edges.value.push({
          id: edgeId(),
          source: edge.source,
          target: target.id,
          ...EDGE_STYLE
        })
      }
    }
  })
  // 导演台：一场可以多台（换空间/站位断点），都挂在总分镜节点上
  const stages = parsed.stage3ds.length
    ? parsed.stage3ds
    : parsed.stage3d
      ? [{ id: '', data: parsed.stage3d }]
      : []
  for (const stage of stages) {
    ensureStage3DNode(node.id, stage.data, sceneName, stage.id, stage.name)
  }
  ensureStateImageNodes(node, stages, groups)
  node.data.stage3d = stages[0]?.data ?? null
  node.data.stage3ds = stages.map((stage) => ({ id: stage.id, name: stage.name }))
  ensureWhiteModelPlanNode(node, parsed.whiteModels, groups)
  // 重做后组数变少：多出来的旧分镜连它的下游一起删掉
  targets.slice(groups.length).forEach((old) => {
    const downstream = edges.value
      .filter((edge) => edge.source === old.id)
      .map((edge) => edge.target)
    dropNodes(new Set([old.id, ...downstream]))
  })
  layoutStoryboardBoards()
  ElMessage.success(`分镜完成：${groups.length} 个分镜组`)
}

/**
 * 一次分镜解析的全部产出：整场导演台 + 分镜组 + 白膜计划 + 场次与空间骨架。
 * v3：导演台与白膜计划提到顶层（与分镜组同级）；v2：组内自带 stage3d/render；旧版：只有 shots。
 */
interface StoryboardAnchorRef {
  stateId: string
  cameraId: string
}

interface StoryboardGroup {
  no: number
  name?: string
  /** 本组用哪个导演台（stage3ds[].id） */
  stageId?: string
  /** 本组【保持一致】文字（模型写：身份/服装/道具/空间方向 + 本段结束状态） */
  consistency?: string
  /** 本组最终视频提示词全文（模型输出，前端原样使用，不再拼接） */
  videoPrompt?: string
  duration: number
  shots: ShotRow[]
  /** v3：本组入点 / 出点（stateId + cameraId），连续剪辑时 A.to 与 B.from 同 stateId */
  from?: StoryboardAnchorRef
  to?: StoryboardAnchorRef
  stage3d: Stage3DData | null
  render: RenderScript | null
}

/** v3 白膜计划：只列需要预演的段，标明组号与镜号；空数组表示整场不录。 */
interface WhiteModelPlan {
  storyboard: number
  shots: number[]
  purpose?: string
  /** 白膜预演提示词（模型输出，前端原样展示/使用） */
  prompt?: string
  /** 结构化录制轨迹：人物起止位置 + 机位，录制时插值 */
  tracks?: Array<{
    no: number
    holdMs: number
    from: { position: [number, number, number]; target: [number, number, number]; fov: number }
    to: { position: [number, number, number]; target: [number, number, number]; fov: number }
    people?: Array<{
      name: string
      fromPosition: [number, number, number]
      toPosition: [number, number, number]
      pose?: string
    }>
  }>
}

interface StoryboardOutput {
  groups: StoryboardGroup[]
  shots: ShotRow[]
  /** 整场导演台（兼容旧字段：取 stage3ds[0]） */
  stage3d: Stage3DData | null
  /** 本场导演台列表：一场可以多个，按空间与站位断点分台 */
  stage3ds: Array<{ id: string; name?: string; data: Stage3DData }>
  render: RenderScript | null
  whiteModels: WhiteModelPlan[]
  layout: Record<string, unknown> | null
  notes: string
  sceneId?: string
  sceneName?: string
  /** 契约来源：v3 才把 `whiteModels: []` 当「整场不录」；v2/旧契约没有计划概念，照旧录全部 */
  contract: 'v3' | 'v2'
}

/**
 * 从模型输出里抠出分镜：优先读 v3 的整对象契约（顶层 stage3d/storyboards/whiteModels，兼容 v2 的
 * 组内 stage3d/render），兜底读旧版的裸数组。容忍 ``` 包裹、字段别名与多余说明。
 *
 * <p>契约见 docs/storyboard-pipeline-plan.md 与 storyboard-exec.md §26：一次输出就能带出整场导演台、
 * 分组入出点与白膜计划，前端据此自动建导演台、出站位图、录白膜、批量派生视频节点。
 */
function parseStoryboard(text: string): StoryboardOutput {
  const empty: StoryboardOutput = { groups: [], shots: [], stage3d: null, stage3ds: [], render: null, whiteModels: [], layout: null, notes: '', contract: 'v2' }
  // 优先只解析 ```json 代码块里的内容：模型偶尔在 JSON 前后夹说明，直接把整段当 JSON 会解析失败
  const fenced = /```[a-zA-Z]*\s*([\s\S]*?)```/.exec(text)
  const body = fenced?.[1]?.trim() || text
  const objectText = sliceBetween(body, '{', '}')
  if (objectText) {
    try {
      const root = JSON.parse(objectText) as Record<string, unknown>
      if (root && typeof root === 'object' && (Array.isArray(root.storyboards) || Array.isArray(root.shots))) {
        return storyboardFromV2(root)
      }
    } catch {
      // 不是合法对象：继续按旧版数组兜底
    }
  }
  const arrayText = sliceBetween(body, '[', ']')
  if (!arrayText) {
    return empty
  }
  try {
    const rows = JSON.parse(arrayText) as Array<Record<string, unknown>>
    if (!Array.isArray(rows)) {
      return empty
    }
    return { ...empty, shots: rows.slice(0, MAX_SHOTS).map((row, index) => toShotRow(row, index)) }
  } catch {
    return empty
  }
}

/** 单场最多解析的镜头数：再多就得按场拆分（录制太长、画布节点太多）。 */
const MAX_SHOTS = 24

function sliceBetween(text: string, open: string, close: string): string | null {
  const start = text.indexOf(open)
  const end = text.lastIndexOf(close)
  return start >= 0 && end > start ? text.slice(start, end + 1) : null
}

function toShotRow(row: Record<string, unknown>, index: number): ShotRow {
  const stage = toRenderCamera(row.stage)
  const refs = Array.isArray(row.refs)
    ? (row.refs as unknown[]).map((item) => Number(item)).filter((item) => Number.isFinite(item))
    : undefined
  return {
    id: `shot-${Date.now().toString(36)}-${index}`,
    no: Number(row.shotNumber ?? row.no ?? index + 1),
    duration: Number(row.durationSeconds ?? row.duration ?? 5),
    shotSize: String(row.shotSize ?? row.size ?? ''),
    description: String(row.plotDescription ?? row.description ?? ''),
    dialogue: String(row.dialogue ?? row.audio ?? ''),
    camera: String(row.camera ?? row.cameraMove ?? row.motion ?? ''),
    cameraMove: String(row.cameraMove ?? row.camera ?? row.motion ?? ''),
    imagePrompt: String(row.imageGenerationPrompt ?? row.imagePrompt ?? row.plotDescription ?? row.description ?? ''),
    videoPrompt: String(row.videoMotionPrompt ?? row.videoPrompt ?? ''),
    frame: row.frame == null ? undefined : String(row.frame),
    action: row.action == null ? undefined : String(row.action),
    sound: row.sound == null ? undefined : String(row.sound),
    refs,
    stage: stage ?? undefined,
    stateId: row.stateId == null ? undefined : String(row.stateId),
    cameraId: row.cameraId == null ? undefined : String(row.cameraId)
  }
}

function toRenderCamera(value: unknown): RenderCamera | null {
  if (!value || typeof value !== 'object') {
    return null
  }
  const row = value as Record<string, unknown>
  const position = toVec3(row.position)
  const target = toVec3(row.target)
  if (!position || !target) {
    return null
  }
  return { position, target, fov: clampFov(Number(row.fov ?? 40)) }
}

function toVec3(value: unknown): [number, number, number] | null {
  if (!Array.isArray(value) || value.length < 3) {
    return null
  }
  const out = value.slice(0, 3).map((item) => Number(item))
  return out.every((item) => Number.isFinite(item)) ? (out as [number, number, number]) : null
}

function clampFov(value: number): number {
  return Number.isFinite(value) ? Math.min(120, Math.max(8, value)) : 40
}

function storyboardFromV2(root: Record<string, unknown>): StoryboardOutput {
  const scene = (root.scene ?? {}) as Record<string, unknown>
  const layout = (root.layout && typeof root.layout === 'object' ? root.layout : null) as Record<string, unknown> | null
  const base = {
    layout,
    notes: String(root.notes ?? ''),
    sceneId: scene.id == null ? '' : String(scene.id),
    sceneName: scene.name == null ? '' : String(scene.name)
  }
  // v3：导演台列表与白膜计划都在顶层，与分镜组同级
  const rawStages = Array.isArray(root.stage3ds)
    ? (root.stage3ds as unknown[])
    : root.stage3d
      ? [root.stage3d]
      : []
  const whiteModels = toWhiteModels(root.whiteModels)
  // storyboards[] 每个分镜一组：v3 组里只有 from/to + shots + render，导演台不再重复
  if (Array.isArray(root.storyboards)) {
    const groups: StoryboardGroup[] = (root.storyboards as Array<Record<string, unknown>>)
      .map((row, index) => {
        const groupNo = Number(row.no ?? index + 1)
        const shots = (Array.isArray(row.shots) ? row.shots : [])
          .slice(0, MAX_SHOTS)
          .map((shot, shotIndex) => {
            const rowShot = toShotRow(shot as Record<string, unknown>, shotIndex)
            rowShot.label = `${groupNo}-${rowShot.no}`
            return rowShot
          })
        const groupStage = toStage3D(row.stage3d, buildAnchors(layout))
        return {
          no: groupNo,
          name: row.name == null ? undefined : String(row.name),
          stageId: row.stageId == null ? undefined : String(row.stageId),
          consistency: row.consistency == null ? undefined : String(row.consistency),
          videoPrompt: row.videoPrompt == null ? undefined : String(row.videoPrompt),
          duration: Number(row.duration ?? shots.reduce((sum, shot) => sum + shot.duration, 0)),
          shots,
          from: toAnchorRef(row.from),
          to: toAnchorRef(row.to),
          stage3d:
            groupStage ??
            (rawStages.length ? null : layout ? layoutToStage3D(layout, shots) : null),
          render: toRenderScript(row.render, shots)
        }
      })
      .filter((group) => group.shots.length > 0)
    const stage3ds: StoryboardOutput['stage3ds'] = []
    rawStages.forEach((item, index) => {
      const stage = toStage3D(item, buildAnchors(layout))
      if (!stage) {
        return
      }
      const row = item as Record<string, unknown>
      const id = String(row.id ?? (rawStages.length > 1 ? `ST${index + 1}` : ''))
      const name = row.name == null ? undefined : String(row.name)
      stage3ds.push({ id, name, data: stage })
    })
    if (!stage3ds.length) {
      const merged = mergeGroupStages(groups)
      if (merged) {
        stage3ds.push({ id: '', data: merged })
      }
    }
    // 没有 stageId 的组归第一台（旧输出兼容）
    for (const group of groups) {
      if (!group.stageId && stage3ds.length) {
        group.stageId = stage3ds[0].id
      }
    }
    for (const stage of stage3ds) {
      augmentStage(
        stage.data,
        layout,
        groups.filter((group) => group.stageId === stage.id)
      )
    }
    const isV3 = stage3ds.length > 0 || groups.some((group) => group.from || group.to)
    return {
      ...base,
      groups,
      shots: groups.flatMap((group) => group.shots),
      stage3d: stage3ds[0]?.data ?? null,
      stage3ds,
      render: groups[0]?.render ?? null,
      whiteModels,
      contract: isV3 ? 'v3' : 'v2'
    }
  }
  // 旧契约：扁平 shots[] + 单个 stage3d/render
  const shots = (root.shots as Array<Record<string, unknown>>)
    .slice(0, MAX_SHOTS)
    .map((row, index) => toShotRow(row, index))
  return {
    ...base,
    groups: [],
    shots,
    stage3d: augmentStage(
      (rawStages[0] ? toStage3D(rawStages[0], buildAnchors(layout)) : null) ??
        (layout ? layoutToStage3D(layout, shots) : null),
      layout,
      []
    ),
    stage3ds: [],
    render: toRenderScript(root.render, shots),
    whiteModels,
    contract: rawStages.length ? 'v3' : 'v2'
  }
}

/**
 * v2 兼容：每个分镜组自带一份导演台，整场只留一个时把各组的机位并进来，
 * 否则从 B 组点工作流会看不到 B 组的机位。
 */
function mergeGroupStages(groups: StoryboardGroup[]): Stage3DData | null {
  const stages = groups.map((group) => group.stage3d).filter((item): item is Stage3DData => !!item)
  if (!stages.length) {
    return null
  }
  const base = stages[0]
  const shots = [...base.shots]
  const seen = new Set(shots.map((shot) => shot.id))
  for (const stage of stages.slice(1)) {
    for (const shot of stage.shots) {
      if (seen.has(shot.id)) {
        continue
      }
      seen.add(shot.id)
      shots.push(shot)
    }
  }
  return {
    objects: base.objects,
    shots,
    ...(base.states?.length ? { states: base.states } : {}),
    camera: base.camera
  }
}

/** 白膜结构化轨迹：机位与人物的起止位置，缺一个就丢这条。 */
function toWhiteModelTracks(value: unknown): WhiteModelPlan['tracks'] {
  if (!Array.isArray(value)) {
    return undefined
  }
  const out: NonNullable<WhiteModelPlan['tracks']> = []
  for (const raw of value as Array<Record<string, unknown>>) {
    const from = toRenderCamera(raw.from)
    const to = toRenderCamera(raw.to)
    // 模型常把镜号写成 "1-9"：取后段作为镜号
    const noText = String(raw.no ?? '').trim()
    const pair = /^(\d+)-(\d+)$/.exec(noText)
    const no = pair ? Number(pair[2]) : Number(noText)
    if (!from || !to || !Number.isFinite(no) || no <= 0) {
      continue
    }
    const people = (Array.isArray(raw.people) ? raw.people : [])
      .map((item) => {
        const row = item as Record<string, unknown>
        const fromPosition = toVec3(row.fromPosition)
        const toPosition = toVec3(row.toPosition)
        if (!fromPosition || !toPosition || row.name == null) {
          return null
        }
        return {
          name: String(row.name),
          fromPosition,
          toPosition,
          pose: row.pose == null ? undefined : String(row.pose)
        }
      })
      .filter((item): item is NonNullable<typeof item> => !!item)
    out.push({ no, holdMs: Number(raw.holdMs) || 1600, from, to, people })
  }
  return out.length ? out : undefined
}

/** v3 白膜计划：组号 + 镜号都必须是数字，缺一个就丢弃（宁可不录，不错录）。 */
function toWhiteModels(value: unknown): WhiteModelPlan[] {
  if (!Array.isArray(value)) {
    return []
  }
  return (value as Array<Record<string, unknown>>)
    .map((row) => ({
      // 模型偶尔写 "G1" 或 "1-6" 这种带组号的字符串：取数字，别整条丢掉
      storyboard: Number(
        String(row.storyboard ?? row.storyboardNo ?? row.group ?? row.no ?? '').replace(/[^0-9]/g, '')
      ),
      shots: (Array.isArray(row.shots) ? row.shots : [])
        .map((item) => {
          const text = String(item)
          const pair = /^(\d+)-(\d+)$/.exec(text)
          return pair ? Number(pair[2]) : Number(item)
        })
        .filter((item) => Number.isFinite(item) && item > 0),
      purpose: row.purpose == null ? undefined : String(row.purpose),
      prompt: row.prompt == null ? undefined : String(row.prompt),
      tracks: toWhiteModelTracks(row.tracks)
    }))
    .filter((item) => item.storyboard > 0 && item.shots.length > 0)
}

function toStage3D(value: unknown, extraAnchors: StageAnchor[] = []): Stage3DData | null {
  if (!value || typeof value !== 'object') {
    return null
  }
  const row = value as Record<string, unknown>
  if (!Array.isArray(row.objects) || !Array.isArray(row.shots)) {
    return null
  }
  const objects = row.objects as Stage3DData['objects']
  // 锚点表：layout.props + 场景体块的 id，用来把 states 里的语义方位转成坐标
  const anchors: StageAnchor[] = [
    ...extraAnchors,
    ...objects
      .map((item) => ({ id: String((item as { id?: unknown }).id ?? ''), position: item.position }))
      .filter((item) => item.id)
  ]
  const states = toStage3DStates(row.states, anchors)
  return {
    objects,
    shots: (row.shots as Array<Record<string, unknown>>).map((item, index) => {
      const position = toVec3(item.position)
      const target = toVec3(item.target)
      if (!position || !target) {
        return null
      }
      return {
        id: String(item.id ?? `s${index + 1}`),
        name: String(item.name ?? `镜头${index + 1}`),
        position,
        target,
        fov: clampFov(Number(item.fov ?? 40))
      }
    }).filter((item): item is Stage3DData['shots'][number] => !!item),
    ...(states ? { states } : {}),
    camera: toRenderCamera(row.camera) ?? { position: [0, 1.6, 5], target: [0, 1, 0], fov: 40 }
  }
}

/** 可当锚点的固定物：id + 世界坐标。 */
interface StageAnchor {
  id: string
  position: [number, number, number]
}

/** 模型常把 anchor 写成 props 里的 id：把 layout 与场景体块合成一张锚点表。 */
function buildAnchors(
  layout: Record<string, unknown> | null,
  objects: Stage3DData['objects'] = []
): StageAnchor[] {
  const out: StageAnchor[] = []
  const push = (id: unknown, position: unknown) => {
    const point = toVec3(position)
    if (id != null && String(id).trim() && point) {
      out.push({ id: String(id), position: point })
    }
  }
  for (const item of layout && Array.isArray(layout.props)
    ? (layout.props as Array<Record<string, unknown>>)
    : []) {
    push(item.id, item.position)
  }
  for (const item of layout && Array.isArray(layout.anchors)
    ? (layout.anchors as Array<Record<string, unknown>>)
    : []) {
    push(item.id, item.position)
  }
  for (const item of objects) {
    push((item as { id?: unknown }).id, item.position)
  }
  return out
}

/**
 * 导演台兜底：模型只把人物写在 states 里时，objects 会没有人，打开就是空场。
 * 这里补人物、并把机位收拢到每组入点/出点用到的那些。
 */
function augmentStage(
  stage: Stage3DData | null,
  layout: Record<string, unknown> | null,
  groups: StoryboardGroup[]
): Stage3DData | null {
  if (!stage) {
    return null
  }
  if (!stage.objects.some((item) => item.kind === 'person')) {
    const fromLayout = layout
      ? layoutToStage3D(layout, []).objects.filter((item) => item.kind === 'person')
      : []
    stage.objects.push(...fromLayout)
  }
  if (!stage.objects.some((item) => item.kind === 'person') && stage.states?.length) {
    const seen = new Set<string>()
    for (const state of stage.states) {
      for (const person of state.people) {
        if (seen.has(person.name)) {
          continue
        }
        seen.add(person.name)
        stage.objects.push({
          kind: 'person',
          name: person.name,
          position: person.position,
          rotation: person.rotation,
          pose: person.pose ?? 'stand',
          scale: [1, 1, 1],
          color: '#6a7080'
        })
      }
    }
  }
  // 机位只留每组入点/出点用到的：逐镜一机位会把导演台塞满 20 多台
  const used = new Set<string>()
  // 每个走位状态自己要用的站位机位也要留下，不然一场多站位时只剩组入/出点两台
  for (const state of stage.states ?? []) {
    if (state.cameraId) {
      used.add(state.cameraId)
    }
  }
  for (const group of groups) {
    if (group.from?.cameraId) {
      used.add(group.from.cameraId)
    }
    if (group.to?.cameraId) {
      used.add(group.to.cameraId)
    }
  }
  const kept = used.size ? stage.shots.filter((shot) => used.has(shot.id)) : []
  if (kept.length) {
    stage.shots = kept
  }
  return stage
}

/** v3 走位状态池：人物优先用绝对坐标，模型写成语义方位时按锚点表换算。 */
function toStage3DStates(value: unknown, anchors: StageAnchor[]): Stage3DState[] | null {
  if (!Array.isArray(value)) {
    return null
  }
  const states: Stage3DState[] = []
  for (const raw of value as Array<Record<string, unknown>>) {
    const people: Stage3DState['people'] = []
    for (const person of Array.isArray(raw.people) ? raw.people : []) {
      const row = person as Record<string, unknown>
      if (row.name == null) {
        continue
      }
      const place = (row.place ?? null) as Record<string, unknown> | null
      const explicit = toVec3(row.position)
      const anchor = place
        ? anchors.find((item) => item.id === String(place.anchor ?? ''))?.position ?? null
        : null
      const position = explicit ?? (place ? resolvePlacement(anchor, place) : null)
      if (!position) {
        continue
      }
      const rotation = toVec3(row.rotation) ?? [0, place?.facing === 'center' ? Math.PI : 0, 0]
      const item: Stage3DState['people'][number] = { name: String(row.name), position, rotation }
      if (row.pose != null) item.pose = String(row.pose)
      if (row.gaze != null) item.gaze = String(row.gaze)
      if (row.hands != null) item.hands = String(row.hands)
      if (row.contact != null) item.contact = String(row.contact)
      people.push(item)
    }
    if (!people.length) {
      continue
    }
    const props: NonNullable<Stage3DState['props']> = []
    for (const rawProp of Array.isArray(raw.props) ? raw.props : []) {
      const row = rawProp as Record<string, unknown>
      if (row.name == null) {
        continue
      }
      const item: NonNullable<Stage3DState['props']>[number] = { name: String(row.name) }
      if (row.holder != null) item.holder = String(row.holder)
      if (row.contact != null) item.contact = String(row.contact)
      props.push(item)
    }
    const state: Stage3DState = { id: String(raw.id ?? `S${states.length + 1}`), people }
    if (raw.name != null) state.name = String(raw.name)
    if (raw.cameraId != null) state.cameraId = String(raw.cameraId)
    if (raw.imagePrompt != null) state.imagePrompt = String(raw.imagePrompt)
    if (props.length) state.props = props
    states.push(state)
  }
  return states.length ? states : null
}

/** v3 组的入点/出点：stateId + cameraId；缺一个就视为没写，不硬造。 */
function toAnchorRef(value: unknown): StoryboardAnchorRef | undefined {
  if (!value || typeof value !== 'object') {
    return undefined
  }
  const row = value as Record<string, unknown>
  const stateId = String(row.stateId ?? '')
  const cameraId = String(row.cameraId ?? '')
  return stateId && cameraId ? { stateId, cameraId } : undefined
}

/** 白膜脚本：缺 from/to 的镜头用该镜 stage 补；holdMs 缺省由镜头时长换算。 */
function toRenderScript(value: unknown, shots: ShotRow[]): RenderScript | null {
  if (!value || typeof value !== 'object') {
    return null
  }
  const row = value as Record<string, unknown>
  const list = Array.isArray(row.shots) ? (row.shots as Array<Record<string, unknown>>) : []
  if (!list.length) {
    return null
  }
  const mapped: RenderShot[] = []
  for (const item of list) {
    const no = Number(item.no ?? mapped.length + 1)
    const fallback = shots.find((shot) => shot.no === no)?.stage ?? null
    const from = toRenderCamera(item.from) ?? fallback
    const to = toRenderCamera(item.to) ?? from
    if (!from || !to) {
      continue
    }
    const shot = shots.find((entry) => entry.no === no)
    const holdMs = Number(item.holdMs ?? (shot ? shot.duration * 1000 : 1600))
    mapped.push({
      no,
      label: item.label == null ? shot?.label : String(item.label),
      stateId: item.stateId == null ? shot?.stateId : String(item.stateId),
      holdMs: Math.max(200, Math.round(Number.isFinite(holdMs) ? holdMs : 1600)),
      from,
      to
    })
  }
  if (!mapped.length) {
    return null
  }
  return {
    fps: Number(row.fps ?? 30),
    aspect: row.aspect == null ? undefined : String(row.aspect),
    width: Number(row.width ?? 1280),
    height: Number(row.height ?? 720),
    showGround: row.showGround !== false,
    showBones: row.showBones === true,
    shots: mapped
  }
}

/** 场景体块的默认尺寸（模型只给坐标时用它补齐，导演台里才看得见东西）。 */
const PROP_DEFAULT_SCALE: Record<string, [number, number, number]> = {
  wall: [6, 3, 0.2],
  door: [1, 2.2, 0.2],
  window: [1.6, 1.2, 0.1],
  desk: [1.6, 0.8, 0.8],
  bed: [1.5, 0.5, 2],
  car: [2, 1.4, 4.2]
}

/**
 * 空间骨架 → 导演台场景：与 Stage3DData 同构，零翻译。
 *
 * <p>人物位置优先用语义方位 { anchor, side, dist, facing }；只有缺锚点时退回原点，
 * 并在导播台里由人微调——绝不让模型直接编绝对坐标（坐标幻觉会摆得离谱）。
 */
function layoutToStage3D(layout: Record<string, unknown>, shots: ShotRow[]): Stage3DData {
  const anchors = Array.isArray(layout.anchors) ? (layout.anchors as Array<Record<string, unknown>>) : []
  const anchorPoint = (id: string): [number, number, number] | null => {
    const found = anchors.find((item) => String(item.id ?? '') === id)
    return found ? toVec3(found.position) : null
  }
  const objects: Stage3DData['objects'] = []
  const props = Array.isArray(layout.props) ? (layout.props as Array<Record<string, unknown>>) : []
  for (const item of props) {
    const position = toVec3(item.position)
    const prop = String(item.prop ?? '')
    if (!position || !prop) {
      continue
    }
    objects.push({
      kind: 'prop',
      prop,
      position,
      rotation: toVec3(item.rotation) ?? [0, 0, 0],
      scale: toVec3(item.scale) ?? PROP_DEFAULT_SCALE[prop] ?? [1, 1, 1],
      color: String(item.color ?? '#6f7682')
    })
  }
  const people = Array.isArray(layout.people) ? (layout.people as Array<Record<string, unknown>>) : []
  for (const item of people) {
    const explicit = toVec3(item.position)
    const place = (item.place ?? {}) as Record<string, unknown>
    const position = explicit ?? resolvePlacement(anchorPoint(String(place.anchor ?? '')), place)
    objects.push({
      kind: 'person',
      name: String(item.name ?? '角色'),
      gender: item.gender === 'female' ? 'female' : 'male',
      pose: String(item.pose ?? 'stand'),
      position,
      // 语义方位里的 facing=center 表示面朝场景中心，其余保持 0 度
      rotation: [0, place.facing === 'center' ? Math.PI : 0, 0],
      scale: [1, 1, 1],
      color: String(item.color ?? '#6a7080')
    })
  }
  // 机位：v2 的 shots[].stage 已经带着每镜坐标，直接进机位库
  const stageShots = shots
    .filter((shot) => !!shot.stage)
    .map((shot) => ({
      id: `s${shot.no}`,
      name: `镜头${String(shot.label ?? shot.no).padStart(2, '0')}`,
      position: shot.stage!.position,
      target: shot.stage!.target,
      fov: clampFov(shot.stage!.fov)
    }))
  return {
    objects,
    shots: stageShots,
    camera: toRenderCamera(layout.cameraDefault) ?? { position: [0, 1.6, 5], target: [0, 1, 0], fov: 40 }
  }
}

/** 语义方位 → 绝对坐标：锚点旁 side 左右偏、dist 前后退，都为 0 就站在锚点旁。 */
function resolvePlacement(
  anchor: [number, number, number] | null,
  place: Record<string, unknown>
): [number, number, number] {
  const base = anchor ?? [0, 0, 0]
  const dist = Number(place.dist ?? 0)
  const side = String(place.side ?? 'center')
  const lateral = side === 'left' ? -1.2 : side === 'right' ? 1.2 : 0
  const depth = Number.isFinite(dist) && dist !== 0 ? dist : 1.2
  return [base[0] + lateral, base[1], base[2] + depth]
}

function stopPolling(nodeId: string) {
  const timer = pollTimers.get(nodeId)
  if (timer) {
    clearTimeout(timer)
    pollTimers.delete(nodeId)
  }
}

/** 取消生成：先停轮询再叫后端，避免本地轮询把状态又改回 RUNNING。 */
function cancelRun(nodeId: string) {
  const node = findNode(nodeId)
  if (!node) {
    return
  }
  const releaseNode = () => {
    stopPolling(nodeId)
    node.data.status = 'IDLE'
    node.data.progress = 0
    node.data.jobId = null
    node.data.error = ''
    commit()
    notify('已取消这次生成', 'info')
  }
  // 刷新后恢复出来的「生成中」节点可能没有 jobId：以前这里直接 return，点了毫无反应。
  if (!node.data.jobId) {
    releaseNode()
    return
  }
  const jobId = node.data.jobId
  stopPolling(nodeId)
  jobApi
    .cancel(jobId)
    .then(releaseNode)
    .catch((e) => {
      // 取消失败时把轮询接回去，别让节点卡在「生成中」
      pollJob(jobId, nodeId)
      notifyError(apiErrorMessage(e))
    })
}

/* ---------- 分镜派生 ---------- */

/** 分镜节点对应的导演台节点：一个分镜只建一个，重新生成分镜时覆盖脚本（不重复建）。 */
function stageNodeFor(scriptId: string, stageId = ''): Node | null {
  return (
    nodes.value.find(
      (item) =>
        item.data?.type === 'STAGE3D' &&
        item.data?.scriptNodeId === scriptId &&
        String(item.data?.stageId ?? '') === stageId
    ) ?? null
  )
}

/**
 * 把分镜产出的导演台脚本落到一个 STAGE3D 节点上。
 * 已有就覆盖场景（重新跑分镜要跟着更新），没有就新建并连线。
 */
function ensureStage3DNode(
  scriptId: string,
  stage3d: Stage3DData,
  sceneName?: string,
  stageId = '',
  stageName = ''
): Node | null {
  const script = findNode(scriptId)
  if (!script) {
    return null
  }
  const existing = stageNodeFor(scriptId, stageId)
  if (existing) {
    existing.data.stage3d = { ...stage3d }
    return existing
  }
  const size = nodeSize(script)
  const origin = absPos(script)
  const id = addNode(
    'STAGE3D',
    {
      title: `导演台 · ${stageName || sceneName || '本场'}`,
      stage3d: { ...stage3d },
      scriptNodeId: scriptId,
      stageId
    },
    { x: origin.x + size.width + 96, y: origin.y }
  )
  edges.value.push({ id: edgeId(), source: scriptId, target: id, ...EDGE_STYLE })
  commit()
  return findNode(id)
}

/** 批量派生铺节点的网格参数：每行 4 个，按视频节点尺寸留出间距。 */
const BATCH_COLUMNS = 4
const BATCH_GAP = 48

/**
 * 批量派生：一场的所有镜头各建一个视频节点。
 *
 * <p>参考分配顺序与提示词里的编号一致：**白膜首帧 → 角色/场景图**；只提交原始素材地址
 * （asset.url / node.data.url），不提交转码/缩略图派生地址。
 * <p>建完**不自动提交**：由用户点「批量生成」再串行排队，避免一次误点烧掉整场。
 */
function spawnBatch(nodeId: string) {
  const script = findNode(nodeId)
  const shots: ShotRow[] = script?.data?.shots ?? []
  if (!script || !shots.length) {
    notify('还没有镜头：先跑一次分镜生成，或手动补镜头', 'info')
    return
  }
  const size = nodeSize(script)
  const spec = specOf('VIDEO')
  const stepX = spec.size.width + BATCH_GAP
  const stepY = spec.size.height + BATCH_GAP
  // 起点用绝对坐标：分镜节点可能被放进 FRAME 背板里，position 是相对背板的
  const origin = absPos(script)
  const startX = origin.x + size.width + 120
  const startY = origin.y
  // 白膜首帧：按「组号-镜号」匹配（v3 整场一次录，首帧按组分回）
  const stills: Array<{ label?: string; no?: number; assetId: number; url: string }> =
    (script.data.whiteModel?.stills as Array<{ label?: string; no?: number; assetId: number; url: string }> | undefined) ?? []
  // 站位图登记在总分镜节点：按 stateId + cameraId 取（只给一组用的也在里面）
  const boardKey = String(script.data?.boardKey ?? '')
  const boardRoot = nodes.value
    .filter((item) => item.data?.studioRole === 'storyboard' && String(item.data?.boardKey ?? '') === boardKey)
    .sort((a, b) => Number(a.data?.shotGroup ?? 0) - Number(b.data?.shotGroup ?? 0))[0]
  const stageShots = (
    (boardRoot?.data?.stageShots as Array<Record<string, unknown>> | undefined) ?? []
  ).map((item) => ({
    stateId: String(item.stateId ?? ''),
    cameraId: String(item.cameraId ?? ''),
    nodeId: String(item.nodeId ?? ''),
    url: String(item.url ?? '')
  }))
  const groupFrom = script.data?.storyboardFrom as { stateId?: string; cameraId?: string } | undefined
  const groupTo = script.data?.storyboardTo as { stateId?: string; cameraId?: string } | undefined
  const groupNo = Number(script.data?.storyboardNo ?? script.data?.shotGroup ?? 0)
  // 上游连线上的图片（场景图 / 角色三视图）作为一致性参考；顺序按连线先后
  const upstreamImages = directUpstreamNodes(nodeId).filter(
    (item) => item.data?.type === 'IMAGE' && item.data.url
  )
  const config = upstreamNodes(nodeId).find((item) => item.data?.type === 'CONFIG')?.data?.config as
    | { size?: string; negativePrompt?: string }
    | undefined
  const created: string[] = []
  shots.forEach((shot, index) => {
    const references: Array<{ id: string; type: string; url: string; name: string }> = []
    const seen = new Set<string>()
    const push = (url: string, type: string, name: string) => {
      if (!url || seen.has(url)) {
        return
      }
      seen.add(url)
      references.push({ id: `ref-${Date.now().toString(36)}-${references.length}`, type, url, name })
    }
    // 1. 本组机位图：入点/出点站位图（镜级点名优先）。模型收到的是展开描述 + 本组机位图
    const wantedStage: typeof stageShots = []
    const pushStage = (stateId?: unknown, cameraId?: unknown) => {
      const sid = String(stateId ?? '')
      const cid = String(cameraId ?? '')
      const item = stageShots.find((entry) => entry.stateId === sid && entry.cameraId === cid && entry.url)
      if (item && !wantedStage.some((entry) => entry.nodeId === item.nodeId)) {
        wantedStage.push(item)
      }
    }
    if (shot.stateId || shot.cameraId) {
      pushStage(shot.stateId, shot.cameraId)
    }
    pushStage(groupFrom?.stateId, groupFrom?.cameraId)
    pushStage(groupTo?.stateId, groupTo?.cameraId)
    for (const item of wantedStage) {
      push(item.url, 'IMAGE', `站位 ${item.stateId} · 机位 ${item.cameraId}`)
    }
    // 2. 白膜首帧：只有 whiteModels 登记过的镜才有（简单对白走站位图，不预演）
    const label = String(shot.label ?? `${groupNo}-${shot.no}`)
    const still = stills.find((item) => String(item.label ?? '') === label)
    if (still?.url) {
      push(still.url, 'IMAGE', `镜头${label} 首帧`)
    }
    // 3. 角色图 / 场景图
    for (const image of upstreamImages) {
      push(String(image.data.url), 'IMAGE', String(image.data.title || '参考图'))
    }
    const row = Math.floor(index / BATCH_COLUMNS)
    const col = index % BATCH_COLUMNS
    const id = addNode(
      'VIDEO',
      {
        title: `${String(shot.label ?? shot.no).padStart(2, '0')} · ${shot.shotSize || '镜头'}`,
        prompt: shot.videoPrompt || shot.description || '',
        promptOpen: false,
        duration: String(Math.max(1, Math.round(Number(shot.duration) || 5))),
        negativePrompt: config?.negativePrompt || '',
        ...(config?.size ? { size: config.size } : {}),
        references
      },
      { x: startX + col * stepX, y: startY + row * stepY }
    )
    edges.value.push({ id: edgeId(), source: nodeId, target: id, ...EDGE_STYLE })
    // 站位图按用途连到本组视频卡：画布上能直接看到这张卡用的是哪张机位图
    for (const item of wantedStage) {
      if (findNode(item.nodeId)) {
        edges.value.push({ id: edgeId(), source: item.nodeId, target: id, ...EDGE_STYLE })
      }
    }
    created.push(id)
  })
  const frameId = wrapNodesInFrame(created, `${script.data.sceneName || '本场'} · 镜头`)
  commit()
  ElMessage.success(
    `已派生 ${created.length} 个视频节点（还没提交）${frameId ? '，已放进场次背板' : ''}：检查参考与参数后点「批量生成」`
  )
}

/**
 * 把一批节点包进 FRAME 背板（与「打组」同一套坐标转换）。
 * 拖动背板可整组移动，一场的镜头不会散落四处。
 */
function wrapNodesInFrame(ids: string[], title: string): string | null {
  const members = nodes.value.filter((node) => ids.includes(node.id) && node.type !== 'FRAME')
  if (members.length < 2) {
    return null
  }
  const boxes = members.map((node) => {
    const size = nodeSize(node)
    const point = absPos(node)
    return { node, x: point.x, y: point.y, w: size.width, h: size.height }
  })
  const pad = 28
  const titleSpace = 40
  const minX = Math.min(...boxes.map((box) => box.x)) - pad
  const minY = Math.min(...boxes.map((box) => box.y)) - titleSpace
  const maxX = Math.max(...boxes.map((box) => box.x + box.w)) + pad
  const maxY = Math.max(...boxes.map((box) => box.y + box.h)) + pad
  const id = `frame-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 5)}`
  for (const box of boxes) {
    box.node.data.parentNode = id
    box.node.position.x -= minX
    box.node.position.y -= minY
  }
  nodes.value.push({
    id,
    type: 'FRAME',
    position: { x: minX, y: minY },
    style: { width: `${maxX - minX}px`, height: `${maxY - minY}px` },
    data: { ...defaultData('FRAME'), title }
  })
  return id
}

/** 批量生成：下游视频节点按并发 2 提交，已在生成中的跳过。 */
async function batchGenerate(nodeId: string) {
  const targets = edges.value
    .filter((edge) => edge.source === nodeId)
    .map((edge) => findNode(edge.target))
    .filter((node): node is Node => !!node && node.data?.type === 'VIDEO' && node.data?.studioRole !== 'whitemodel')
  const pending = targets.filter((node) => node.data?.status !== 'RUNNING' && node.data?.status !== 'DONE')
  if (!pending.length) {
    notify(targets.length ? '下游视频节点都已生成' : '下游还没有视频节点：先点「批量派生」', 'info')
    return
  }
  ElMessage.info(`开始批量生成 ${pending.length} 个视频，并发 2`)
  const queue = [...pending]
  const worker = async () => {
    while (queue.length) {
      const next = queue.shift()
      if (!next) {
        return
      }
      await generate(next.id)
    }
  }
  await Promise.all([worker(), worker()])
  loadJobs()
}

/** 工作流目标：录完白膜后自动批量派生。 */
const stage3dWorkflowScript = ref<string | null>(null)

/**
 * 工作流：分镜 → 导演台 → 自动录白膜（整场视频 + 每镜首帧）→ 批量派生视频节点。
 * 中途任何一步都可以由人接手：手动拖机位后重录、手动改参考、手动提交。
 */
function runWorkflow(nodeId: string) {
  const script = findNode(nodeId)
  const shots = script?.data?.shots ?? []
  if (!script || !shots.length) {
    notify('还没有镜头：先让分镜模型产出镜头表', 'info')
    return
  }
  // 整场导演台挂在总分镜节点上；从任意分镜组点工作流，都回到同一个根
  const boardKey = String(script.data?.boardKey ?? '')
  const boardRoot =
    nodes.value
      .filter(
        (item) =>
          item.data?.studioRole === 'storyboard' && String(item.data?.boardKey ?? '') === boardKey
      )
      .sort((a, b) => Number(a.data?.shotGroup ?? 0) - Number(b.data?.shotGroup ?? 0))[0] ?? script
  const stageId = String(script.data?.stageId ?? '')
  const existingStageNode = nodes.value.find(
    (item) =>
      item.data?.type === 'STAGE3D' &&
      item.data?.scriptNodeId === boardRoot.id &&
      String(item.data?.stageId ?? '') === stageId
  )
  const stage =
    (existingStageNode?.data?.stage3d as Stage3DData | undefined) ??
    (boardRoot.data.stage3d as Stage3DData | undefined)
  if (!stage || (!stage.objects?.length && !stage.shots?.length)) {
    notify('这次分镜没带导演台脚本：已打开空白导演台，摆好机位后可手动录制', 'info')
    stage3dNodeId.value = boardRoot.id
    stage3dAutoRecord.value = false
    stage3dAutoStates.value = false
    stage3dOpen.value = true
    return
  }
  const stageNode = ensureStage3DNode(
    boardRoot.id,
    stage,
    boardRoot.data.sceneName as string | undefined,
    stageId
  )
  if (!stageNode) {
    return
  }
  stage3dWorkflowScript.value = boardRoot.id
  stageRecordScriptId.value = boardRoot.id
  stageRecordStills.clear()
  stage3dNodeId.value = stageNode.id
  // 先出站位图（每组入点/出点的机位图），再按白膜计划录需要的段
  // 站位图改为图片节点生成，不再自动截导演台
  stage3dAutoStates.value = false
  stage3dAutoRecord.value = Boolean(stage3dRender.value?.shots?.length)
  stage3dOpen.value = true
  ElMessage.success(
    stage3dAutoRecord.value
      ? '导演台已按整场走位摆好，正在出站位图并录白膜…'
      : '导演台已按整场走位摆好，正在出站位图（本场按计划不录白膜）…'
  )
}

function spawnFromShot(nodeId: string, shotIndex: number, kind: 'IMAGE' | 'VIDEO') {
  const script = findNode(nodeId)
  const shot = script?.data.shots?.[shotIndex]
  if (!script || !shot) {
    return
  }
  const prompt = kind === 'IMAGE' ? shot.imagePrompt || shot.description : shot.videoPrompt || shot.description
  const scriptPos = absPos(script)
  const position = {
    x: scriptPos.x + nodeSize(script).width + 48,
    y: scriptPos.y + shotIndex * 220
  }
  const id = addNode(
    kind,
    {
      title: `${String(shot.label ?? shot.no).padStart(2, '0')} · ${shot.shotSize || (kind === 'IMAGE' ? '分镜图' : '镜头')}`,
      prompt,
      promptOpen: true
    },
    position
  )
  edges.value.push({
    id: edgeId(),
    source: nodeId,
    target: id,
    ...EDGE_STYLE
  })
  commit()
}

function addShot(nodeId: string) {
  const node = findNode(nodeId)
  if (!node) {
    return
  }
  const shots: ShotRow[] = node.data.shots ?? []
  shots.push({
    id: `shot-${Date.now().toString(36)}-${shots.length}`,
    no: shots.length + 1,
    duration: 5,
    shotSize: '',
    description: '',
    dialogue: '',
    camera: '',
    imagePrompt: '',
    videoPrompt: ''
  })
  node.data.shots = shots
  commit()
}

function removeShot(nodeId: string, index: number) {
  const node = findNode(nodeId)
  if (!node?.data.shots) {
    return
  }
  node.data.shots.splice(index, 1)
  node.data.shots.forEach((shot: ShotRow, i: number) => {
    shot.no = i + 1
  })
  commit()
}

/* ---------- 素材 ---------- */

function triggerUpload() {
  enteringNodeId = selectedIds.value[0] ?? null
  fileInput.value?.click()
}

function closeStage3D() {
  stage3dOpen.value = false
  stage3dNodeId.value = null
  // 手动关掉导演台：未完成的白膜录制/站位图标记一并清掉，下次打开不再自动跑
  stage3dAutoRecord.value = false
  stage3dAutoStates.value = false
  stage3dWorkflowScript.value = null
  stageRecordScriptId.value = null
  stageRecordStills.clear()
}

/** 导演台节点里已保存的场景（打开时恢复）。 */
const stage3dInitial = computed(() => {
  const node = stage3dNodeId.value ? findNode(stage3dNodeId.value) : null
  return (node?.data?.stage3d as Stage3DData | undefined) ?? null
})

/** 3D 导演台保存到节点：场景数据随画布保存（内容的一部分）。 */
function saveStage3D(data: Stage3DData) {
  const node = stage3dNodeId.value ? findNode(stage3dNodeId.value) : null
  if (!node) {
    return
  }
  node.data.stage3d = data
  commit()
}

/** 工作流自动录制标记：打开导演台后立刻按 render 脚本录白膜。 */
const stage3dAutoRecord = ref(false)
/** 工作流自动出图标记：打开导演台后按各组引用的 stateId + cameraId 出站位图。 */
const stage3dAutoStates = ref(false)
/** 正在录白膜的分镜节点：白膜产物回写到它身上。 */
const stageRecordScriptId = ref<string | null>(null)
/** 录制途中收到的每镜首帧：组号-镜号 → 已上传素材（录完按组回填）。 */
const stageRecordStills = new Map<string, { assetId: number; url: string }>()
/** 白膜首帧是并发上传的：视频回传时要等它们全部落库，否则 whiteModel 会少首帧。 */
const stageRecordPending: Array<Promise<unknown>> = []

/** 当前导演台对应的分镜节点（手动从分镜打开导演台时，靠它把白膜写回分镜）。 */
function currentScriptNodeId(): string | null {
  const node = stage3dNodeId.value ? findNode(stage3dNodeId.value) : null
  const linked = node?.data?.scriptNodeId as string | undefined
  if (linked) {
    return linked
  }
  // 直接从分镜节点打开空白导演台时，节点自己就是分镜
  return node?.data?.type === 'SCRIPT' ? node.id : null
}

/**
 * 站位图组合：只出各分镜组入点/出点与逐镜点名用到的 stateId + cameraId。
 * 只供一组用的站位也会在这里出现一次，由该组单独引用。
 */
const stage3dStateShots = computed<Array<{ stateId: string; cameraId: string }>>(() => {
  const node = stage3dNodeId.value ? findNode(stage3dNodeId.value) : null
  const scriptId = (node?.data?.scriptNodeId as string | undefined) ?? null
  const root = scriptId ? findNode(scriptId) : node?.data?.type === 'SCRIPT' ? node : null
  if (!root) {
    return []
  }
  if (root.data?.studioRole !== 'storyboard') {
    return []
  }
  const boardKey = String(root.data?.boardKey ?? '')
  const stageId = String(node?.data?.stageId ?? '')
  const groups = nodes.value.filter(
    (item) =>
      item.data?.studioRole === 'storyboard' &&
      String(item.data?.boardKey ?? '') === boardKey &&
      (!stageId || String(item.data?.stageId ?? '') === stageId)
  )
  const seen = new Set<string>()
  const out: Array<{ stateId: string; cameraId: string }> = []
  const push = (stateId?: unknown, cameraId?: unknown) => {
    const sid = String(stateId ?? '')
    const cid = String(cameraId ?? '')
    const key = `${sid}::${cid}`
    if (!sid || !cid || seen.has(key)) {
      return
    }
    seen.add(key)
    out.push({ stateId: sid, cameraId: cid })
  }
  // 一场多个站位：每个站位直接用它登记的站位机位（全景/中景）
  const stage = node?.data?.stage3d as Stage3DData | undefined
  for (const state of stage?.states ?? []) {
    if (state.cameraId) {
      push(state.id, state.cameraId)
    }
  }
  for (const group of groups) {
    push(group.data?.storyboardFrom?.stateId, group.data?.storyboardFrom?.cameraId)
    push(group.data?.storyboardTo?.stateId, group.data?.storyboardTo?.cameraId)
    for (const shot of (group.data?.shots ?? []) as ShotRow[]) {
      push(shot.stateId, shot.cameraId)
    }
  }
  return out
})

/**
 * 白膜录制脚本：整场合并（各组 render 按分镜组顺序拼起来），只保留 whiteModels[] 点到的段。
 * 模型没给 whiteModels 的旧契约照旧录全部；v3 的 `whiteModels: []` 表示整场不录。
 */
const stage3dRender = computed<RenderScript | null>(() => {
  const node = stage3dNodeId.value ? findNode(stage3dNodeId.value) : null
  const scriptId = node?.data?.scriptNodeId as string | undefined
  const root = scriptId ? findNode(scriptId) : node?.data?.type === 'SCRIPT' ? node : null
  if (!root) {
    return (node?.data?.render as RenderScript | undefined) ?? null
  }
  // 普通 SCRIPT（非工作台分镜板）没有分镜分组，直接用自己的 render
  if (root.data?.studioRole !== 'storyboard') {
    return (root.data?.render as RenderScript | undefined) ?? null
  }
  const boardKey = String(root.data?.boardKey ?? '')
  const stageId = String(node?.data?.stageId ?? '')
  const groups = nodes.value
    .filter(
      (item) =>
        item.data?.studioRole === 'storyboard' &&
        String(item.data?.boardKey ?? '') === boardKey &&
        (!stageId || String(item.data?.stageId ?? '') === stageId)
    )
    .sort((a, b) => Number(a.data?.shotGroup ?? 0) - Number(b.data?.shotGroup ?? 0))
  if (!groups.length) {
    return (root.data?.render as RenderScript | undefined) ?? null
  }
  // 只有 v3 契约才有「白膜计划」：`whiteModels: []` 表示整场不录；v2 照旧录全部
  const hasPlan = root.data?.storyboardContract === 'v3'
  const plans = (root.data?.whiteModels as WhiteModelPlan[] | undefined) ?? []
  if (hasPlan && !plans.length) {
    return null
  }
  // 白膜给了结构化轨迹就直接用：带人物起止位置，录出来才有动作轨迹
  const trackShots: RenderShot[] = []
  for (const plan of plans) {
    for (const track of plan.tracks ?? []) {
      trackShots.push({
        no: trackShots.length + 1,
        label: `${plan.storyboard}-${track.no}`,
        holdMs: track.holdMs,
        from: track.from,
        to: track.to,
        people: track.people
      })
    }
  }
  if (trackShots.length) {
    return { fps: 30, width: 1280, height: 720, showGround: true, showBones: false, shots: trackShots }
  }
  const wanted = new Set(plans.flatMap((plan) => plan.shots.map((no) => `${plan.storyboard}-${no}`)))
  const shots: RenderShot[] = []
  let aspect: string | undefined
  let fps = 30
  for (const group of groups) {
    const groupNo = Number(group.data?.storyboardNo ?? group.data?.shotGroup ?? 0)
    const render = group.data?.render as RenderScript | undefined
    if (render?.aspect) {
      aspect = render.aspect
    }
    if (render?.fps) {
      fps = render.fps
    }
    for (const item of render?.shots ?? []) {
      const label = item.label || `${groupNo}-${item.no}`
      if (hasPlan && !wanted.has(label)) {
        continue
      }
      // 白膜按镜摆人：先取镜级状态，缺省用本组入点
      const shot = (group.data?.shots as ShotRow[] | undefined)?.find(
        (entry) => Number(entry.no) === Number(item.no)
      )
      const stateId =
        shot?.stateId || (group.data?.storyboardFrom as { stateId?: string } | undefined)?.stateId
      shots.push({ ...item, no: shots.length + 1, label, ...(stateId ? { stateId } : {}) })
    }
  }
  if (!shots.length) {
    return null
  }
  return { fps, aspect, width: 1280, height: 720, showGround: true, showBones: false, shots }
})

/** 3D 导演台打开时带上的分镜：优先打开来源节点，其次当前选中，最后画布上第一个分镜节点。 */
const stage3dStoryboard = computed(() => {
  const explicit = stage3dNodeId.value ? findNode(stage3dNodeId.value) : null
  const fromSelection = selectedIds.value
    .map((id) => findNode(id))
    .find((node) => node?.data?.shots?.length)
  const node = (explicit?.data?.shots?.length ? explicit : null) ?? fromSelection ?? nodes.value.find((item) => item.data?.shots?.length)
  const shot = node?.data?.shots?.[0]
  if (!shot) {
    return null
  }
  return {
    shotSize: shot.shotSize,
    camera: shot.camera,
    description: shot.description
  }
})

/** 导演台回传的素材：白膜录制带组号-镜号，站位图带 stateId + cameraId，普通截图不带。 */
interface StageCapturePayload {
  blob: Blob
  name: string
  shotNo?: number
  /** 组号-镜号（v3 跨组白膜回填用） */
  shotLabel?: string
  purpose?: 'white-model' | 'stage-state'
  stateId?: string
  cameraId?: string
}

/** 3D 导演台的截图：白膜首帧只入库、站位图建 IMAGE 节点并连到导演台。 */
let stageCaptureSeq = 0
async function insertStageCapture(payload: StageCapturePayload) {
  // 白膜录制途中的每镜首帧：只上传入库、不建节点，录完按组回填 whiteModel
  if (payload.purpose === 'white-model' && (payload.shotLabel || payload.shotNo != null)) {
    if (!stageRecordScriptId.value) {
      stageRecordScriptId.value = currentScriptNodeId()
    }
    const key = payload.shotLabel ?? String(payload.shotNo)
    const file = new File([payload.blob], payload.name, { type: payload.blob.type || 'image/png' })
    const upload = assetApi
      .upload(file, projectId.value ?? undefined)
      .then((asset) => {
        stageRecordStills.set(key, { assetId: asset.id, url: asset.url })
      })
      .catch((e) => notifyError(apiErrorMessage(e)))
    stageRecordPending.push(upload)
    return
  }
  // 站位图：导演台派生，按 stateId + cameraId 建一张 IMAGE 并连线到导演台
  if (payload.purpose === 'stage-state' && payload.stateId && payload.cameraId) {
    await insertStageStateShot(payload)
    return
  }
  try {
    const file = new File([payload.blob], payload.name, { type: payload.blob.type || 'image/png' })
    const asset = await assetApi.upload(file, projectId.value ?? undefined)
    const rect = stageRef.value?.getBoundingClientRect()
    const base = rect
      ? screenToFlowCoordinate({ x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 })
      : { x: 100, y: 100 }
    const offset = (stageCaptureSeq++ % 8) * 48
    const center = { x: base.x + offset, y: base.y + offset }
    const id = addNode('IMAGE', { url: asset.url, assetId: asset.id, title: payload.name, uploaded: true }, center)
    fitNodeToMedia(id)
    commit()
    ElMessage.success('3D 截图已放到画布')
    stage3dOpen.value = false
  } catch (e) {
    notifyError(apiErrorMessage(e))
  }
}

/**
 * 站位图落画布：一张 (stateId, cameraId) 一张 IMAGE，连到导演台节点，
 * 登记在总分镜节点的 stageShots 上，派生视频时按用途取用。重复出图只更新版本，不重复建节点。
 */
async function insertStageStateShot(payload: StageCapturePayload) {
  try {
    const file = new File([payload.blob], payload.name, { type: payload.blob.type || 'image/png' })
    const asset = await assetApi.upload(file, projectId.value ?? undefined)
    const stageNode = stage3dNodeId.value ? findNode(stage3dNodeId.value) : null
    const rootId = (stageNode?.data?.scriptNodeId as string | undefined) ?? null
    const root = rootId ? findNode(rootId) : null
    // 站位图是并发上传回来的：每次写入都读最新列表，别用上传开始时的快照覆盖别张
    const latest = () =>
      ((root?.data?.stageShots as Array<Record<string, unknown>> | undefined) ?? []).slice()
    const same = (item: Record<string, unknown>) =>
      String(item.stateId ?? '') === payload.stateId &&
      String(item.cameraId ?? '') === payload.cameraId
    const existing = latest().find(same)
    if (existing) {
      const node = findNode(String(existing.nodeId ?? ''))
      if (node) {
        recordVersion(node.data, asset.url, asset.id)
        if (root) {
          root.data.stageShots = latest().map((item) =>
            same(item) ? { ...item, url: asset.url, assetId: asset.id } : item
          )
        }
        commit()
        return
      }
    }
    const imageSize = specOf('IMAGE').size
    const origin = stageNode ? absPos(stageNode) : { x: 100, y: 100 }
    const size = stageNode ? nodeSize(stageNode) : specOf('STAGE3D').size
    // 位置按契约里组合的固定顺序排：上传并发回来也不会叠在同一处
    const comboAt = stage3dStateShots.value.findIndex(
      (item) => item.stateId === payload.stateId && item.cameraId === payload.cameraId
    )
    const row = comboAt >= 0 ? comboAt : latest().length
    const center = {
      x: origin.x + size.width + 120 + imageSize.width / 2,
      y: origin.y + row * (imageSize.height + 48) + imageSize.height / 2
    }
    const title = `站位 ${payload.stateId} · 机位 ${payload.cameraId}`
    const id = addNode(
      'IMAGE',
      {
        url: asset.url,
        assetId: asset.id,
        title,
        uploaded: true,
        // 站位图：系统按编号找它，人看到的是编号 + 机位名
        stageRef: true,
        stateId: payload.stateId,
        cameraId: payload.cameraId
      },
      center
    )
    fitNodeToMedia(id)
    if (stageNode) {
      edges.value.push({ id: edgeId(), source: stageNode.id, target: id, ...EDGE_STYLE })
    }
    if (root) {
      root.data.stageShots = [
        ...latest().filter((item) => !same(item)),
        {
          stateId: payload.stateId,
          cameraId: payload.cameraId,
          stageId: String(stageNode?.data?.stageId ?? ''),
          nodeId: id,
          url: asset.url,
          assetId: asset.id
        }
      ]
      // 站位图按用途连到对应的分镜视频卡（不依赖这一场是否录白膜）
      const boardKey = String(root.data?.boardKey ?? '')
      for (const group of nodes.value) {
        if (
          group.data?.studioRole !== 'storyboard' ||
          group.data?.storyboardContainer === true ||
          String(group.data?.boardKey ?? '') !== boardKey
        ) {
          continue
        }
        const combos = [
          group.data?.storyboardFrom,
          group.data?.storyboardTo,
          ...((group.data?.shots ?? []) as ShotRow[]).map((shot) => ({
            stateId: shot.stateId,
            cameraId: shot.cameraId
          }))
        ]
        const hit = combos.some(
          (combo) =>
            String((combo as { stateId?: string } | undefined)?.stateId ?? '') === payload.stateId &&
            String((combo as { cameraId?: string } | undefined)?.cameraId ?? '') === payload.cameraId
        )
        if (hit && !edges.value.some((edge) => edge.source === id && edge.target === group.id)) {
          edges.value.push({ id: edgeId(), source: id, target: group.id, ...EDGE_STYLE })
        }
      }
    }
    commit()
  } catch (e) {
    notifyError(apiErrorMessage(e))
  }
}

/** 3D 预演视频：上传后作为视频节点落到画布中心。 */
async function insertStageVideo(payload: StageCapturePayload) {
  try {
    const file = new File([payload.blob], payload.name, { type: payload.blob.type || 'video/webm' })
    const asset = await assetApi.upload(file, projectId.value ?? undefined)
    const rect = stageRef.value?.getBoundingClientRect()
    const base = rect
      ? screenToFlowCoordinate({ x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 })
      : { x: 100, y: 100 }
    const offset = (stageCaptureSeq++ % 8) * 48
    const id = addNode('VIDEO', { url: asset.url, assetId: asset.id, title: payload.name, uploaded: true }, { x: base.x + offset, y: base.y + offset })
    fitNodeToMedia(id)
    if (payload.purpose === 'white-model') {
      // 首帧是并发上传的，视频可能先回：等它们全部落库再写 whiteModel
      await Promise.allSettled(stageRecordPending.splice(0))
      if (!stageRecordScriptId.value) {
        stageRecordScriptId.value = currentScriptNodeId()
      }
      finishWhiteModel(asset)
    } else {
      ElMessage.success('3D 预演视频已放到画布')
    }
    commit()
  } catch (e) {
    notifyError(apiErrorMessage(e))
  }
}

/**
 * 白膜录完：写回分镜节点的 whiteModel（整场视频 + 每镜首帧），
 * 工作流触发时接着批量派生视频节点。首帧是**原始素材地址**，可直接当参考提交。
 */
function finishWhiteModel(videoAsset: { id: number; url: string }) {
  const scriptId = stageRecordScriptId.value
  const script = scriptId ? findNode(scriptId) : null
  const stills = [...stageRecordStills.entries()]
    .sort(([a], [b]) => a.localeCompare(b, undefined, { numeric: true }))
    .map(([label, item]) => ({ label, assetId: item.assetId, url: item.url }))
  if (script) {
    script.data.whiteModel = { videoAssetId: videoAsset.id, videoUrl: videoAsset.url, stills }
    // v3：首帧按「组号-镜号」分回各组分镜视频卡
    const boardKey = String(script.data?.boardKey ?? '')
    const groups = nodes.value
      .filter(
        (item) =>
          item.data?.studioRole === 'storyboard' &&
          String(item.data?.boardKey ?? '') === boardKey &&
          item.data?.shots?.length
      )
      .sort((a, b) => Number(a.data?.shotGroup ?? 0) - Number(b.data?.shotGroup ?? 0))
    for (const still of stills) {
      const [groupText, shotText] = still.label.split('-')
      const groupNo = Number(groupText)
      const shotNo = Number(shotText)
      if (!Number.isFinite(groupNo) || !Number.isFinite(shotNo)) {
        continue
      }
      const group = groups.find(
        (item) => Number(item.data?.storyboardNo ?? item.data?.shotGroup ?? 0) === groupNo
      )
      if (!group) {
        continue
      }
      const current = (group.data?.whiteModel ?? {}) as {
        stills?: Array<{ label?: string; no?: number; assetId: number; url: string }>
      }
      group.data.whiteModel = {
        ...current,
        stills: [
          ...(current.stills ?? []).filter((item) => String(item.label ?? '') !== still.label),
          { label: still.label, no: shotNo, assetId: still.assetId, url: still.url }
        ]
      }
    }
    // 白膜计划节点：文本卡不挂视频，只标记完成；旧的 VIDEO 卡仍挂 url
    const white = edges.value
      .filter((edge) => edge.source === script.id)
      .map((edge) => findNode(edge.target))
      .find((item) => item?.data?.studioRole === 'whitemodel')
    if (white) {
      if (white.data.type === 'VIDEO') {
        white.data.url = videoAsset.url
        white.data.assetId = videoAsset.id
      }
      white.data.status = 'DONE'
      white.data.jobId = null
      white.data.progress = 100
    }
    // 组视频卡的参考：本组首帧 + 本组入点/出点的站位图（按用途连线）
    const stageShots =
      (script.data?.stageShots as Array<Record<string, unknown>> | undefined) ?? []
    for (const group of groups) {
      const still = (group.data?.whiteModel?.stills ?? [])[0] as
        | { url?: string; assetId?: number }
        | undefined
      if (still?.url) {
        const references = (group.data?.references ?? []) as Array<Record<string, unknown>>
        if (!references.some((item) => String(item.url ?? '') === still.url)) {
          group.data.references = [
            { id: `ref-${Date.now().toString(36)}-0`, type: 'IMAGE', url: still.url, name: '白膜首帧' },
            ...references
          ]
        }
      }
      for (const combo of [group.data?.storyboardFrom, group.data?.storyboardTo]) {
        const stateId = String((combo as { stateId?: string } | undefined)?.stateId ?? '')
        const cameraId = String((combo as { cameraId?: string } | undefined)?.cameraId ?? '')
        const groupStageId = String(group.data?.stageId ?? '')
        const shot = stageShots.find(
          (item) =>
            String(item.stateId ?? '') === stateId &&
            String(item.cameraId ?? '') === cameraId &&
            (!groupStageId || !item.stageId || String(item.stageId ?? '') === groupStageId)
        )
        const nodeId = String(shot?.nodeId ?? '')
        if (!nodeId || !findNode(nodeId)) {
          continue
        }
        if (!edges.value.some((edge) => edge.source === nodeId && edge.target === group.id)) {
          edges.value.push({ id: edgeId(), source: nodeId, target: group.id, ...EDGE_STYLE })
        }
      }
    }
  }
  stage3dWorkflowScript.value = null
  stageRecordScriptId.value = null
  stage3dAutoRecord.value = false
  stage3dAutoStates.value = false
  stageRecordStills.clear()
  stageRecordPending.length = 0
  stage3dOpen.value = false
  stage3dNodeId.value = null
  if (script) {
    ElMessage.success(`白膜录完：整场视频 + ${stills.length} 张镜头首帧已写入分镜视频卡`)
  } else {
    ElMessage.success('白膜视频已放到画布')
  }
}

async function onFilePicked(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  input.value = ''
  if (!files.length) {
    return
  }
  const node = enteringNodeId ? findNode(enteringNodeId) : null
  try {
    let first = true
    for (const file of files) {
      const asset = await assetApi.upload(file, projectId.value ?? undefined)
      if (node) {
        recordVersion(node.data, asset.url, asset.id)
        // 上传到节点的素材是成品：选中时不要再弹提示词条
        node.data.uploaded = true
        if (first && !node.data.title) {
          node.data.title = asset.name
        }
        fitNodeToMedia(node.id)
      } else {
        const kind = asset.type === 'VIDEO' ? 'VIDEO' : asset.type === 'AUDIO' ? 'AUDIO' : 'IMAGE'
        const newId = addNode(kind, { url: asset.url, assetId: asset.id, title: asset.name, uploaded: true })
        fitNodeToMedia(newId)
      }
      first = false
    }
    commit()
    ElMessage.success(node ? (files.length > 1 ? `已挂 ${files.length} 个素材到节点` : '已挂到节点上') : '已上传并放到画布')
  } catch (e) {
    notifyError(apiErrorMessage(e))
  } finally {
    enteringNodeId = null
  }
}

async function onDrop(event: DragEvent) {
  dragging.value = false
  if (!ensureEditable()) {
    return
  }
  const files = Array.from(event.dataTransfer?.files ?? [])
  if (!files.length) {
    return
  }
  const rect = stageRef.value?.getBoundingClientRect()
  const point = rect
    ? screenToFlowCoordinate({ x: event.clientX, y: event.clientY })
    : { x: 100, y: 100 }
  let index = 0
  for (const file of files.slice(0, 6)) {
    try {
      const asset = await assetApi.upload(file, projectId.value ?? undefined)
      const kind = asset.type === 'VIDEO' ? 'VIDEO' : asset.type === 'AUDIO' ? 'AUDIO' : 'IMAGE'
      const newId = addNode(
        kind,
        { url: asset.url, assetId: asset.id, title: asset.name, uploaded: true },
        { x: point.x + index * 40, y: point.y + index * 40 }
      )
      fitNodeToMedia(newId)
      index += 1
    } catch (e) {
      notifyError(apiErrorMessage(e))
    }
  }
  if (index > 0) {
    ElMessage.success(`已导入 ${index} 个素材`)
  }
}


function clearAsset(nodeId: string) {
  const node = findNode(nodeId)
  if (!node) {
    return
  }
  node.data.url = ''
  node.data.assetId = null
  node.data.versions = []
  node.data.versionIndex = 0
  delete node.data.mediaSize
  commit()
}

/** MIME -> 常见扩展名；下载文件不该把 audio/mpeg 直接当后缀（.mpeg）。 */
function downloadExt(url: string, mime?: string) {
  const fromUrl = (url.split('?')[0].match(/\.([a-z0-9]{2,5})$/i) || [])[1]
  const map: Record<string, string> = {
    'audio/mpeg': 'mp3',
    'audio/mp3': 'mp3',
    'audio/wav': 'wav',
    'audio/x-wav': 'wav',
    'audio/aac': 'aac',
    'video/mp4': 'mp4',
    'video/quicktime': 'mov',
    'image/jpeg': 'jpg',
    'image/png': 'png',
    'image/webp': 'webp',
    'image/gif': 'gif'
  }
  return fromUrl || (mime ? map[mime.toLowerCase()] : '') || 'bin'
}

async function downloadNode(nodeId: string) {
  const node = findNode(nodeId)
  if (!node?.data.url) {
    return
  }
  const url = node.data.url as string
  // 文件名就用节点名，不再拼时间戳：用户按名字找文件，时间戳只会让名字变长
  const baseName = node.data.title || node.data.type.toLowerCase()
  const name = `${baseName}.${downloadExt(url)}`
  // 协同项目里节点地址是云端，但本地素材目录可能已经有副本：
  // 先问后端要本地地址，有就下载本地的（快、离线可用），没有才回云端取。
  let source = url
  if (/^https?:\/\//i.test(url)) {
    try {
      const copy = await assetApi.localCopy(url)
      if (copy?.url) {
        source = copy.url
      }
    } catch {
      // 查询失败就按云端下载
    }
  }
  // 同源 /files 素材：直接交给浏览器下载
  if (!/^https?:\/\//i.test(source)) {
    const link = document.createElement('a')
    link.href = source
    link.download = name
    document.body.appendChild(link)
    link.click()
    link.remove()
    notify(`已开始下载：${name}`, 'success')
    return
  }
  // 云端地址：浏览器会忽略跨域链接的 download 属性，改成先取回二进制再保存，
  // 这样点下载才真的会落盘；取不到（CORS/过期）时明确提示，不再静默打开新标签。
  try {
    const response = await fetch(source)
    if (!response.ok) {
      throw new Error(`HTTP ${response.status}`)
    }
    const blob = await response.blob()
    const ext = downloadExt(url, blob.type)
    const href = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = href
    link.download = `${baseName}.${ext}`
    document.body.appendChild(link)
    link.click()
    link.remove()
    setTimeout(() => URL.revokeObjectURL(href), 10000)
    notify(`已下载：${link.download}`, 'success')
  } catch (e) {
    notifyError(`下载失败：${apiErrorMessage(e)}。云端素材可以先点「存素材」转存到本地再下载`)
  }
}

function openAssetsForNode() {
  assetsVisible.value = true
  assetTab.value = 'canvas'
  loadAssets()
}

/* ---------- 节点产物预览 / 节点信息 ---------- */

const previewOpen = ref(false)
/** 预览里的 video 元素：截取关键帧要取当前播放时间。 */
const previewVideoRef = ref<HTMLVideoElement | null>(null)

/** 预览弹窗里：截取当前播放位置的关键帧。 */
async function previewExtractFrame() {
  const nodeId = previewNodeId.value
  if (!nodeId) {
    return
  }
  const time = previewVideoRef.value?.currentTime ?? 0
  previewOpen.value = false
  await extractFrameNode(nodeId, 'CURRENT', Math.max(0, time))
}
const infoOpen = ref(false)
const previewData = ref<CanvasNodeData | null>(null)
/** 预览是从哪个节点打开的：版本胶片条要用它回写节点（素材预览没有节点，为 null）。 */
const previewNodeId = ref<string | null>(null)
const infoData = ref<CanvasNodeData | null>(null)
const infoLinked = ref<MediaItem[]>([])

/** 预览缩放：双击节点图片进来是 1 倍（适应窗口），滚轮/按钮再往上放大。 */
const previewView = reactive({ scale: 1, x: 0, y: 0 })
const previewDragging = ref(false)
const previewStageRef = ref<HTMLElement | null>(null)
let previewDragStart = { x: 0, y: 0 }
let previewDragOrigin = { x: 0, y: 0 }

/** 以容器中心为基准做 translate(-50%,-50%) + 用户偏移 + 缩放。 */
const previewImageStyle = computed(() => ({
  transform: `translate(${previewView.x.toFixed(1)}px, ${previewView.y.toFixed(1)}px) scale(${previewView.scale})`
}))

function resetPreviewView() {
  previewView.scale = 1
  previewView.x = 0
  previewView.y = 0
  previewDragging.value = false
}

/** 以 (cx, cy)（相对容器中心）为锚点缩放，锚点下的像素保持不动。 */
function applyPreviewScale(next: number, cx = 0, cy = 0) {
  const clamped = Math.min(8, Math.max(1, next))
  const k = clamped / previewView.scale
  previewView.x += (cx - previewView.x) * (1 - k)
  previewView.y += (cy - previewView.y) * (1 - k)
  previewView.scale = clamped
  if (clamped <= 1.01) {
    previewView.x = 0
    previewView.y = 0
  }
}

function onPreviewWheel(event: WheelEvent) {
  if (previewData.value?.type !== 'IMAGE') {
    return
  }
  const stage = previewStageRef.value
  if (!stage) {
    return
  }
  const rect = stage.getBoundingClientRect()
  const cx = event.clientX - rect.left - rect.width / 2
  const cy = event.clientY - rect.top - rect.height / 2
  // 触控板捏合会带 ctrlKey，这里统一按 deltaY 缩放
  const factor = Math.exp(-event.deltaY * 0.0015)
  applyPreviewScale(previewView.scale * factor, cx, cy)
}

function zoomPreview(direction: number) {
  if (previewData.value?.type !== 'IMAGE') {
    return
  }
  applyPreviewScale(direction > 0 ? previewView.scale * 1.4 : previewView.scale / 1.4)
}

/** 双击在「适应窗口」与 2.5 倍之间切换。 */
function togglePreviewZoom() {
  if (previewData.value?.type !== 'IMAGE') {
    return
  }
  if (previewView.scale > 1.01) {
    resetPreviewView()
  } else {
    applyPreviewScale(2.5)
  }
}

function onPreviewPointerDown(event: PointerEvent) {
  if (previewData.value?.type !== 'IMAGE' || previewView.scale <= 1.01) {
    return
  }
  previewDragging.value = true
  previewDragStart = { x: event.clientX, y: event.clientY }
  previewDragOrigin = { x: previewView.x, y: previewView.y }
  ;(event.currentTarget as HTMLElement).setPointerCapture?.(event.pointerId)
}

function onPreviewPointerMove(event: PointerEvent) {
  if (!previewDragging.value) {
    return
  }
  previewView.x = previewDragOrigin.x + (event.clientX - previewDragStart.x)
  previewView.y = previewDragOrigin.y + (event.clientY - previewDragStart.y)
}

function onPreviewPointerUp(event: PointerEvent) {
  if (!previewDragging.value) {
    return
  }
  previewDragging.value = false
  try {
    ;(event.currentTarget as HTMLElement).releasePointerCapture?.(event.pointerId)
  } catch {
    // 指针已经释放，忽略
  }
}

/** 参考条里的图片点开放大：不依赖节点，直接给弹窗一份媒体描述。 */
function openMediaPreview(item: { id: string; type: string; url: string; name?: string }) {
  if (!item?.url) {
    return
  }
  // 预览弹窗只读这几个字段，其余按节点数据的空值补齐，免得模板里取到 undefined
  previewData.value = {
    type: item.type || 'IMAGE',
    url: item.url,
    title: item.name || '素材预览',
    status: 'IDLE',
    prompt: '',
    negativePrompt: '',
    modelKey: '',
    versions: [],
    versionIndex: 0
  } as unknown as CanvasNodeData
  previewNodeId.value = null
  resetPreviewView()
  previewOpen.value = true
}

function openPreview(nodeId: string) {
  const node = findNode(nodeId)
  if (!node) {
    return
  }
  previewData.value = node.data
  previewNodeId.value = nodeId
  resetPreviewView()
  previewOpen.value = true
}

/** 预览底部的版本列表：只有图片/视频/音频节点才有「多版本」概念。 */
const previewVersions = computed<MediaVersion[]>(() => {
  const data = previewData.value
  if (!data || !VERSIONED_TYPES.has(String(data.type))) {
    return []
  }
  return (data.versions ?? []) as MediaVersion[]
})

const previewVersionIndex = computed(() => {
  const list = previewVersions.value
  if (!list.length) {
    return 0
  }
  const raw = Number(previewData.value?.versionIndex)
  return Number.isInteger(raw) && raw >= 0 && raw < list.length ? raw : list.length - 1
})

/** 切到某一版：和大图预览共享同一个节点数据，切换后卡片也跟着变。 */
function pickPreviewVersion(index: number) {
  const node = previewNodeId.value ? findNode(previewNodeId.value) : null
  const data = node?.data ?? previewData.value
  const versions = (data?.versions ?? []) as MediaVersion[]
  const target = versions[index]
  if (!data || !target || index === previewVersionIndex.value) {
    return
  }
  data.versionIndex = index
  data.url = target.url
  data.assetId = target.assetId
  delete data.mediaSize
  resetPreviewView()
  if (node) {
    void fitNodeToMedia(node.id)
    commit()
  }
}

/**
 * 把某一版移出节点（图片/视频/音频通用）。
 * 至少留一版；删的是当前版就落到同位置或最后一版，卡片与大图一起换过去。
 */
function removePreviewVersion(index: number) {
  const node = previewNodeId.value ? findNode(previewNodeId.value) : null
  if (!node) {
    return
  }
  const data = node.data
  const versions = (data.versions ?? []) as MediaVersion[]
  if (versions.length <= 1 || index < 0 || index >= versions.length) {
    return
  }
  const current = previewVersionIndex.value
  versions.splice(index, 1)
  const next = index < current ? current - 1 : index === current ? Math.min(index, versions.length - 1) : current
  data.versionIndex = next
  data.url = versions[next].url
  data.assetId = versions[next].assetId
  delete data.mediaSize
  resetPreviewView()
  void fitNodeToMedia(node.id)
  commit()
  notify(`已把第 ${index + 1} 版移出节点（素材库里还在）`, 'info')
}

function openInfo(nodeId: string) {
  const node = findNode(nodeId)
  if (!node) {
    return
  }
  // 复制一份静态快照，避免弹窗打开后节点变化导致内容跳动。
  infoData.value = JSON.parse(JSON.stringify(node.data)) as CanvasNodeData
  // 同时把连进这个节点的上游素材一起记下来，信息面板里能看到关联资产
  infoLinked.value = edges.value
    .filter((edge) => edge.target === nodeId)
    .map((edge) => nodes.value.find((item) => item.id === edge.source))
    .filter(
      (item): item is NonNullable<typeof item> =>
        !!item && ['IMAGE', 'VIDEO', 'AUDIO'].includes(item.data?.type) && !!item.data?.url
    )
    .map((item) => ({
      id: item.id,
      type: item.data.type as string,
      url: item.data.url as string,
      title: (item.data.title as string) || ''
    }))
  infoOpen.value = true
}

const extractingAudio = ref(false)

/** 音视频分离：把视频节点的音轨提取成独立的音频节点，放到视频节点右侧。 */
async function extractAudioNode(nodeId: string) {
  if (extractingAudio.value) {
    return
  }
  const node = findNode(nodeId)
  if (!node || !node.data.url) {
    ElMessage.warning('这个视频还没有产物，无法提取音频')
    return
  }
  extractingAudio.value = true
  beginBusy(nodeId, '提取音频')
  try {
    const asset = await assetApi.extractAudio(
      node.data.url,
      (node.data.title as string) || '视频音频'
    )
    const spec = specOf('AUDIO')
    const videoW = Number(String((node.style as Record<string, unknown> | undefined)?.width ?? '').replace('px', '')) || spec.size.width
    const pos = {
      x: (node.position?.x ?? 0) + videoW + 40,
      y: node.position?.y ?? 0
    }
    const audioId = addNode('AUDIO', {
      title: `${(node.data.title as string) || '视频'} · 音频`,
      url: asset.url,
      assetId: asset.id,
      status: 'DONE',
      // 分离出的成品音频：选中时不要再弹提示词条
      extracted: true
    }, pos)
    // 提取出的音轨属于这个视频的产物，补一条 视频 → 音频 的关联线。
    connectNodes(nodeId, audioId)
    ElMessage.success('音频已提取，已放到画布并连接视频节点')
  } catch (e) {
    notifyError(apiErrorMessage(e))
  } finally {
    extractingAudio.value = false
    endBusy(nodeId)
  }
}

/** 超分模型：当前按名称识别（auto-hd / upscale / hd），以后接入新超分模型也会自动出现。 */
function isUpscaleModel(item: { modelKey?: string }) {
  const key = String(item.modelKey ?? '').toLowerCase()
  return key.includes('auto-hd') || key.includes('upscale') || key.endsWith('-hd')
}

function upscaleModelPool() {
  return (models.value['VIDEO'] ?? []).filter((item) => isUpscaleModel(item))
}

/** 从视频节点派生一个超分节点：尺寸跟源视频一致，自动连线，选中新节点。 */
function createUpscaleNode(videoId: string) {
  const source = findNode(videoId)
  if (!source || source.data.type !== 'VIDEO' || !source.data.url) {
    ElMessage.warning('先给这个视频生成或上传产物，再超分')
    return
  }
  const size = nodeSize(source)
  const id = addNode('UPSCALE', {
    title: `${(source.data.title as string) || '视频'} · 超分`,
    quality: '1080P',
    status: 'IDLE'
  }, { x: absPos(source).x + size.width + 48, y: absPos(source).y }, size)
  connectNodes(videoId, id)
  selectedIds.value = [id]
  notify('已创建超分节点：选分辨率后点「开始超分」', 'success')
}

/** 执行超分：上游视频作为参考视频，模型走 DMC 的 auto-hd（/hd/tasks）。 */
async function runUpscale(nodeId: string) {
  const node = findNode(nodeId)
  if (!node || node.data.type !== 'UPSCALE') {
    return
  }
  const upstream = directUpstreamNodes(nodeId).find((item) => item.data.type === 'VIDEO' && item.data.url)
  if (!upstream) {
    ElMessage.warning('先把一个视频节点连到这个超分节点')
    return
  }
  // 超分模型实时查一次：节点刚创建时缓存可能还没加载完，避免误报「没有超分模型」
  let pool = upscaleModelPool()
  if (!pool.length) {
    try {
      models.value['VIDEO'] = await modelApi.models('VIDEO')
      pool = upscaleModelPool()
    } catch {
      // 查询失败就沿用已有缓存
    }
  }
  if (!pool.length) {
    ElMessage.warning('先配置超分模型：在「设置 → 模型服务」里添加 auto-hd 等超分模型并启用')
    return
  }
  // 节点上选过就用它，没选/失效就用第一个可用超分模型
  const model = pool.find((item) => item.modelKey === node.data.modelKey) ?? pool[0]
  node.data.modelKey = model.modelKey
  const resolution = String(node.data.quality || '1080P')
  node.data.status = 'RUNNING'
  node.data.progress = 6
  node.data.error = ''
  node.data.jobId = null
  commit()
  try {
    const job = await jobApi.create({
      capability: 'VIDEO',
      channelId: model.channelId,
      modelKey: model.modelKey,
      prompt: '',
      params: {
        quality: resolution,
        count: 1,
        negativePrompt: '',
        referenceMode: 'all',
        references: [
          { url: upstream.data.url as string, type: 'VIDEO', name: (upstream.data.title as string) || upstream.id }
        ],
        duration: '5',
        resolution: resolution.toLowerCase()
      },
      projectId: projectId.value,
      canvasId: canvasId.value,
      nodeKey: node.id
    })
    node.data.jobId = job.id
    touch()
    upsertJob(job)
    pollJob(job.id, node.id)
  } catch (e) {
    node.data.status = 'ERROR'
    node.data.error = apiErrorMessage(e)
    notifyError(apiErrorMessage(e))
    commit()
  }
}

const extractingFrame = ref(false)
const FRAME_LABELS: Record<'CURRENT' | 'FIRST' | 'LAST', string> = {
  CURRENT: '当前帧',
  FIRST: '首帧',
  LAST: '尾帧'
}

/** 视频关键帧截取：生成图片节点，并补一条 视频 → 图片 的关联线。 */
async function extractFrameNode(nodeId: string, mode: 'CURRENT' | 'FIRST' | 'LAST', time?: number) {
  if (extractingFrame.value) {
    return
  }
  const node = findNode(nodeId)
  if (!node || !node.data.url) {
    ElMessage.warning('这个视频还没有产物，无法截取关键帧')
    return
  }
  extractingFrame.value = true
  beginBusy(nodeId, mode === 'CURRENT' ? '截取当前帧' : '截取关键帧')
  try {
    const title = (node.data.title as string) || '视频'
    // 预览里截取的是「当前播放到的那一帧」：名称带上时间，方便区分
    const label = mode === 'CURRENT' && Number.isFinite(time)
      ? `当前帧 ${formatClock(Math.max(0, time as number))}`
      : FRAME_LABELS[mode]
    const asset = await assetApi.extractFrame(node.data.url, `${title} · ${label}`, mode, time)
    const videoSpec = specOf('VIDEO')
    const imageSpec = specOf('IMAGE')
    const videoW = Number(String((node.style as Record<string, unknown> | undefined)?.width ?? '').replace('px', '')) || videoSpec.size.width
    const videoH = Number(String((node.style as Record<string, unknown> | undefined)?.height ?? '').replace('px', '')) || videoSpec.size.height
    const childCount = edges.value.filter((edge) => edge.source === nodeId).length
    const pos = {
      x: (node.position?.x ?? 0) + videoW + 40 + imageSpec.size.width / 2,
      y: (node.position?.y ?? 0) + videoH + 20 + childCount * 60 + imageSpec.size.height / 2
    }
    const imageId = addNode('IMAGE', {
      title: `${title} · ${label}`,
      url: asset.url,
      assetId: asset.id,
      status: 'DONE'
    }, pos)
    connectNodes(nodeId, imageId)
    fitNodeToMedia(imageId)
    ElMessage.success(`${label}已截取，已放到画布并连接视频节点`)
  } catch (e) {
    notifyError(apiErrorMessage(e))
  } finally {
    extractingFrame.value = false
    endBusy(nodeId)
  }
}

/* ---------- 截取（按时间区间裁剪音视频） ---------- */

const trimNodeId = ref<string | null>(null)
/** 3D 导演台浮层 */
const stage3dOpen = ref(false)
/** 打开导演台的来源节点（分镜参考） */
const stage3dNodeId = ref<string | null>(null)
const trimming = ref(false)

const trimNode = computed<Node | null>(() => {
  if (!trimNodeId.value) {
    return null
  }
  const node = nodes.value.find((item) => item.id === trimNodeId.value) ?? null
  if (!node || !node.data?.url) {
    return null
  }
  return node
})

const TRIM_BAR_WIDTH = 520

/** 截取浮条贴在节点下边缘居中；超出视口时贴边收进来。 */
const trimBarBox = computed(() => {
  const node = trimNode.value
  if (!node) {
    return null
  }
  const style = (node.style ?? {}) as Record<string, unknown>
  const width = Number.parseFloat(String(style.width ?? '')) || specOf(node.data.type).size.width
  const height = Number.parseFloat(String(style.height ?? '')) || specOf(node.data.type).size.height
  const scale = vp.value.zoom || 1
  const viewportWidth = window.innerWidth
  const viewportHeight = window.innerHeight
  const trimPos = absPos(node)
  const nodeBottom = vp.value.y + (trimPos.y + height) * scale
  let left = vp.value.x + (trimPos.x + width / 2) * scale - TRIM_BAR_WIDTH / 2
  left = Math.min(Math.max(12, left), Math.max(12, viewportWidth - TRIM_BAR_WIDTH - 12))
  const top = Math.min(Math.max(12, nodeBottom + 12), Math.max(12, viewportHeight - 64))
  return { left: Math.round(left), top: Math.round(top), width: TRIM_BAR_WIDTH }
})

function openTrim(nodeId: string) {
  const node = findNode(nodeId)
  if (!node || !node.data.url) {
    ElMessage.warning('这个节点还没有产物，无法截取')
    return
  }
  if (node.data.type !== 'VIDEO' && node.data.type !== 'AUDIO') {
    ElMessage.warning('只有音频/视频节点支持截取')
    return
  }
  trimNodeId.value = nodeId
}

function closeTrim() {
  trimNodeId.value = null
}

/** 截取成功后生成同类型节点，放到原节点右侧并连线。 */
async function applyTrim(start: number, end: number) {
  const node = trimNode.value
  if (!node || trimming.value) {
    return
  }
  const type = node.data.type === 'AUDIO' ? 'AUDIO' : 'VIDEO'
  trimming.value = true
  beginBusy(node.id, type === 'AUDIO' ? '音频截取' : '视频截取')
  try {
    const title = String(node.data.title || (type === 'AUDIO' ? '音频' : '视频'))
    const range = `${formatClock(start)}-${formatClock(end)}`
    const asset = await assetApi.trim(node.data.url, start, end, type, `${title} · 截取 ${range}`)
    const spec = specOf(type)
    const style = (node.style ?? {}) as Record<string, unknown>
    const nodeW = Number.parseFloat(String(style.width ?? '')) || spec.size.width
    const nodeH = Number.parseFloat(String(style.height ?? '')) || spec.size.height
    const childCount = edges.value.filter((edge) => edge.source === node.id).length
    const pos = {
      x: (node.position?.x ?? 0) + nodeW + 40 + spec.size.width / 2,
      y: (node.position?.y ?? 0) + nodeH + 20 + childCount * 60 + spec.size.height / 2
    }
    const newId = addNode(type, {
      title: `${title} · 截取 ${range}`,
      url: asset.url,
      assetId: asset.id,
      status: 'DONE',
      // 截取出来的是成品片段：选中时不要再弹提示词条
      trimmed: true
    }, pos)
    connectNodes(node.id, newId)
    fitNodeToMedia(newId)
    ElMessage.success('已截取，新片段已放到画布并连接原节点')
    closeTrim()
  } catch (e) {
    notifyError(apiErrorMessage(e))
  } finally {
    trimming.value = false
    endBusy(node.id)
  }
}

/** 秒 → mm:ss，用于片段标题。 */
function formatClock(seconds: number) {
  const total = Math.max(0, Math.round(seconds))
  const m = String(Math.floor(total / 60)).padStart(2, '0')
  const s = String(total % 60).padStart(2, '0')
  return `${m}:${s}`
}

/** 选中别的节点 / 切换画布时收起截取浮条。 */
watch(
  selectedIds,
  (ids) => {
    collab?.presence(lastCursor, ids, true)
  },
  { deep: true }
)

watch(selectedIds, (ids) => {
  if (trimNodeId.value && !ids.includes(trimNodeId.value)) {
    trimNodeId.value = null
  }
})

/* ---------- Agent ---------- */

const agentOpen = ref(false)

/** 给助手看的画布快照：只带它决策需要的字段，提示词截断，避免整份图上传。 */
const agentSnapshot = computed(() => ({
  nodes: nodes.value.slice(0, 120).map((node) => {
    const spec = specOf(node.data.type)
    const style = node.style as Record<string, unknown> | undefined
    return {
      id: node.id,
      type: node.data.type,
      title: node.data.title || '',
      prompt: String(node.data.prompt || node.data.text || '').slice(0, 1200),
      x: Math.round(node.position?.x ?? 0),
      y: Math.round(node.position?.y ?? 0),
      width: Number(String(style?.width ?? '').replace('px', '')) || spec.size.width,
      height: Number(String(style?.height ?? '').replace('px', '')) || spec.size.height,
      status: node.data.status,
      hasMedia: !!node.data.url
    }
  }),
  edges: edges.value.map((edge) => ({ id: edge.id, source: edge.source, target: edge.target })),
  selection: [...selectedIds.value]
}))

const agentModel = computed(() => {
  const pool = models.value.TEXT ?? []
  return (pool.find((item) => item.isDefault) ?? pool[0])?.displayName || ''
})

function toggleAgent() {
  agentOpen.value = !agentOpen.value
  if (agentOpen.value) {
    historyOpen.value = false
    addOpen.value = false
    appearanceOpen.value = false
    shortcutsOpen.value = false
  }
}

function idsOf(raw: unknown): string[] {
  return Array.isArray(raw) ? raw.map((item) => String(item)).filter(Boolean) : []
}

/** 助手一次加多个节点时，从画布右侧空位往下排，别叠成一坨。 */
let agentSlot = 0
let agentOrigin = { x: 120, y: 120 }
let agentCreated: string[] = []

function nodeBox(node: any) {
  const spec = specOf(node.data.type)
  const style = node.style as Record<string, unknown> | undefined
  return {
    x: node.position?.x ?? 0,
    y: node.position?.y ?? 0,
    w: Number(String(style?.width ?? '').replace('px', '')) || spec.size.width,
    h: Number(String(style?.height ?? '').replace('px', '')) || spec.size.height
  }
}

function beginAgentLayout() {
  agentSlot = 0
  agentCreated = []
  const rect = stageRef.value?.getBoundingClientRect()
  const view = getViewport()
  const zoom = view.zoom || 1
  if (!rect) {
    agentOrigin = { x: 120, y: 120 }
    return
  }
  // 落在当前视口里、Agent 面板左侧，用户不用再找新节点；坐标用屏幕点反算回画布。
  const rightScreenX = Math.max(260, rect.width - 400 - 28)
  const topScreenY = Math.max(100, rect.height * 0.18)
  agentOrigin = {
    x: (rightScreenX - view.x) / zoom,
    y: (topScreenY - view.y) / zoom
  }
}

/** 逐个执行助手给的动作；单个失败不中断，最后把结果回给对话面板。 */
async function runAgentActions(actions: AgentAction[], done: (summary: string, ok: boolean) => void) {
  if (!ensureEditable()) {
    done('只读权限，未执行', false)
    return
  }
  beginAgentLayout()
  const notes: string[] = []
  let failed = 0
  for (const action of actions) {
    try {
      const note = await applyAgentAction(action)
      if (note) {
        notes.push(note)
      }
    } catch (e) {
      failed++
      notes.push(`${ACTION_LABEL[action.action] ?? action.action}：${apiErrorMessage(e)}`)
    }
  }
  commit()
  touch()
  if (agentCreated.length > 1) {
    // 一次建多个时别停在被选中的最后一个上，否则提示词条会挡住刚建的节点。
    selectedIds.value = []
  }
  const ok = failed === 0
  if (!ok) {
    done(notes.join('；'), false)
    return
  }
  done(notes.length > 0 ? notes.join('；') : '画布已更新', true)
}

async function applyAgentAction(action: AgentAction): Promise<string> {
  switch (action.action) {
    case 'add_node': {
      const rawType = String(action.type ?? 'IMAGE').toUpperCase()
      const kind = isNodeKind(rawType) ? rawType : 'IMAGE'
      const spec = specOf(kind)
      const preset: Partial<CanvasNodeData> = {
        title: String(action.title ?? ''),
        prompt: String(action.prompt ?? '')
      }
      if (kind === 'TEXT' || kind === 'AUDIO') {
        preset.text = String(action.prompt ?? '')
      }
      const width = Number(action.width) || spec.size.width
      const height = Number(action.height) || spec.size.height
      // 助手给的是左上角坐标（它从快照里读的也是左上角），addNode 需要中心点。
      const hasPoint = typeof action.x === 'number' && typeof action.y === 'number'
      const spot = hasPoint
        ? { x: Number(action.x), y: Number(action.y) }
        : { x: agentOrigin.x - width, y: agentOrigin.y + agentSlot * (height + 52) }
      if (!hasPoint) {
        agentSlot++
      }
      const center = { x: spot.x + width / 2, y: spot.y + height / 2 }
      const id = addNode(kind, preset, center)
      agentCreated.push(id)
      if (typeof action.width === 'number' && typeof action.height === 'number') {
        resizeNode(id, width, height)
      }
      if (action.connectFrom) {
        connectNodes(String(action.connectFrom), id)
      }
      return `新建「${action.title || spec.label}」`
    }
    case 'update_node': {
      const node = findGraphNode(String(action.id))
      if (!node) {
        throw new Error('节点不存在')
      }
      const patch: Record<string, unknown> = {}
      if (action.title != null) {
        patch.title = String(action.title)
      }
      if (action.prompt != null) {
        patch.prompt = String(action.prompt)
        if (node.data.type === 'TEXT') {
          patch.text = String(action.prompt)
        }
      }
      if (action.text != null) {
        patch.text = String(action.text)
      }
      if (action.size != null) {
        patch.size = String(action.size)
      }
      if (action.duration != null) {
        patch.duration = String(action.duration)
      }
      updateNode(node.id, { data: { ...node.data, ...patch } } as never)
      return `修改「${node.data.title || specOf(node.data.type).label}」`
    }
    case 'delete_nodes': {
      const ids = idsOf(action.ids)
      if (ids.length === 0) {
        throw new Error('没有指定节点')
      }
      nodes.value = nodes.value.filter((node) => !ids.includes(node.id))
      edges.value = edges.value.filter((edge) => !ids.includes(edge.source) && !ids.includes(edge.target))
      selectedIds.value = selectedIds.value.filter((id) => !ids.includes(id))
      return `删除 ${ids.length} 个节点`
    }
    case 'connect_nodes': {
      const ok = connectNodes(String(action.sourceId), String(action.targetId))
      if (!ok) {
        throw new Error('这两个节点已经连过，或 id 无效')
      }
      return '已连线'
    }
    case 'disconnect_edges': {
      const ids = idsOf(action.ids)
      const before = edges.value.length
      edges.value = edges.value.filter((edge) => !ids.includes(edge.id))
      const removed = before - edges.value.length
      if (removed === 0) {
        throw new Error('没有找到这些连线')
      }
      return `断开 ${removed} 条连线`
    }
    case 'move_nodes': {
      const moves = Array.isArray(action.moves) ? (action.moves as Array<Record<string, unknown>>) : []
      let count = 0
      for (const move of moves) {
        const node = findGraphNode(String(move.id))
        if (!node || typeof move.x !== 'number' || typeof move.y !== 'number') {
          continue
        }
        updateNode(node.id, { position: { x: Number(move.x), y: Number(move.y) } })
        count++
      }
      if (count === 0) {
        throw new Error('没有可移动的节点')
      }
      return `移动 ${count} 个节点`
    }
    case 'duplicate_node': {
      const id = String(action.id)
      if (!findGraphNode(id)) {
        throw new Error('节点不存在')
      }
      duplicateNode(id)
      return '已复制节点'
    }
    case 'generate': {
      const ids = idsOf(action.ids).filter((id) => !!findGraphNode(id))
      if (ids.length === 0) {
        throw new Error('没有可生成的节点')
      }
      for (const id of ids) {
        await generate(id)
      }
      return `发起 ${ids.length} 个生成`
    }
    case 'save_to_assets': {
      const ids = idsOf(action.ids)
      let saved = 0
      for (const id of ids) {
        const node = findGraphNode(id)
        const url = node?.data?.url as string | undefined
        if (!url) {
          continue
        }
        await assetApi.importFromUrl(url, (node?.data?.title as string) || undefined)
        saved++
      }
      if (saved === 0) {
        throw new Error('这些节点还没有画面')
      }
      loadAssets()
      return `存入资产库 ${saved} 个`
    }
    case 'select_nodes': {
      const ids = idsOf(action.ids).filter((id) => !!findGraphNode(id))
      selectedIds.value = ids
      return `选中 ${ids.length} 个节点`
    }
    case 'focus_node': {
      const id = String(action.id)
      if (!findGraphNode(id)) {
        throw new Error('节点不存在')
      }
      focusNode(id)
      return '已定位节点'
    }
    default:
      throw new Error('暂不支持的动作')
  }
}

/* ---------- 素材抽屉 ---------- */

function openAssets() {
  assetsVisible.value = true
  assetTab.value = 'canvas'
  loadAssets()
}

function openLibrary() {
  assetTab.value = 'library'
  loadAssets()
}

/** 拉本项目所有画布的媒体节点，给 @ 引用用；失败不打扰。 */
async function loadProjectMedia() {
  if (!projectId.value) {
    return
  }
  try {
    projectMedia.value = await projectApi.media(projectId.value)
  } catch {
    projectMedia.value = []
  }
}

function loadAssets() {
  assetsLoading.value = true
  assetApi
    .list({ page: 1, size: 60 })
    .then((result) => (assets.value = result.records))
    .catch((e) => notifyError(apiErrorMessage(e)))
    .finally(() => (assetsLoading.value = false))
}

function mediaLabel(type: string) {
  return type === 'VIDEO' ? '视频' : type === 'AUDIO' ? '音频' : '图片'
}

function inLibrary(url: string) {
  return assetUrls.value.has(url)
}

function pickMedia(id: string) {
  selectedIds.value = [id]
}

function insertAsset(asset: AssetView) {
  insertMedia({ type: asset.type, url: asset.url, id: String(asset.id), title: asset.name })
}

function insertMedia(
  item: { type: string; url: string; id?: string; title?: string },
  center?: { x: number; y: number },
  uploaded = true
) {
  const kind = item.type === 'VIDEO' ? 'VIDEO' : item.type === 'AUDIO' ? 'AUDIO' : 'IMAGE'
  const assetId = item.id && /^\d+$/.test(item.id) ? Number(item.id) : undefined
  addNode(kind, { url: item.url, assetId, title: item.title || '', uploaded }, center)
  assetsVisible.value = false
  ElMessage.success('已插入画布')
}

async function onDrawerUpload(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  input.value = ''
  if (files.length === 0) {
    return
  }
  uploadingAsset.value = true
  let ok = 0
  for (const file of files) {
    try {
      await assetApi.upload(file)
      ok++
    } catch (e) {
      ElMessage.error(`${file.name}：${apiErrorMessage(e)}`)
    }
  }
  uploadingAsset.value = false
  if (ok > 0) {
    ElMessage.success(`已上传 ${ok} 个文件到资产库`)
    loadAssets()
  }
}

/* ---------- 素材右键菜单 ---------- */

function openAssetMenu(event: MouseEvent, kind: 'node' | 'asset', item: MediaItem) {
  assetMenu.value = {
    open: true,
    x: event.clientX,
    y: event.clientY,
    kind,
    id: item.id,
    type: item.type,
    url: item.url,
    title: item.title,
    assetId: item.assetId ?? null
  }
}

const assetMenuItems = computed<ContextItem[]>(() => {
  const item = assetMenu.value
  if (!item.open) {
    return []
  }
  if (item.kind === 'node') {
    const saved = item.assetId != null || inLibrary(item.url)
    return [
      {
        id: 'save',
        label: saved ? '已在资产库' : '上传至资产库',
        icon: FolderAdd,
        disabled: saved
      },
      { id: 'duplicate', label: '在画布中插入副本', icon: CopyDocument },
      { id: 'download', label: '下载到本地', icon: Download },
      { id: 'focus', label: '在画布中定位', icon: Aim }
    ]
  }
  return [
    { id: 'insert', label: '插入当前画布', icon: Plus },
    { id: 'remove', label: '从资产库删除', icon: Delete, danger: true }
  ]
})

async function runAssetMenu(command: string) {
  const item = { ...assetMenu.value }
  assetMenu.value.open = false
  if (!item.open) {
    return
  }
  if (item.kind === 'node') {
    if (command === 'save') {
      await uploadMediaToAssets(item)
    } else if (command === 'duplicate') {
      const source = findGraphNode(item.id)
      const spec = specOf(item.type)
      const box = source as unknown as { style?: Record<string, unknown> } | undefined
      const width = Number(String(box?.style?.width ?? '').replace('px', '')) || spec.size.width
      const height = Number(String(box?.style?.height ?? '').replace('px', '')) || spec.size.height
      const sourcePos = source ? absPos(source as unknown as Node) : null
      const center = sourcePos
        ? { x: sourcePos.x + width + 64 + spec.size.width / 2, y: sourcePos.y + height / 2 }
        : undefined
      // 副本继承源节点的来源标记：上传素材的副本仍不出提示词条，生成节点副本照常
      const srcUploaded = Boolean((source?.data as CanvasNodeData | undefined)?.uploaded)
      insertMedia(item, center, srcUploaded)
    } else if (command === 'download') {
      downloadNode(item.id)
    } else if (command === 'focus') {
      selectedIds.value = [item.id]
      focusNode(item.id)
    }
    return
  }
  if (command === 'insert') {
    insertMedia(item)
  } else if (command === 'remove') {
    await removeAsset(Number(item.id))
  }
}

async function uploadMediaToAssets(item: { id?: string; url: string; title: string }) {
  try {
    const asset = await assetApi.importFromUrl(item.url, item.title || undefined)
    // 回填关联资产 id，抽屉里的「已入库」和节点都能立刻显示这层关联
    const node = item.id ? findNode(item.id) : null
    if (node) {
      node.data.assetId = asset.id
      const versions = (node.data.versions ?? []) as Array<{ url: string; assetId: number | null }>
      const at = versions.findIndex((v) => v.url === item.url)
      if (at >= 0) {
        versions[at] = { ...versions[at], assetId: asset.id }
      }
      commit()
    }
    ElMessage.success('已上传至资产库，所有项目都能用')
    loadAssets()
  } catch (e) {
    notifyError(apiErrorMessage(e))
  }
}

async function removeAsset(id: number) {
  try {
    await ElMessageBox.confirm('从资产库删除这份素材？画布上已引用的画面不受影响。', '删除资产', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await assetApi.remove(id)
    ElMessage.success('已删除')
    loadAssets()
  } catch (e) {
    notifyError(apiErrorMessage(e))
  }
}

/* ---------- 云端历史版本（找回被删 / 被覆盖的画布） ---------- */

const versionsOpen = ref(false)
const versionsLoading = ref(false)
const versions = ref<CanvasVersionBrief[]>([])
const pickedVersion = ref<number | null>(null)
const restoring = ref(false)
/** 历史版本列表分页：云端默认保留最近 200 版，一页 10 版往回翻。 */
const VERSION_PAGE_SIZE = 10
const versionPage = ref(1)
const versionTotal = ref(0)
/** 云端同步状态：云端最新 / 本地基础，用来提示已同步 / 云端有更新 / 分叉 */
const syncStatus = ref<{
  cloudLatest?: number | null
  cloudLatestAt?: string | null
  cloudNodeCount?: number
  localBase?: number
  localNodeCount?: number
  cloudOnly?: number
  localOnly?: number
  diverged?: boolean
  /** 云端最新一版与本地内容的规范化指纹是否不同（真实改动判据，不依赖版本号） */
  contentDiffers?: boolean
  /** 本地是否有还没推上去的改动 */
  localDirty?: boolean
  localFingerprint?: string | null
  cloudFingerprint?: string | null
  cloudError?: string | null
} | null>(null)
const syncBusy = ref(false)

const syncStateText = computed(() => {
  const s = syncStatus.value
  if (!s) {
    return ''
  }
  if (s.cloudError) {
    return '云端暂不可达'
  }
  if (s.cloudLatest == null) {
    return '云端还没有快照'
  }
  if (s.diverged) {
    return '分叉：云端和本地都有新内容'
  }
  if ((s.localOnly ?? 0) > 0) {
    return '本地有新内容待推'
  }
  if ((s.cloudOnly ?? 0) > 0) {
    return '云端有新内容'
  }
  return '已同步'
})

async function loadSyncStatus() {
  try {
    syncStatus.value = await desktopApi.cloudSyncStatus(canvasId.value)
  } catch {
    syncStatus.value = null
  }
}

async function openVersions() {
  versionsOpen.value = true
  pickedVersion.value = null
  versions.value = []
  versionTotal.value = 0
  versionPage.value = 1
  versionsLoading.value = true
  loadSyncStatus()
  try {
    await loadVersionPage(1)
  } finally {
    versionsLoading.value = false
  }
}

/**
 * 取某一页历史版本。
 *
 * <p>分页接口是后加的：老后端没有 /versions/page，调用会 404，
 * 这里回退到一次取最近 20 版并当作单页展示，避免升级不同步时版本面板直接空白。
 */
async function loadVersionPage(page: number) {
  versionsLoading.value = true
  try {
    const result = await desktopApi.cloudCanvasVersionsPage(
      canvasId.value,
      Math.max(1, page),
      VERSION_PAGE_SIZE
    )
    versions.value = result.records ?? []
    versionTotal.value = result.total ?? versions.value.length
    versionPage.value = result.page ?? page
  } catch (e) {
    try {
      const list = await desktopApi.cloudCanvasVersions(canvasId.value)
      versions.value = list ?? []
      versionTotal.value = versions.value.length
      versionPage.value = 1
    } catch (fallbackError) {
      notifyError(apiErrorMessage(fallbackError))
      versions.value = []
      versionTotal.value = 0
    }
    console.warn('分页读取云端历史版本失败，已回退整页读取', e)
  } finally {
    versionsLoading.value = false
  }
}

function onVersionPageChange(page: number) {
  pickedVersion.value = null
  void loadVersionPage(page)
}



function formatBytes(bytes?: number | null) {
  const value = bytes ?? 0
  if (value <= 0) {
    return '0 B'
  }
  const units = ['B', 'KB', 'MB', 'GB']
  let size = value
  let index = 0
  while (size >= 1024 && index < units.length - 1) {
    size /= 1024
    index++
  }
  return `${size.toFixed(index === 0 ? 0 : 1)} ${units[index]}`
}

function formatVersionTime(value?: string | null) {
  return value ? dayjs(value).format('MM-DD HH:mm:ss') : '—'
}

async function restoreVersion() {
  if (!pickedVersion.value || restoring.value) {
    return
  }
  try {
    await ElMessageBox.confirm(
      `用第 ${pickedVersion.value} 版覆盖当前画布？当前内容会先备份一版到云端。`,
      '恢复历史版本',
      { type: 'warning', confirmButtonText: '恢复', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  restoring.value = true
  try {
    const result = await desktopApi.cloudRestoreCanvas(canvasId.value, pickedVersion.value)
    versionsOpen.value = false
    ElMessage.success(`已恢复到第 ${result.restoredVersion} 版（${result.nodeCount} 个节点）`)
    await load()
  } catch (e) {
    notifyError(apiErrorMessage(e))
  } finally {
    restoring.value = false
  }
}

/* ---------- 生成历史 ---------- */

function toggleHistory() {
  historyOpen.value = !historyOpen.value
  if (historyOpen.value) {
    agentOpen.value = false
    loadJobs()
  }
}

function openHistory() {
  historyOpen.value = true
  agentOpen.value = false
  loadJobs()
}

function loadJobs() {
  jobApi
    .list({ canvasId: canvasId.value, page: 1, size: 50 })
    .then((result) => {
      // 胶囊里每条任务带上节点名，避免只看到提示词不知道是哪一镜
      const titles = new Map(nodes.value.map((node) => [node.id, String(node.data?.title ?? '')]))
      canvasJobs.value = result.records.map((job) => ({
        ...job,
        nodeTitle: titles.get(job.nodeKey ?? '') || undefined
      }))
    })
    .catch((e) => notifyError(apiErrorMessage(e)))
}

/** 任务胶囊里的「清除」：删掉已完成/失败/取消的任务记录，进行中的保留。 */
async function clearFinishedJobs() {
  const clearable = canvasJobs.value.filter((job) =>
    ['SUCCEEDED', 'FAILED', 'CANCELED'].includes(job.status)
  )
  if (!clearable.length) {
    notify('没有可清除的已完成任务', 'info')
    return
  }
  try {
    await ElMessageBox.confirm(
      `从画布任务列表清除 ${clearable.length} 条已完成/失败任务？任务中心仍可查看，生成结果和画布节点不受影响。`,
      '清除任务',
      { type: 'warning', confirmButtonText: '清除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    const result = await jobApi.clearFinished(canvasId.value)
    canvasJobs.value = canvasJobs.value.filter(
      (job) => !['SUCCEEDED', 'FAILED', 'CANCELED'].includes(job.status)
    )
    notify(`已从画布任务列表清除 ${result.removed} 条任务（任务中心仍可查看）`, 'success')
  } catch (e) {
    notifyError(apiErrorMessage(e))
  }
}

/** 新提交 / 轮询到新状态时同步右上角任务胶囊（同一任务按 id 覆盖）。 */
function upsertJob(job: JobView) {
  const index = canvasJobs.value.findIndex((item) => item.id === job.id)
  if (index >= 0) {
    canvasJobs.value.splice(index, 1, job)
  } else {
    canvasJobs.value.unshift(job)
  }
}

function insertJob(job: JobView) {
  if (!ensureEditable()) {
    return
  }
  if (!job.resultAssetUrl) {
    notify('这条记录没有可复用的产物', 'info')
    return
  }
  const kind = job.capability === 'VIDEO' ? 'VIDEO' : job.capability === 'AUDIO' ? 'AUDIO' : 'IMAGE'
  addNode(kind, {
    url: job.resultAssetUrl,
    assetId: job.resultAssetId ?? null,
    title: job.prompt?.slice(0, 24) || '生成结果',
    prompt: job.prompt ?? ''
  })
  historyOpen.value = false
  ElMessage.success('已插回画布')
}

/* ---------- 面板与菜单 ---------- */

function toggleAdd() {
  addOpen.value = !addOpen.value
  appearanceOpen.value = false
  shortcutsOpen.value = false
}

function toggleAppearance() {
  appearanceOpen.value = !appearanceOpen.value
  addOpen.value = false
  shortcutsOpen.value = false
}

function toggleShortcuts() {
  shortcutsOpen.value = !shortcutsOpen.value
  addOpen.value = false
  appearanceOpen.value = false
}

function closePanels() {
  menu.value.open = false
}

function closeFloating(event: PointerEvent) {
  const target = event.target as HTMLElement | null
  if (!target) {
    return
  }
  if (
    target.closest('.dock-slot') ||
    target.closest('.cv-node') ||
    target.closest('.topbar') ||
    target.closest('.context-menu') ||
    target.closest('.prompt-bar')
  ) {
    return
  }
  addOpen.value = false
  appearanceOpen.value = false
  shortcutsOpen.value = false
  menu.value.open = false
  connectMenu.value.open = false
}

function onNodeContextMenu(payload: { event: MouseEvent | TouchEvent; node: Node }) {
  const event = payload.event as MouseEvent
  event.preventDefault()
  // 右键只是选一下目标节点给菜单用，不要连带把提示词条弹出来。
  promptBarMuted.value = true
  // 右键落在已选中的节点上时要保留整个选区：多选后右键是为了一整套批量操作，
  // 不能一右键就把选区缩成单选（原来就是这样，导致多选后没有「删除选中的」）。
  if (!selectedIds.value.includes(payload.node.id)) {
    selectedIds.value = [payload.node.id]
  }
  menu.value = {
    open: true,
    x: event.clientX,
    y: event.clientY,
    nodeId: payload.node.id,
    point: screenToFlowCoordinate({ x: event.clientX, y: event.clientY })
  }
}

/**
 * 提示词条的"临时静音"在真正点击时解除，而不是按下鼠标时。
 *
 * 按下就解除会出现闪现：pointerdown → 提示词条弹出 → 开始拖动 → 立刻隐藏。
 * 这里按下只记锚点，松手时再看这一下是不是「没移动的点击」；
 * 拖动过（或位移超过阈值）就继续保持静音。
 */
let promptUnmuteAnchor: { x: number; y: number } | null = null
/** 本次按下期间是否发生过节点拖动（整组拖回原点也算拖过） */
let promptBarDragDirty = false

function onPointerDownUnmutePromptBar(event: PointerEvent) {
  if (event.button !== 0) {
    promptUnmuteAnchor = null
    return
  }
  const target = event.target as HTMLElement | null
  if (target?.closest?.('.context-menu, .model-pop, .cfg-pop, .pb-mention')) {
    promptUnmuteAnchor = null
    return
  }
  promptBarDragDirty = false
  promptUnmuteAnchor = { x: event.clientX, y: event.clientY }
}

function onPointerUpUnmutePromptBar(event: PointerEvent) {
  const anchor = promptUnmuteAnchor
  promptUnmuteAnchor = null
  if (!anchor || event.button !== 0) {
    return
  }
  const dragged = promptBarDragDirty || nodeDragging.value
  promptBarDragDirty = false
  if (dragged) {
    return
  }
  // 位移超过 4px 当成拖动：鼠标抖动不算拖，但也别把拖动误判成点击
  if (Math.abs(event.clientX - anchor.x) > 4 || Math.abs(event.clientY - anchor.y) > 4) {
    return
  }
  promptBarMuted.value = false
}

/** 鼠标位置命中的节点 key（按 DOM 层叠顺序从后往前找，后面的节点压在上面）。 */
function nodeKeyAtPoint(x: number, y: number): string | null {
  const elements = document.querySelectorAll<HTMLElement>('.vue-flow__node')
  for (let i = elements.length - 1; i >= 0; i--) {
    const rect = elements[i].getBoundingClientRect()
    if (x >= rect.left && x <= rect.right && y >= rect.top && y <= rect.bottom) {
      return elements[i].getAttribute('data-id')
    }
  }
  return null
}

/**
 * 框选之后，`.vue-flow__nodesselection-rect` 会盖在选区上方（它是「拖动整组」的抓手），
 * 右键就落在它身上，Vue Flow 的 node-context-menu 永远收不到——表现就是「框选一堆节点
 * 再右键，菜单不出来，更没有删除」。这里在捕获阶段兜住：自己算命中节点，按节点菜单处理。
 */
function onStageContextMenuCapture(event: MouseEvent) {
  const target = event.target as HTMLElement | null
  if (!target?.classList?.contains('vue-flow__nodesselection-rect')) {
    return
  }
  event.preventDefault()
  event.stopPropagation()
  const key = nodeKeyAtPoint(event.clientX, event.clientY)
  const node = key ? findNode(key) : null
  if (node) {
    onNodeContextMenu({ event, node: node as unknown as Node })
    return
  }
  onPaneContextMenu(event)
}

function onPaneContextMenu(event: MouseEvent) {
  event.preventDefault()
  // 右键落在节点上时 Vue Flow 可能同时发 node-context-menu 和 pane-context-menu，
  // 后者会把刚选中的节点清掉（菜单还在，删除却只删了一个）。用坐标命中兜住，
  // 因为 pane 事件里的 target 不一定还是节点内的元素。
  if (nodeKeyAtPoint(event.clientX, event.clientY)) {
    return
  }
  selectedIds.value = []
  menu.value = {
    open: true,
    x: event.clientX,
    y: event.clientY,
    nodeId: null,
    point: screenToFlowCoordinate({ x: event.clientX, y: event.clientY })
  }
}

function runMenuCommand(id: string) {
  const nodeId = menu.value.nodeId
  const point = menu.value.point
  menu.value.open = false
  if (id.startsWith('add-')) {
    const kind = id.slice(4)
    if (kind === 'director') {
      // 导演台是画布节点：新建一个并直接打开编辑
      const newId = addNode('STAGE3D', {}, point)
      stage3dNodeId.value = newId
      stage3dOpen.value = true
      return
    }
    addNode(kind, {}, point)
    return
  }
  // 右键落在多选里时，复制 / 下载 / 删除都按整批执行（与菜单文案一致）
  const batch = !!nodeId && selectedIds.value.length > 1 && selectedIds.value.includes(nodeId)
  switch (id) {
    case 'generate':
      if (nodeId) {
        generate(nodeId)
      }
      break
    case 'duplicate':
      if (batch) {
        duplicateSelection()
      } else if (nodeId) {
        duplicateNode(nodeId)
      }
      break
    case 'copy':
      copySelection()
      break
    case 'paste':
      pasteClipboard()
      break
    case 'copy-prompt': {
      const node = nodeId ? findNode(nodeId) : null
      if (node?.data.prompt) {
        navigator.clipboard?.writeText(node.data.prompt)
        notify('提示词已复制', 'success')
      }
      break
    }
    case 'download':
      if (batch) {
        downloadSelection()
      } else if (nodeId) {
        downloadNode(nodeId)
      }
      break
    case 'delete':
      if (batch) {
        deleteSelection()
      } else if (nodeId) {
        removeNode(nodeId)
      }
      break
    case 'upload':
      triggerUpload()
      break
    case 'history':
      toggleHistory()
      break
    case 'assets':
      openAssets()
      break
    case 'select-all':
      selectAll()
      break
    case 'fit':
      fitAll()
      break
    case 'search':
      toggleSearch()
      break
    default:
      break
  }
}

/* ---------- 视图 ---------- */

function fitAll() {
  fitView({ padding: 0.15, duration: 280 })
}

function resetZoom() {
  const viewport = getViewport()
  setViewport({ x: viewport.x, y: viewport.y, zoom: 1 }, { duration: 180 })
}

function miniMapColor(node: Node) {
  return COLOR_FOR_TYPE[node.data?.type] ?? '#6b7280'
}

function colorOf(type: string) {
  return COLOR_FOR_TYPE[type] ?? '#6b7280'
}

function focusNode(nodeId: string) {
  const node = findNode(nodeId)
  if (!node) {
    return
  }
  const size = nodeSize(node)
  const pos = absPos(node)
  setCenter(pos.x + size.width / 2, pos.y + size.height / 2, { zoom: 1, duration: 400 })
  selectedIds.value = [nodeId]
  searchOpen.value = false
  searchQuery.value = ''
}

/* ---------- 剧集工作台（/studio/:canvasId）：七步引导，复用画布既有函数 ---------- */

/** 引导卡里的多行输入框跟着内容长高：换来行之后能立刻看到，不用手动拖。 */
function autosizeStudioText(event: Event) {
  const el = event.target as HTMLTextAreaElement | null
  if (!el) {
    return
  }
  el.style.height = 'auto'
  el.style.height = `${Math.max(el.scrollHeight, 46)}px`
}

/** 路由决定外壳：/studio 是工作台，/canvas 是纯画布；同一组件、同一份数据，切换不重载。 */
const studioMode = computed(() => route.name === 'studio')

/**
 * 技能 §10 是「选档」：10—15 秒 / 24—30 秒 / 40—45 秒。
 * 工作台不替用户默认：点生成时弹窗问，选了才写进提示词。
 */
const studioShotBand = ref<'' | '10-15' | '24-30' | '40-45'>('')
/** 第 4 步：每集参考时长（秒），默认 70；提交时只是参考，不固定死。 */
const studioEpisodeSeconds = ref('70')
/** 档位询问弹窗；选择/取消都会 resolve 同一个等待中的生成动作。 */
const studioBandAskOpen = ref(false)
let bandAskResolve: ((band: '10-15' | '24-30' | '40-45' | '') => void) | null = null

/** 剧本按「第 N 集 / 第 N 场」切出来的每一段；没有标记就整本当一段。 */
const studioChunks = computed<ScriptChunk[]>(() => {
  const text = String(studioNode('script')?.data?.text ?? '').trim()
  if (!text) {
    return []
  }
  const cuts = splitScriptChunks(text)
  return cuts.length ? cuts : [{ no: 1, title: '整本', text, kind: 'scene' as const }]
})


const studioDone = computed(() => {
  const done = inferStudioDone(nodes.value)
  // 第 4 步要覆盖剧本里的每一集/每一场：只做完一集不能放行
  const chunks = studioChunks.value
  if (chunks.length) {
    done[3] = chunks.every((chunk, chunkIndex) =>
      studioChunkScenes(chunk.text).every(
        (_, sceneIndex) => !!studioBoardOf(chunkIndex, sceneIndex)?.data?.shots?.length
      )
    )
  }
  return done
})
const studioDoneCount = computed(() => studioDone.value.filter(Boolean).length)
const studioRunning = computed(() => nodes.value.filter((node) => node.data?.status === 'RUNNING').length)
const studioStep = ref(0)
/** 用户手动点了某一步在回看：此时不要被自动推进立刻拽走 */
const studioPinned = ref(false)

// 当前步做完自动进下一步；用户手动跳步不会被拽回，直到跳到的这一步也做完。
watch(studioDone, (done) => {
  // 手动回看时保持原地：完成状态只影响步骤条的勾，不改变当前停在第六步
  if (studioMode.value && !studioPinned.value && done[studioStep.value]) {
    studioStep.value = currentStudioStep(done)
  }
})

watch(studioMode, (on) => {
  if (on) {
    studioPinned.value = false
    studioStep.value = currentStudioStep(studioDone.value)
    // 工作台第 1 步要有模型可选：不建节点就不会触发 ensureModels，这里主动取一次
    ensureModels('TEXT')
  }
}, { immediate: true })

const canvasModeKey = () => `soartv.canvasMode.${canvasId.value}`

/** 用户手动选过「画布模式」就一直保持；没选过则由画布本身决定。 */
function rememberCanvasMode(mode: 'studio' | 'canvas') {
  try {
    localStorage.setItem(canvasModeKey(), mode)
  } catch {
    // 隐私模式写不进去就算了，下次按画布内容推断
  }
}

let modeCheckedFor = -1

/**
 * 进入画布默认纯画布：只有当这张画布是工作流（存在 studioRole 节点），
 * 或用户上次显式停在工作流模式时，才自动切到 /studio。
 */
function applyInitialCanvasMode() {
  if (route.name !== 'canvas' || modeCheckedFor === canvasId.value) {
    return
  }
  modeCheckedFor = canvasId.value
  let remembered = ''
  try {
    remembered = localStorage.getItem(canvasModeKey()) ?? ''
  } catch {
    remembered = ''
  }
  if (remembered === 'canvas') {
    return
  }
  const isStudio = nodes.value.some((node) => !!node.data?.studioRole)
  if (remembered === 'studio' || isStudio) {
    modeCheckedFor = canvasId.value
    router.replace(`/studio/${canvasId.value}`)
  }
}

function toggleStudioMode() {
  const next = studioMode.value ? 'canvas' : 'studio'
  rememberCanvasMode(next)
  router.replace(next === 'studio' ? `/studio/${canvasId.value}` : `/canvas/${canvasId.value}`)
}

/** 引导卡里的「工作流模式 / 画布模式」切换：同一份画布数据，只换外壳。 */
function setStudioMode(mode: 'studio' | 'canvas') {
  if (mode !== (studioMode.value ? 'studio' : 'canvas')) {
    toggleStudioMode()
  }
}

/** 引导卡固定用步骤自己的文案；冲突等询问走弹窗，不改主按钮。 */
const studioPrimaryLabel = computed(() => STUDIO_STEPS[studioStep.value].primary)

function studioJump(index: number) {
  const target = Math.min(Math.max(index, 0), STUDIO_STEPS.length - 1)
  // 往后跳时不能越过没做完的必做步骤（第 1–4 步：剧本/资产/出图/分镜）
  if (target > studioStep.value) {
    const blocking = firstUnfinishedRequired(studioDone.value, target)
    if (blocking >= 0) {
      studioStep.value = blocking
      ElMessage.warning(`第 ${blocking + 1} 步「${STUDIO_STEPS[blocking].title}」必须做完才能继续`)
      return
    }
  }
  studioStep.value = target
  // 停在「当前本该在的那一步」时不算回看，自动推进照常；停在别的步才钉住
  studioPinned.value = target !== currentStudioStep(studioDone.value)
}

/** 工作台产出的节点都带 studioRole：步骤推断与「哪些资产已确认」都靠它。 */
function studioNode(role: string) {
  return nodes.value.find((node) => node.data?.studioRole === role) ?? null
}

/** 第 4 步用的分镜节点：优先有镜头表的组卡（总分镜节点只做总汇）。 */
function studioScript() {
  return nodes.value.find(
    (node) => node.data?.studioRole === 'storyboard' && node.data?.shots?.length
  )
    ?? nodes.value.find((node) => node.data?.type === 'SCRIPT')
    ?? null
}

/** 工作流固定使用的官方分镜技能（后端内置包）。 */
const STUDIO_STORYBOARD_SKILL_SLUG = 'storyboard-exec'

/**
 * 分镜只连本场场景图 1 张（名字对得上就用它，否则用第一张可用的）。
 * 角色/道具图对分镜没有决策作用，角色形象交给后续出片节点保证，也省参考额度与费用。
 */
function pickSceneRefs(sceneText: string): any[] {
  const scenes = nodes.value.filter(
    (node) => node.data?.studioRole === 'scene' && node.data?.url
  )
  if (!scenes.length) {
    return []
  }
  // 场景是一组图（定场/平视/俯拍/氛围）：按 sceneGroup 分组，整组一起交给分镜
  const groups = new Map<string, any[]>()
  for (const node of scenes) {
    const title = String(node.data?.title ?? '')
    const group = String(node.data?.sceneGroup ?? title.replace(/ · .*$/, ''))
    if (!group) {
      continue
    }
    const list = groups.get(group) ?? []
    list.push(node)
    groups.set(group, list)
  }
  const match = [...groups.keys()].find((name) => name && sceneText.includes(name))
  const chosen = match ? groups.get(match) : [...groups.values()][0]
  return (chosen ?? []).slice(0, 6)
}


/** 一段（一集/一场）再拆成场：有场次标记按场，没有就整段当一场。 */
function studioChunkScenes(text: string): Array<{ no: number; title: string; text: string }> {
  const rows = splitScriptScenes(text)
  return rows.length ? rows : [{ no: 1, title: '整段', text }]
}

const studioBoardKey = (chunkIndex: number, sceneIndex: number) => `${chunkIndex}:${sceneIndex}`

function studioBoardOf(chunkIndex: number, sceneIndex: number) {
  const key = studioBoardKey(chunkIndex, sceneIndex)
  return nodes.value.find(
    (node) => node.data?.studioRole === 'storyboard' && String(node.data?.boardKey ?? '') === key
  ) ?? null
}

/** 该段每场都做完了吗（每场分镜节点都有镜头表）。 */
function studioBoardDone(chunkIndex: number) {
  const chunk = studioChunks.value[chunkIndex]
  if (!chunk) {
    return false
  }
  return studioChunkScenes(chunk.text).every(
    (_, sceneIndex) => !!studioBoardOf(chunkIndex, sceneIndex)?.data?.shots?.length
  )
}

/** 该段一共几场、已铺了几场（列表里显示「3 场 / 2」）。 */
function studioBoardCount(chunkIndex: number) {
  const chunk = studioChunks.value[chunkIndex]
  if (!chunk) {
    return { made: 0, total: 0 }
  }
  const scenes = studioChunkScenes(chunk.text)
  const made = scenes.filter((_, sceneIndex) => !!studioBoardOf(chunkIndex, sceneIndex)).length
  return { made, total: scenes.length }
}

/**
 * 分镜执行技能节点：只建这一个（连到剧本技能节点作为上游）。
 * 分镜脚本节点不预铺——用户点哪一段才铺哪一段，一段里有几场就铺几场。
 */
function studioEnsureStoryboardSkill(): any | null {
  const existed = nodes.value.find((node) => node.data?.studioRole === 'storyboardSkill')
  if (existed) {
    return existed
  }
  const skill = skills.value.find((item) => item.slug === STUDIO_STORYBOARD_SKILL_SLUG)
  if (!skill) {
    notify('官方分镜技能「分镜执行」还没有安装：到技能市场启用后再回来', 'error')
    return null
  }
  const scriptNode = studioNode('script')
  const width = 420
  const height = 236
  const left = scriptNode ? Math.round(scriptNode.position.x) : 1200
  const top = scriptNode
    ? Math.round(scriptNode.position.y + nodeSize(scriptNode).height + 80)
    : 600
  const id = addNode(
    'SKILL',
    { studioRole: 'storyboardSkill', skillId: skill.skillId, title: '分镜执行 · SoarTV' },
    { x: left + width / 2, y: top + height / 2 },
    { width, height }
  )
  if (scriptNode) {
    connectNodes(scriptNode.id, id)
  }
  commit()
  return findNode(id) ?? null
}

/** 每个档位的展示名与上下限（秒）。 */
const STUDIO_BANDS: Record<string, { label: string; min: number; max: number }> = {
  '10-15': { label: '10—15', min: 10, max: 15 },
  '24-30': { label: '24—30', min: 24, max: 30 },
  '40-45': { label: '40—45', min: 40, max: 45 }
}

/** 选中的档位写进提示词：技能 §10 要求先问，这里替用户问、由用户选，并明确不要反问。 */
function studioShotBandHint(): string {
  const rules: string[] = []
  const band = STUDIO_BANDS[studioShotBand.value] ?? STUDIO_BANDS['10-15']
  if (studioShotBand.value) {
    rules.push(`本场按 ${band.label} 秒档（单个分镜不超过 ${band.max} 秒）。`)
  }
  const episode = studioEpisodeSeconds.value.trim()
  if (episode) {
    const seconds = Number(episode)
    const bandMax = band.max
    const bandMin = band.min
    const low = Number.isFinite(seconds) && seconds > 0 ? Math.max(1, Math.floor(seconds / bandMax)) : 1
    const high = Number.isFinite(seconds) && seconds > 0 ? Math.max(low + 1, Math.ceil(seconds / bandMin)) : 1
    rules.push(
      `整集参考时长约 ${episode} 秒，按当前档位约 ${low}—${high} 个分镜；各分镜时长相加尽量接近 ${episode} 秒；内容不足以撑满时如实缩短，不硬加空镜或重复动作。`
    )
  }
  if (!rules.length) {
    return ''
  }
  return `\n${rules.join('\n')}\n用户已选定档位，不要询问；信息不足时按最合理方案继续，把推断写进 notes；直接按 v3 契约输出一个 JSON 代码块。顶层必须有 stage3d（整场走位：objects / states / shots）、storyboards[]（每组带 from/to 的 stateId+cameraId、shots 与 render）与 whiteModels[]（只列需预演的组号与镜号，不录就输出空数组 []）；导演台只在顶层出现一次，不要在组内重复。`
}

/** 技能 §10 要求生成前问档位：每次点生成都弹窗，上次的选择预选好。批量只在入口弹一次。 */
function askStudioShotBand(): Promise<'10-15' | '24-30' | '40-45' | ''> {
  // 弹窗已经开着：第二个入口直接放弃，别覆盖等待中的 resolver
  if (studioBandAskOpen.value) {
    return Promise.resolve('')
  }
  studioBandAskOpen.value = true
  return new Promise((resolve) => {
    bandAskResolve = resolve
  })
}

function pickStudioShotBand(band: '10-15' | '24-30' | '40-45') {
  studioShotBand.value = band
  studioBandAskOpen.value = false
  bandAskResolve?.(band)
  bandAskResolve = null
}

/** 取消、点遮罩或 ESC 都算没选：不生成，也不把空档位写进提示词。 */
function cancelStudioShotBandAsk() {
  studioBandAskOpen.value = false
  bandAskResolve?.('')
  bandAskResolve = null
}

/** 建「某一段的某一场」分镜节点：连技能、连本场参考图，写本场剧本。 */
function studioEnsureBoard(
  chunkIndex: number,
  sceneIndex: number,
  part: { no: number; title: string; text: string },
  heading: string
): any | null {
  const request = `按下面这一场的剧本拆解分镜；场景与人物以连入的场景图为准。${studioShotBandHint()}\n\n${part.text}`
  const existed = studioBoardOf(chunkIndex, sceneIndex)
  if (existed) {
    // 正在跑的场不再提交第二个 job：旧 job 照样计费，两个结果还会互相覆盖
    if (existed.data.status === 'RUNNING') {
      ElMessage.info('这一场还在生成：等它完成，或先在节点上取消')
      return null
    }
    // 重做要按当前剧本与档位重算请求；卡片/提示词框显示的是结果，不在这里覆盖
    if (String(existed.data.storyboardRequest ?? '') !== request) {
      existed.data.storyboardRequest = request
      commit()
    }
    // 换了分镜模型再点重做，要按新模型提交
    if (
      studioStoryboardModel.value &&
      existed.data.modelKey !== studioStoryboardModel.value.modelKey
    ) {
      existed.data.modelKey = studioStoryboardModel.value.modelKey
      commit()
    }
    // 旧节点可能还连着角色/道具图：重做只保留场景图与技能，别再把人物图发给模型
    const sceneIds = new Set(pickSceneRefs(part.text).map((item) => item.id))
    const skillId = nodes.value.find((item) => item.data?.studioRole === 'storyboardSkill')?.id
    const before = edges.value.length
    edges.value = edges.value.filter(
      (edge) => edge.target !== existed.id || sceneIds.has(edge.source) || edge.source === skillId
    )
    if (edges.value.length !== before) {
      commit()
    }
    return existed
  }
  const skill = studioEnsureStoryboardSkill()
  if (!skill) {
    return null
  }
  const scriptNode = studioNode('script')
  const width = specOf('IMAGE').size.width
  const height = specOf('IMAGE').size.height
  const left = scriptNode ? Math.round(scriptNode.position.x) + 1600 : 1800
  const top = scriptNode ? Math.round(scriptNode.position.y) : 200
  // 按已铺场次数往下排，避免新场次压在旧场次上
  const order = nodes.value.filter((node) => node.data?.studioRole === 'storyboard').length
  const y = top + order * (height + 64)
  // 分镜结果落在**文本节点**里：不再铺那个带表格的分镜脚本节点
  const nodeId = addNode(
    'TEXT',
    {
      studioRole: 'storyboard',
      boardKey: studioBoardKey(chunkIndex, sceneIndex),
      chunkIndex,
      sceneIndex,
      sceneNo: part.no,
      sceneId: `SC${String(part.no).padStart(3, '0')}`,
      sceneName: part.title || heading,
      title: `分镜 · ${heading}`,
      prompt: '',
      text: '',
      storyboardRequest: request,
    },
    { x: left + width / 2, y: y + height / 2 },
    { width, height }
  )
  connectNodes(skill.id, nodeId)
  pickSceneRefs(part.text).forEach((ref) => connectNodes(ref.id, nodeId))
  if (studioStoryboardModel.value) {
    const created = findNode(nodeId)
    if (created) {
      created.data.modelKey = studioStoryboardModel.value.modelKey
    }
  }
  commit()
  return findNode(nodeId) ?? null
}

/** 第 5 步：按整场走位把导演台摆好并打开，站位图/录制留给第 6 步。 */
function studioOpenStage(nodeId: string) {
  const script = findNode(nodeId)
  if (!script?.data?.shots?.length) {
    ElMessage.warning('还没有镜头表：先在第 4 步把分镜做完')
    studioJump(3)
    return
  }
  // 整场导演台挂在总分镜节点上：从任一分镜组打开，都回到同一个根
  const boardKey = String(script.data?.boardKey ?? '')
  const boardRoot =
    nodes.value
      .filter(
        (item) =>
          item.data?.studioRole === 'storyboard' && String(item.data?.boardKey ?? '') === boardKey
      )
      .sort((a, b) => Number(a.data?.shotGroup ?? 0) - Number(b.data?.shotGroup ?? 0))[0] ?? script
  const stage = boardRoot.data.stage3d as Stage3DData | undefined
  stage3dAutoRecord.value = false
  stage3dAutoStates.value = false
  stage3dWorkflowScript.value = null
  if (stage && ((stage.objects?.length ?? 0) > 0 || (stage.shots?.length ?? 0) > 0)) {
    const stageNode = ensureStage3DNode(boardRoot.id, stage, boardRoot.data.sceneName as string | undefined)
    if (!stageNode) {
      return
    }
    stage3dNodeId.value = stageNode.id
    stage3dOpen.value = true
    notify('导演台已按整场走位摆好：可调站位/机位，到第 6 步出站位图、录白膜', 'success')
    return
  }
  stage3dNodeId.value = boardRoot.id
  stage3dOpen.value = true
  notify('这次分镜没带导演台脚本：已打开空白导演台，摆好机位后手动录制', 'info')
}

/** 逐场提交，并发 2。 */
async function runStoryboardQueue(queue: any[]) {
  if (!queue.length) {
    return
  }
  focusNode(queue[0].id)
  ElMessage.info(`开始生成 ${queue.length} 场分镜，并发 2`)
  const rest = [...queue]
  const worker = async () => {
    while (rest.length) {
      const next = rest.shift()
      if (next) {
        await generate(next.id)
      }
    }
  }
  await Promise.all([worker(), worker()])
}

/** 点某一段：把这一段按场展开，每场铺一个分镜节点并提交。 */
async function studioStoryboardOne(chunkIndex: number) {
  if (!ensureEditable()) {
    return
  }
  if (!(await askStudioShotBand())) {
    return
  }
  const chunk = studioChunks.value[chunkIndex]
  if (!chunk) {
    return
  }
  const scenes = studioChunkScenes(chunk.text)
  const heading = chunk.kind === 'episode' ? `第${chunk.no}集` : `第${chunk.no}场`
  const queue = scenes
    .map((part, sceneIndex) =>
      studioEnsureBoard(
        chunkIndex,
        sceneIndex,
        part,
        scenes.length > 1 ? `${heading} 第${part.no}场` : heading
      )
    )
    .filter((node): node is any => !!node)
  await runStoryboardQueue(queue)
}

/** 批量：所有段的每一场都铺节点并提交。 */
async function studioStoryboardAll() {
  if (!ensureEditable()) {
    return
  }
  if (!studioChunks.value.length) {
    ElMessage.warning('先把第 1 步的剧本贴好，再来做分镜')
    studioJump(0)
    return
  }
  if (!(await askStudioShotBand())) {
    return
  }
  const queue: any[] = []
  studioChunks.value.forEach((chunk, chunkIndex) => {
    const scenes = studioChunkScenes(chunk.text)
    const heading = chunk.kind === 'episode' ? `第${chunk.no}集` : `第${chunk.no}场`
    scenes.forEach((part, sceneIndex) => {
      const node = studioEnsureBoard(
        chunkIndex,
        sceneIndex,
        part,
        scenes.length > 1 ? `${heading} 第${part.no}场` : heading
      )
      if (node) {
        queue.push(node)
      }
    })
  })
  await runStoryboardQueue(queue)
}

/** 第 1 步在引导卡里直接贴剧本、选拆场模型，不用先点开节点。 */
const studioScriptDraft = ref('')
/** 选中的模型 id：modelKey 会跨渠道重名，用 id 才选得准 */
const studioModelId = ref<number | null>(null)
/** 模型按技能规则停下问话时的说明（如「同一镖箱黑色/朱红冲突」），空 = 没有待确认项。 */
const studioConflict = ref('')
/** 冲突询问弹窗：技能要求先问，这里用弹窗接住，不让模型把问句写进产物。 */
const studioConflictOpen = ref(false)
/** 人对冲突的回答（不改剧本，直接按说明重拆）。 */
const studioClarify = ref('')
/** 剧本版本记录弹窗 */
const studioHistoryOpen = ref(false)

/**
 * 剧本改版：旧稿进 scriptHistory（最多留 20 版）。
 * 原剧本不删除——检测出冲突后用户改的是「最新版」，旧版随时能查、能载回。
 */
function studioCommitScript(node: any, text: string) {
  const history = Array.isArray(node.data?.scriptHistory)
    ? (node.data.scriptHistory as Array<{ text: string; at: string }>)
    : []
  node.data.scriptHistory = nextScriptHistory(history, String(node.data?.text ?? ''), text, new Date().toLocaleString('zh-CN'))
  node.data.text = text.trim()
}

/** 工作流里正在跑的节点（优先拆场结果），引导卡据此显示进度条与阶段。 */
const studioBusyNode = computed(() => {
  const running = nodes.value.filter((node) => node.data?.status === 'RUNNING')
  return running.find((node) => node.data?.studioRole === 'assets') ?? running[0] ?? null
})
const studioBusyPercent = computed(() => Math.max(0, Math.min(100, Math.round(Number(studioBusyNode.value?.data?.progress ?? 0)))))
const STUDIO_STAGE_TEXT: Record<string, string> = {
  assets: '提取资产',
  fields: '核对字段',
  submit: '提交模型',
  waiting: '等待结果'
}
const studioBusyStage = computed(() => {
  const stage = String(studioBusyNode.value?.data?.genStage ?? '')
  return STUDIO_STAGE_TEXT[stage] ?? '生成中'
})
const studioBusyError = computed(() => {
  const failed = nodes.value.find((node) => node.data?.status === 'ERROR' && node.data?.studioRole === 'assets')
  return failed ? String(failed.data?.error ?? '生成失败') : ''
})

const studioScriptHistory = computed<Array<{ text: string; at: string }>>(() => {
  const rows = studioNode('script')?.data?.scriptHistory
  return Array.isArray(rows) ? (rows as Array<{ text: string; at: string }>) : []
})
const studioScriptVersion = computed(() => studioScriptHistory.value.length + 1)

/** 把某个旧版本载回输入框（只回填，不覆盖节点历史）。 */
function studioUseHistory(index: number) {
  const row = studioScriptHistory.value[index]
  if (!row) {
    return
  }
  studioScriptDraft.value = row.text
  studioHistoryOpen.value = false
}

/** 次要路径：不改剧本，把一句决定写进执行节点再重拆。 */
function studioClarifyRerun() {
  const clarify = studioClarify.value.trim()
  if (!clarify) {
    ElMessage.warning('先写下你的决定，例如「统一用黑色镖箱」')
    return
  }
  if (!ensureEditable()) {
    return
  }
  const assetsNode = studioEnsureAssetsNode()
  if (!assetsNode) {
    return
  }
  assetsNode.data.prompt = `剧本里存在硬冲突，用户的决定：${clarify}。按这个决定重新输出完整资产清单。`
  studioConflict.value = ''
  studioClarify.value = ''
  studioConflictOpen.value = false
  commit()
  void generate(assetsNode.id)
}

/** 冲突弹窗的“回第 1 步”：原剧本保留，改稿后重拆。 */
function studioConflictFixScript() {
  studioConflictOpen.value = false
  studioJump(0)
  ElMessage.info('按提示把剧本里的冲突改掉，原剧本会保留在版本记录里')
}
const studioTextModels = computed(() => modelsFor('TEXT'))

// 进入第 1 步时把已有剧本带进输入框；用户正在编辑时不覆盖。
function syncStudioScriptDraft() {
  if (studioScriptDraft.value.trim()) {
    return
  }
  const node = studioNode('script')
    ?? nodes.value.find(
      (item) => item.data?.type === 'TEXT' && !item.data?.studioRole && String(item.data?.text ?? '').trim()
    ) ?? null
  studioScriptDraft.value = String(node?.data?.text ?? '')
}

watch(studioTextModels, (list) => {
  if (studioModelId.value !== null && list.some((item) => item.id === studioModelId.value)) {
    return
  }
  // 先选「设置 → 默认模型」，没有默认才退到列表第一个
  const preferred = list.find((item) => item.isDefault) ?? list[0]
  studioModelId.value = preferred ? preferred.id : null
}, { immediate: true })

/** 下拉选中的那条模型（提交时用它的 modelKey 写到执行节点）。 */
const studioSelectedModel = computed(
  () => studioTextModels.value.find((item) => item.id === studioModelId.value) ?? null
)

/* ---- 第 4 步：分镜模型（与拆场模型分开选，但要能记住默认） ---- */
const studioStoryboardModelId = ref<number | null>(null)
const studioStoryboardModel = computed(
  () => studioTextModels.value.find((item) => item.id === studioStoryboardModelId.value) ?? null
)

watch(studioTextModels, (list) => {
  if (
    studioStoryboardModelId.value !== null &&
    list.some((item) => item.id === studioStoryboardModelId.value)
  ) {
    return
  }
  // 分镜默认跟随第 1 步已选的拆场模型，别自己跳到「默认模型」那个别的渠道
  const preferred = list.find((item) => item.id === studioModelId.value)
    ?? list.find((item) => item.isDefault)
    ?? list[0]
  studioStoryboardModelId.value = preferred ? preferred.id : null
}, { immediate: true })

/* ---- 第 3 步：出图参数（模型 / 画幅 / 清晰度 / 统一前后缀 / 生成哪几类） ---- */

const STUDIO_ASSET_KINDS = [
  { role: 'char', label: '人物' },
  { role: 'scene', label: '场景' },
  { role: 'prop', label: '道具' }
] as const

const studioImageModels = computed(() => modelsFor('IMAGE'))
const studioImageModelId = ref<number | null>(null)
const studioImageSize = ref('1792x1024')
const studioImageQuality = ref('2K')
/** 人物 / 场景 / 道具各自的前后缀：一次出图里三类写法不同，不能共用一套 */
const studioKindPrompt = reactive<Record<string, { prefix: string; suffix: string }>>({
  char: { prefix: '', suffix: '' },
  scene: { prefix: '', suffix: '' },
  prop: { prefix: '', suffix: '' }
})
const studioKinds = reactive<Record<string, boolean>>({ char: true, scene: true, prop: true })

/** 第 3 步出图参数按画布记住：换步骤、刷新、重新进入都恢复上次的模型/画幅/清晰度/勾选/前后缀。 */
type StudioImageSettings = {
  modelId: number | null
  size: string
  quality: string
  kinds: Record<string, boolean>
  prompts: Record<string, { prefix: string; suffix: string }>
}
const studioImageSettingsKey = () => `soartv.studio.image.${canvasId.value || 'global'}`

function loadStudioImageSettings() {
  try {
    const raw = localStorage.getItem(studioImageSettingsKey())
    if (!raw) {
      return
    }
    const data = JSON.parse(raw) as Partial<StudioImageSettings>
    if (data.size) {
      studioImageSize.value = data.size
    }
    if (data.quality) {
      studioImageQuality.value = data.quality
    }
    if (data.kinds) {
      for (const kind of STUDIO_ASSET_KINDS) {
        if (typeof data.kinds[kind.role] === 'boolean') {
          studioKinds[kind.role] = data.kinds[kind.role]
        }
      }
    }
    if (data.prompts) {
      for (const kind of STUDIO_ASSET_KINDS) {
        const saved = data.prompts[kind.role]
        if (saved) {
          studioKindPrompt[kind.role].prefix = String(saved.prefix ?? '')
          studioKindPrompt[kind.role].suffix = String(saved.suffix ?? '')
        }
      }
    }
    if (typeof data.modelId === 'number' && data.modelId > 0) {
      studioImageModelId.value = data.modelId
    }
    // 保存的模型可能已经删了：列表已加载就用默认，没加载就等模型 watch 校正
    if (
      studioImageModels.value.length &&
      !studioImageModels.value.some((item) => item.id === studioImageModelId.value)
    ) {
      studioImageModelId.value = studioImageModels.value.find((item) => item.isDefault)?.id ?? null
    }
  } catch {
    // 读不出来就用默认
  }
}

function saveStudioImageSettings() {
  try {
    const data: StudioImageSettings = {
      modelId: studioImageModelId.value,
      size: studioImageSize.value,
      quality: studioImageQuality.value,
      kinds: { ...studioKinds },
      prompts: {
        char: { ...studioKindPrompt.char },
        scene: { ...studioKindPrompt.scene },
        prop: { ...studioKindPrompt.prop }
      }
    }
    localStorage.setItem(studioImageSettingsKey(), JSON.stringify(data))
  } catch {
    // 隐私模式写不进去就算了
  }
}

watch(
  [studioImageModelId, studioImageSize, studioImageQuality, studioKinds, studioKindPrompt],
  saveStudioImageSettings,
  { deep: true }
)
watch(canvasId, loadStudioImageSettings, { immediate: true })

const studioKindRows = computed(() =>
  STUDIO_ASSET_KINDS.map((kind) => ({
    ...kind,
    total: nodes.value.filter((node) => node.data?.studioRole === kind.role).length
  }))
)

const studioImageSelectedModel = computed(
  () => studioImageModels.value.find((item) => item.id === studioImageModelId.value) ?? null
)

watch(studioImageModels, (list) => {
  if (studioImageModelId.value !== null && list.some((item) => item.id === studioImageModelId.value)) {
    return
  }
  const preferred = list.find((item) => item.isDefault) ?? list[0]
  studioImageModelId.value = preferred ? preferred.id : null
}, { immediate: true })

/** 进入工作台也把图片模型拉一次（第 3 步要用）。 */
watch(studioMode, (on) => {
  if (on) {
    ensureModels('IMAGE')
  }
}, { immediate: true })

watch([studioMode, studioStep], () => {
  if (studioMode.value && studioStep.value === 0) {
    syncStudioScriptDraft()
  }
})

/** 工作流固定使用的官方流程技能（后端内置包，slug 固定、用户改不了正文归属）。 */
const STUDIO_SKILL_SLUG = 'scene-extraction-exec'

function studioSkill() {
  return skills.value.find((item) => item.slug === STUDIO_SKILL_SLUG) ?? null
}

/**
 * 建剧本 SKILL + 下游「拆场结果」节点并连线。
 * 技能节点本身不生成，真正跑模型的是下游 TEXT（技能与剧本经连线注入）。
 */
function studioCreateScriptNode(): { id: string; assetsId: string } | null {
  const skill = studioSkill()
  if (!skill) {
    notify('官方流程技能「场景与资产」还没有安装：到技能市场启用后再回来', 'error')
    return null
  }
  const id = addNode('SKILL', {
    studioRole: 'script',
    skillId: skill.skillId,
    title: '本集剧本 · 场景与资产'
  })
  const assetsId = addNode('TEXT', { studioRole: 'assets', title: '拆场结果' })
  connectNodes(id, assetsId)
  return { id, assetsId }
}

/** 拆场结果节点：剧本 SKILL 的下游 TEXT，技能经连线注入，产物是资产清单 JSON。 */
function studioAssetsNode() {
  return nodes.value.find((node) => node.data?.studioRole === 'assets') ?? null
}

/** 没有就补一个并连到剧本：第①步建好剧本时已经建过，这里兜的是老画布。 */
function studioEnsureAssetsNode() {
  const existed = studioAssetsNode()
  if (existed) {
    return existed
  }
  const script = studioNode('script')
  const id = addNode('TEXT', { studioRole: 'assets', title: '拆场结果' })
  if (script) {
    connectNodes(script.id, id)
  }
  return findNode(id)
}

/** 拆场成功：按 assets[] 在工作流里自动摆一批资产卡（同名同类的已有卡片不重复建）。 */
function applyStudioAssets(nodeId: string, text: string) {
  const assets = parseStudioAssets(text)
  if (!assets.length) {
    // 技能规则要求「先指出冲突并停下问一句」：这种输出 assets 为空、notes 写冲突，
    // 不能当成失败——用弹窗接住，让人选改剧本或给一句决定再重拆。
    const notes = parseStudioNotes(text)
    if (notes) {
      studioConflict.value = notes
      studioConflictOpen.value = true
      notify('剧本里有冲突：在弹窗里选改剧本，或按你的说明重拆', 'info')
    } else {
      notify('拆场结果里没解析到资产清单：打开「拆场结果」节点可看模型全文', 'info')
    }
    return
  }
  studioConflict.value = ''
  studioConflictOpen.value = false
  studioClarify.value = ''
  const script = studioNode('script')
  const roleOf = (kind: string) => (kind === 'role' ? 'char' : kind)
  const nameOf = (kind: string) => (kind === 'role' ? '人物' : kind === 'scene' ? '场景' : '道具')
  let created = 0
  // 场景是一组图：一个 scene 资产带四个机位视图，每个视图建一张资产卡
  const expanded: Array<{ kind: string; name: string; prompt: string; sceneGroup?: string }> = []
  assets.forEach((item) => {
    if (item.kind === 'scene' && item.views?.length) {
      item.views.forEach((view) => {
        expanded.push({
          kind: 'scene',
          name: `${item.name} · ${view.name}`,
          prompt: view.prompt,
          sceneGroup: item.name
        })
      })
      return
    }
    expanded.push({ kind: item.kind, name: item.name, prompt: item.prompt })
  })
  expanded.forEach((item) => {
    const role = roleOf(item.kind)
    const exists = nodes.value.some(
      (node) => node.data?.studioRole === role && String(node.data?.title ?? '').trim() === item.name
    )
    if (exists) {
      return
    }
    const id = addNode(
      'IMAGE',
      {
        studioRole: role,
        title: item.name,
        prompt: item.prompt,
        ...(item.sceneGroup ? { sceneGroup: item.sceneGroup } : {})
      },
      { x: 0, y: 0 }
    )
    if (script) {
      connectNodes(script.id, id)
    }
    created += 1
  })
  if (script) {
    layoutStudioAssets(script)
  }
  if (created) {
    notify(`已自动建立 ${created} 张资产图（${assets.map((item) => nameOf(item.kind)).filter((v, i, a) => a.indexOf(v) === i).join(' / ')}），第 3 步可直接出图`, 'success')
  } else {
    notify('资产图已经都在画布上了，这次没有新增', 'info')
  }
  // 拆场结果只是中转：资产图建好后它没有留下的必要（重跑时主按钮会再建一个）
  nodes.value = nodes.value.filter((node) => node.id !== nodeId)
  edges.value = edges.value.filter((edge) => edge.source !== nodeId && edge.target !== nodeId)
  selectedIds.value = selectedIds.value.filter((id) => id !== nodeId)
}

/** 资产图排版：每排 4 个、间距 60，每排一个打组背板，整块落在剧本技能节点下方 160px。 */
const STUDIO_ASSET_PER_ROW = 4
const STUDIO_ASSET_GAP = 60
const STUDIO_ASSET_PAD = 28
const STUDIO_ASSET_TITLE = 40

function layoutStudioAssets(script: any) {
  const members = nodes.value.filter(
    (node) =>
      node.data?.type === 'IMAGE'
      && ['char', 'scene', 'prop'].includes(String(node.data?.studioRole ?? ''))
  )
  if (!members.length) {
    return
  }
  // 重排前先清掉上一轮工作流建的背板，避免新旧组套娃
  const stale = new Set(
    nodes.value.filter((node) => node.type === 'FRAME' && node.data?.studioRole === 'assetGroup').map((node) => node.id)
  )
  if (stale.size) {
    nodes.value = nodes.value.filter((node) => !stale.has(node.id))
    edges.value = edges.value.filter((edge) => !stale.has(edge.source) && !stale.has(edge.target))
    members.forEach((node) => {
      if (stale.has(String(node.data?.parentNode ?? ''))) {
        delete node.data.parentNode
        delete (node as { parentNode?: string }).parentNode
      }
    })
  }
  const label = { char: '人物', scene: '场景', prop: '道具' } as Record<string, string>
  const originX = Math.round(script.position.x)
  let cursorY = Math.round(script.position.y + nodeSize(script).height + 160)
  const rows = Math.ceil(members.length / STUDIO_ASSET_PER_ROW)
  for (let row = 0; row < rows; row += 1) {
    const slice = members.slice(row * STUDIO_ASSET_PER_ROW, (row + 1) * STUDIO_ASSET_PER_ROW)
    // 按节点自己的实际尺寸排：画幅继承会让竖屏卡片比横屏窄，写死宽度会叠在一起
    const sizes = slice.map((node) => nodeSize(node))
    const width = sizes.reduce((sum, size) => sum + size.width, 0)
      + (slice.length - 1) * STUDIO_ASSET_GAP + STUDIO_ASSET_PAD * 2
    const height = Math.max(...sizes.map((size) => size.height)) + STUDIO_ASSET_TITLE + STUDIO_ASSET_PAD * 2
    const kinds = new Set(slice.map((node) => String(node.data?.studioRole ?? '')))
    const head = kinds.size === 1 ? label[[...kinds][0]] ?? '资产' : '资产'
    const from = row * STUDIO_ASSET_PER_ROW + 1
    const frameId = `frame-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 5)}`
    nodes.value.push({
      id: frameId,
      type: 'FRAME',
      position: { x: originX, y: cursorY },
      style: { width: `${width}px`, height: `${height}px` },
      data: {
        ...defaultData('FRAME'),
        title: `${head} ${from}-${from + slice.length - 1}`,
        studioRole: 'assetGroup'
      }
    })
    let cursorX = STUDIO_ASSET_PAD
    slice.forEach((node, index) => {
      // 顶层 parentNode 决定渲染父子关系（data 里那份只用来持久化/恢复）
      node.parentNode = frameId
      node.data.parentNode = frameId
      node.position.x = cursorX
      node.position.y = STUDIO_ASSET_TITLE + STUDIO_ASSET_PAD
      cursorX += sizes[index].width + STUDIO_ASSET_GAP
    })
    cursorY += height + STUDIO_ASSET_GAP
  }
  commit()
}

/** 第 3 步：拆场出来的资产图（人物/场景/道具）逐张提交，并发 2。 */
async function studioGenerateAssets() {
  const targets = nodes.value.filter(
    (node) =>
      node.data?.type === 'IMAGE'
      && ['char', 'scene', 'prop', 'image'].includes(String(node.data?.studioRole ?? ''))
  )
  if (!targets.length) {
    notify('还没有资产图：先在第 2 步拆场', 'info')
    studioJump(1)
    return
  }
  const picked = targets.filter((node) => studioKinds[String(node.data?.studioRole ?? '')] !== false)
  if (!picked.length) {
    ElMessage.warning('至少勾选一类资产再生成')
    return
  }
  // 未勾选的类型标记为跳过，第 3 步的完成判定会放过它们
  targets.forEach((node) => {
    const on = studioKinds[String(node.data?.studioRole ?? '')] !== false
    node.data.studioSkipped = on ? false : true
  })
  const model = studioImageSelectedModel.value
  picked.forEach((node) => {
    const role = String(node.data?.studioRole ?? '')
    const extra = studioKindPrompt[role] ?? { prefix: '', suffix: '' }
    // 原始提示词只存一次：之后改前缀/后缀都从它重拼，不会越拼越长
    if (!node.data.studioBasePrompt) {
      node.data.studioBasePrompt = String(node.data.prompt ?? '')
    }
    node.data.prompt = [extra.prefix.trim(), String(node.data.studioBasePrompt ?? ''), extra.suffix.trim()]
      .filter(Boolean)
      .join('\n')
    if (model) {
      node.data.modelKey = model.modelKey
    }
    node.data.size = studioImageSize.value
    node.data.quality = studioImageQuality.value
  })
  commit()
  const pending = picked.filter((node) => node.data?.status !== 'RUNNING' && !node.data?.url)
  if (!pending.length) {
    notify('资产图都已经出好了', 'info')
    return
  }
  ElMessage.info(`开始生成 ${pending.length} 张资产图，并发 2`)
  const queue = [...pending]
  const worker = async () => {
    while (queue.length) {
      const next = queue.shift()
      if (next) {
        await generate(next.id)
      }
    }
  }
  await Promise.all([worker(), worker()])
}

/** 每步唯一的主按钮：只调画布既有函数，不另起一套逻辑。 */
function studioPrimary() {
  if (!ensureEditable()) {
    return
  }
  studioPinned.value = false
  const step = STUDIO_STEPS[studioStep.value].id
  if (step === 'script') {
    const text = studioScriptDraft.value.trim()
    let node = studioNode('script')
    if (!node && !text) {
      // 剧本节点被删掉后要能重建：先建一个空节点，用户再贴/导入
      const created = studioCreateScriptNode()
      if (!created) {
        return
      }
      focusNode(created.id)
      ElMessage.success('剧本节点已重建：把剧本贴进来，或点「导入剧本文件」')
      return
    }
    if (!text) {
      ElMessage.warning('先把这一集剧本贴进来')
      return
    }
    if (!node) {
      const created = studioCreateScriptNode()
      if (!created) {
        return
      }
      node = findNode(created.id)
      if (!node) {
        return
      }
    }
    studioCommitScript(node, text)
    const assetsNode = studioEnsureAssetsNode()
    if (!assetsNode) {
      return
    }
    if (studioSelectedModel.value) {
      assetsNode.data.modelKey = studioSelectedModel.value.modelKey
    }
    commit()
    // 提交即执行：第 1 步贴完剧本直接跑「场景与资产」，成功后自动摆资产卡
    focusNode(assetsNode.id)
    void generate(assetsNode.id)
    return
  }
  if (step === 'assets') {
    // 资产是从剧本里跑出来的，不是手填：点一下就等于「执行场景与资产技能」
    const script = studioNode('script')
      ?? nodes.value.find((item) => item.data?.type === 'TEXT' && !item.data?.studioRole
        && String(item.data?.text ?? '').trim()) ?? null
    if (!script || !String(script.data?.text ?? '').trim()) {
      ElMessage.warning('先在第 1 步把剧本贴进节点，再来拆场')
      studioJump(0)
      return
    }
    const assetsNode = studioEnsureAssetsNode()
    if (!assetsNode) {
      return
    }
    // 有冲突时主按钮仍然重拆：冲突询问已经在弹窗里接住，不再把按钮变成「回第 1 步」
    void generate(assetsNode.id)
    return
  }
  if (step === 'images') {
    void studioGenerateAssets()
    return
  }
  if (step === 'storyboard') {
    void studioStoryboardAll()
    return
  }
  if (step === 'whitemodel') {
    // v3：整场一个白膜计划节点，按 whiteModels[] 只录需要预演的段；
    // 计划为空（skip）时不录，全部镜头用导演台站位图。
    const whites = nodes.value.filter((item) => item.data?.studioRole === 'whitemodel')
    if (whites.length && whites.every((item) => item.data?.skip === true)) {
      notify('本场按计划不需要白膜：全部镜头用导演台站位图，去第 7 步出片', 'success')
      return
    }
    const plan = whites.find((item) => !item.data?.url)
    if (plan) {
      const sourceId = edges.value.find((edge) => edge.target === plan.id)?.source
      if (sourceId) {
        runWorkflow(sourceId)
        return
      }
    }
    // 旧结构：每个分镜组各有一条白膜，一次录一个
    const pending = nodes.value.find(
      (item) =>
        item.data?.studioRole === 'storyboard' &&
        item.data?.shots?.length &&
        !item.data?.whiteModel?.videoUrl
    )
    if (!pending) {
      notify('白膜已完成，去第 7 步出片', 'success')
      return
    }
    runWorkflow(pending.id)
    return
  }
  // ⑤⑦ 都以分镜组的镜头表为输入（同一分镜板下所有组都算）
  const script = studioScript()
  if (!script || !script.data.shots?.length) {
    notify('还没有镜头表：先完成第 4 步分镜', 'info')
    studioJump(3)
    return
  }
  if (step === 'stage') {
    // 第 5 步只做导演台：打开按整场走位摆好的机位，不录白膜
    studioOpenStage(script.id)
    return
  }
  const boardKey = String(script.data?.boardKey ?? '')
  // 分镜组本身就是视频卡：第 7 步直接提交各组，不再按镜头派生
  const boardGroups = nodes.value
    .filter(
      (item) =>
        item.data?.studioRole === 'storyboard' &&
        String(item.data?.boardKey ?? '') === boardKey &&
        item.data?.shots?.length
    )
    .sort((a, b) => Number(a.data?.shotGroup ?? 0) - Number(b.data?.shotGroup ?? 0))
  if (!boardGroups.length) {
    notify('还没有分镜视频卡：先完成第 4 步分镜', 'info')
    return
  }
  const pending = boardGroups.filter(
    (item) => item.data?.status !== 'RUNNING' && item.data?.status !== 'DONE'
  )
  if (!pending.length) {
    notify('分镜视频都生成完了', 'success')
    return
  }
  for (const group of pending) {
    void generate(group.id)
  }
}

function toggleSearch() {
  searchOpen.value = !searchOpen.value
  if (searchOpen.value) {
    nextTick(() => searchInput.value?.focus())
  } else {
    searchQuery.value = ''
  }
}

function focusFirstMatch() {
  const first = searchResults.value[0]
  if (first) {
    focusNode(first.id)
  }
}

/* ---------- 画布外观 ---------- */

function patchAppearance(patch: Partial<AppearanceState>) {
  appearance.value = { ...appearance.value, ...patch }
  writeAppearance(appearance.value)
}

function resetAppearance() {
  appearance.value = { ...DEFAULT_APPEARANCE }
  writeAppearance(appearance.value)
}

/* ---------- 工具 ---------- */

function setTool(mode: CanvasToolMode) {
  toolMode.value = mode
}

function startEditProject() {
  projectNameDraft.value = projectName.value
  editingProject.value = true
  // 进编辑态就全选，直接输入即可覆盖旧名字
  nextTick(() => {
    projectNameInput.value?.focus()
    projectNameInput.value?.select()
  })
}

async function saveProjectName() {
  if (!editingProject.value) {
    return
  }
  editingProject.value = false
  const name = projectNameDraft.value.trim()
  if (!name || name === projectName.value || !projectId.value) {
    return
  }
  const previous = projectName.value
  projectName.value = name
  try {
    await projectApi.update(projectId.value, { name })
    notify('项目名已更新', 'success')
  } catch (e) {
    projectName.value = previous
    notifyError(apiErrorMessage(e))
  }
}

/* ---------- 画布菜单 ---------- */

const canvasMenuRef = ref<HTMLElement | null>(null)
const canvasMenuOpen = ref(false)
const canvasActionId = ref<number | null>(null)
const canvasActionStyle = ref<Record<string, string>>({})
const renamingCanvasId = ref<number | null>(null)
const canvasNameDraft = ref('')
const canvasBusy = ref(false)

async function toggleCanvasMenu() {
  canvasMenuOpen.value = !canvasMenuOpen.value
  canvasActionId.value = null
  // 协同项目：打开菜单顺手拉一次列表，别人刚新建的画布在这里就能看到
  if (canvasMenuOpen.value && isCollabProject.value && projectId.value) {
    try {
      canvases.value = await projectApi.canvases(projectId.value)
    } catch {
      // 拉不到就继续用现有列表，不打断菜单
    }
  }
}

function closeCanvasMenu() {
  canvasMenuOpen.value = false
  canvasActionId.value = null
  renamingCanvasId.value = null
}

function toggleCanvasActions(id: number, event: MouseEvent) {
  event.stopPropagation()
  if (canvasActionId.value === id) {
    canvasActionId.value = null
    return
  }
  canvasActionId.value = id
  // 记住这一行的位置，把子菜单贴到面板右侧对应高度，列表滚动时也不裁切。
  const button = event.currentTarget as HTMLElement | null
  const row = button?.closest('.cm-row') as HTMLElement | null
  const panel = canvasMenuRef.value?.querySelector('.canvas-menu') as HTMLElement | null
  if (!row || !panel) {
    canvasActionStyle.value = { top: '8px', left: '306px' }
    return
  }
  const rowRect = row.getBoundingClientRect()
  const panelRect = panel.getBoundingClientRect()
  const menuHeight = 196
  const top = Math.min(
    Math.max(0, rowRect.top - panelRect.top - 6),
    Math.max(0, panel.offsetHeight - menuHeight)
  )
  canvasActionStyle.value = { top: `${Math.round(top)}px`, left: `${panel.offsetWidth + 6}px` }
}

/** 顶栏下拉里点画布名就切过去；当前这张不重复加载。 */
async function switchCanvasTo(id: number) {
  closeCanvasMenu()
  if (id === canvasId.value) {
    return
  }
  await save()
  await router.push(`/canvas/${id}`)
}

async function createCanvasFromMenu() {
  if (!projectId.value || canvasBusy.value) {
    return
  }
  canvasBusy.value = true
  try {
    await save()
    const created = await projectApi.createCanvas(projectId.value)
    canvases.value = await projectApi.canvases(projectId.value)
    closeCanvasMenu()
    await router.push(`/canvas/${created.id}`)
    notify('已新建画布', 'success')
  } catch (e) {
    notifyError(apiErrorMessage(e))
  } finally {
    canvasBusy.value = false
  }
}

function openCanvasInNewWindow(id: number | null) {
  if (id == null) {
    return
  }
  closeCanvasMenu()
  window.open(`${window.location.origin}/canvas/${id}`, '_blank', 'noopener')
}

function startRenameCanvas(id: number | null) {
  if (id == null) {
    return
  }
  const target = canvases.value.find((c) => c.id === id)
  if (!target) {
    return
  }
  canvasActionId.value = null
  renamingCanvasId.value = id
  canvasNameDraft.value = target.name
  nextTick(() => {
    const input = canvasMenuRef.value?.querySelector<HTMLInputElement>('.cm-rename')
    input?.focus()
    input?.select()
  })
}

function cancelCanvasRename() {
  renamingCanvasId.value = null
}

async function commitCanvasRename() {
  const id = renamingCanvasId.value
  if (!id) {
    return
  }
  renamingCanvasId.value = null
  const name = canvasNameDraft.value.trim()
  const target = canvases.value.find((c) => c.id === id)
  if (!name || !target || name === target.name) {
    return
  }
  try {
    const updated = await canvasApi.rename(id, name)
    target.name = updated.name
    if (id === canvasId.value) {
      canvasName.value = updated.name
    }
    notify('画布名已更新', 'success')
  } catch (e) {
    notifyError(apiErrorMessage(e))
  }
}

/** 取某张画布的图数据：当前画布直接序列化内存里的，别的画布现拉接口。 */
async function canvasGraph(id: number): Promise<{ nodes: CanvasNodeDto[]; edges: any[]; viewport: string }> {
  if (id === canvasId.value) {
    await save()
    return { nodes: serializeNodes(), edges: serializeEdges(), viewport: JSON.stringify(getViewport()) }
  }
  const detail = await canvasApi.detail(id)
  return {
    nodes: detail.nodes as CanvasNodeDto[],
    edges: detail.edges as any[],
    viewport: detail.canvas.viewport ?? ''
  }
}

async function duplicateCanvas(id: number | null) {
  if (id == null) {
    return
  }
  const source = canvases.value.find((c) => c.id === id)
  if (!source || !projectId.value || canvasBusy.value) {
    return
  }
  canvasBusy.value = true
  canvasActionId.value = null
  try {
    const graph = await canvasGraph(id)
    const created = await projectApi.createCanvas(projectId.value, `${source.name || '画布'} 副本`)
    await canvasApi.saveGraph(created.id, graph)
    canvases.value = await projectApi.canvases(projectId.value)
    closeCanvasMenu()
    await router.push(`/canvas/${created.id}`)
    notify('画布已复制', 'success')
  } catch (e) {
    notifyError(apiErrorMessage(e))
  } finally {
    canvasBusy.value = false
  }
}

async function exportCanvasById(id: number | null) {
  if (id == null) {
    return
  }
  const target = canvases.value.find((c) => c.id === id)
  canvasActionId.value = null
  if (exporting.value) {
    return
  }
  try {
    await ElMessageBox.confirm(
      `将把画布「${target?.name || '未命名'}」与全部素材打包成 zip 下载，素材较多时打包耗时较长。`,
      '导出画布',
      { confirmButtonText: '开始导出', cancelButtonText: '取消', type: 'info' }
    )
  } catch {
    return
  }
  exporting.value = true
  const loading = ElLoading.service({ text: '正在打包画布与素材…', background: 'rgba(10,10,20,0.72)' })
  try {
    await exportCanvasZip(id, target?.name || canvasName.value)
    notify('画布已导出为压缩包（含素材）', 'success')
  } catch (e) {
    notifyError(apiErrorMessage(e))
  } finally {
    loading.close()
    exporting.value = false
  }
}

async function removeCanvas(id: number | null) {
  if (id == null) {
    return
  }
  const target = canvases.value.find((c) => c.id === id)
  if (!target || !projectId.value) {
    return
  }
  canvasActionId.value = null
  try {
    await ElMessageBox.confirm(
      `删除画布「${target.name}」？画布上的节点和连线会一起删除，且不可恢复。`,
      '删除画布',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' }
    )
  } catch {
    return
  }
  const deletingCurrent = id === canvasId.value
  try {
    if (deletingCurrent) {
      // 先停掉自动保存，避免画布删掉后 watcher 又往旧 id 写图
      hydrated = false
      if (saveTimer) {
        clearTimeout(saveTimer)
        saveTimer = null
      }
    }
    await canvasApi.remove(id)
    canvases.value = await projectApi.canvases(projectId.value)
    closeCanvasMenu()
    notify('画布已删除', 'success')
    if (deletingCurrent) {
      const next = canvases.value[0]
      await router.push(next ? `/canvas/${next.id}` : '/projects')
    }
  } catch (e) {
    hydrated = true
    notifyError(apiErrorMessage(e))
  }
}

function onCanvasMenuPointerDown(event: PointerEvent) {
  if (!canvasMenuOpen.value) {
    return
  }
  const root = canvasMenuRef.value
  if (root && !root.contains(event.target as globalThis.Node)) {
    closeCanvasMenu()
  }
}

async function leaveCanvas() {
  await save()
  router.push('/projects')
}

function notify(message: string, kind: 'success' | 'error' | 'info' = 'info') {
  if (kind === 'success') {
    ElMessage.success(message)
  } else if (kind === 'error') {
    ElMessage.error(message)
  } else {
    ElMessage.info(message)
  }
}

/* ---------- 快捷键 ---------- */

function onKeydown(event: KeyboardEvent) {
  const target = event.target as HTMLElement | null
  const editing = !!target?.closest('input, textarea, select, [contenteditable="true"]')
  const meta = event.metaKey || event.ctrlKey

  // 提示词编辑 / 产物预览 / 节点信息弹窗打开时，画布快捷键（Delete / Esc / 组合键）一律让位，
  // 否则在弹窗里按 Delete 会把画布节点删掉。
  if (promptEditorOpen.value || previewOpen.value || infoOpen.value) {
    return
  }

  if (event.key === 'Escape') {
    addOpen.value = false
    appearanceOpen.value = false
    shortcutsOpen.value = false
    searchOpen.value = false
    menu.value.open = false
    groupMenuOpen.value = false
    batchConnectActive.value = false
    closeCanvasMenu()
    if (!editing) {
      applySelection([])
    }
    return
  }

  if (editing) {
    return
  }

  // 撤销/重做/复制/粘贴/全选：macOS 现在按焦点切换菜单（画布聚焦卸掉 Edit），
  // ⌘Z / ⌘C / ⌘V / ⌘A 能正常进到网页；输入框聚焦时 editing 已经提前 return，交给系统菜单。
  // 旧版 App 的菜单还挂着 Edit 时，⌘C 收不到 keydown，⌥⌘C 仍然兼容。
  // 一律用 event.code 判断：macOS 上按住 Option 时 event.key 会变成特殊字符（⌥C → ç）。
  if (meta && event.code === 'KeyZ') {
    event.preventDefault()
    event.shiftKey ? redo() : undo()
    return
  }
  if (meta && event.key.toLowerCase() === 'd') {
    event.preventDefault()
    duplicateSelection()
    return
  }
  if (meta && event.code === 'KeyC') {
    // 用户选中了页面文本（例如节点上的报错信息）：让浏览器原生复制，别抢去复制节点
    const selection = window.getSelection()
    if (selection && selection.toString().trim()) {
      return
    }
    event.preventDefault()
    copySelection()
    return
  }
  if (meta && event.code === 'KeyV') {
    event.preventDefault()
    pasteClipboard()
    return
  }
  if (meta && event.code === 'KeyA') {
    event.preventDefault()
    selectAll()
    return
  }
  if (meta && event.key.toLowerCase() === 'f') {
    event.preventDefault()
    toggleSearch()
    return
  }
  if (meta && event.key === '0') {
    event.preventDefault()
    fitAll()
    return
  }
  if (meta && event.key === 'Enter') {
    event.preventDefault()
    if (inspectedNode.value) {
      generate(inspectedNode.value.id)
    }
    return
  }
  if (event.key === 'Delete' || event.key === 'Backspace') {
    if (selectedIds.value.length) {
      event.preventDefault()
      deleteSelection()
    }
    return
  }
  // 空格按住 = 临时平移（Windows / macOS 一致）；在输入框里要留给空格本身
  if (event.code === 'Space' && !editing) {
    event.preventDefault()
    if (!holdSpace.value) {
      toolBeforeSpace.value = toolMode.value
      holdSpace.value = true
      toolMode.value = 'move'
    }
    return
  }
  if (event.key.toLowerCase() === 'v') {
    toolMode.value = 'box-select'
    return
  }
  if (event.key.toLowerCase() === 'h') {
    toolMode.value = 'move'
  }
}

function onKeyup(event: KeyboardEvent) {
  if (event.code === 'Space' && holdSpace.value) {
    holdSpace.value = false
    toolMode.value = toolBeforeSpace.value
  }
}

/* ---------- 提供给节点卡片 ---------- */

/** 截帧 / 提取音频 / 截取这类同步处理没有真实进度：按耗时曲线走到 92%，完成后补满。 */
const busyOps = reactive<Record<string, { label: string; percent: number }>>({})
const busyTimers = new Map<string, ReturnType<typeof setInterval>>()

function clearBusyTimer(nodeId: string) {
  const timer = busyTimers.get(nodeId)
  if (timer) {
    clearInterval(timer)
    busyTimers.delete(nodeId)
  }
}

function beginBusy(nodeId: string, label: string) {
  if (!nodeId) {
    return
  }
  clearBusyTimer(nodeId)
  busyOps[nodeId] = { label, percent: 4 }
  const timer = setInterval(() => {
    const current = busyOps[nodeId]
    if (!current) {
      clearBusyTimer(nodeId)
      return
    }
    current.percent = Math.min(92, current.percent + Math.max(1, Math.round((96 - current.percent) * 0.08)))
  }, 260)
  busyTimers.set(nodeId, timer)
}

function endBusy(nodeId: string) {
  clearBusyTimer(nodeId)
  const current = busyOps[nodeId]
  if (current) {
    current.percent = 100
    setTimeout(() => {
      delete busyOps[nodeId]
    }, 320)
  }
}

provide(CANVAS_BUSY, busyOps)

provide<CanvasActions>(CANVAS_ACTIONS, {
  generate,
  requestPublish: (nodeId: string) => {
    // 播放/加载失败时把「请求上云」发给素材所在的机器（经实时 op 通道）
    collab?.send({ k: 'need-publish', id: nodeId })
  },
  cancel: cancelRun,
  duplicate: duplicateNode,
  remove: removeNode,
  upload: (nodeId: string) => {
    selectedIds.value = [nodeId]
    triggerUpload()
  },
  download: downloadNode,
  saveToAssets: openAssetsForNode,
  preview: openPreview,
  info: openInfo,
  extractAudio: extractAudioNode,
  openStage3D: (nodeId: string) => {
    stage3dNodeId.value = nodeId
    stage3dOpen.value = true
  },
  upscale: createUpscaleNode,
  startUpscale: runUpscale,
  upscaleModels: upscaleModelPool,
  extractFrame: extractFrameNode,
  openTrim,
  fitMedia: fitNodeToMedia,
  focus: focusNode,
  useAsReference: () => notify('图生图参考还没接入，先在节点上挂素材', 'info'),
  ensureLink: (sourceId: string, targetId: string) => {
    if (!sourceId || !targetId || sourceId === targetId) {
      return
    }
    if (edges.value.some((edge) => edge.source === sourceId && edge.target === targetId)) {
      return
    }
    connectNodes(sourceId, targetId)
  },
  cutLink: (sourceId: string, targetId: string) => {
    if (!sourceId || !targetId) {
      return
    }
    const source = findNode(sourceId)
    const target = findNode(targetId)
    if (target && Array.isArray(target.data.references) && source?.data.url) {
      target.data.references = target.data.references.filter(
        (item: { url?: string }) => item?.url !== source.data.url
      )
    }
    const before = edges.value.length
    edges.value = edges.value.filter((edge) => !(edge.source === sourceId && edge.target === targetId))
    if (edges.value.length !== before) {
      commit()
    }
  },
  spawnFromShot,
  spawnBatch,
  batchGenerate,
  runWorkflow,
  importTextFile,
  viewNodeFile,
  addShot,
  removeShot,
  commit,
  resize: resizeNode,
  renameReferences,
  syncNodeRatio,
  zoom: currentZoom,
  ensureModels,
  modelsFor,
  get skills() {
    return enabledSkills.value
  },
  get theme() {
    return appearance.value.theme
  },
  get toolMode() {
    return toolMode.value
  },
  get selectionCount() {
    return selectedIds.value.length
  },
  get canEdit() {
    return canEdit.value
  },
  notify,
  reloadSkills,
  selectOnly: (nodeId: string) => (selectedIds.value = [nodeId]),
  viewportBusy: viewportMoving
})
</script>

<style scoped>
.file-input-hidden {
  display: none;
}

/* 文档全文预览：等宽、可滚动，长剧本也不会把弹窗撑爆 */
.file-preview {
  max-height: 60vh;
  overflow: auto;
  margin: 0;
  padding: 12px 14px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.03);
  color: #d8dbe2;
  font-family: 'SFMono-Regular', Consolas, monospace;
  font-size: 12px;
  line-height: 1.65;
  white-space: pre-wrap;
  word-break: break-word;
}

.open-progress {
  position: absolute;
  inset: 0;
  z-index: 40;
  display: grid;
  place-items: center;
  background: rgba(10, 11, 14, 0.55);
  backdrop-filter: blur(1px);
}
.op-card {
  min-width: 240px;
  padding: 18px 20px;
  border-radius: 14px;
  background: var(--el-bg-color, #1b1d23);
  border: 1px solid rgba(255, 255, 255, 0.08);
  box-shadow: 0 16px 40px rgba(0, 0, 0, 0.35);
  text-align: center;
}
.op-phase {
  margin: 0 0 10px;
  font-size: 13px;
  color: var(--el-text-color-regular, #a8abb2);
}
.op-bar {
  height: 6px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.08);
  overflow: hidden;
}
.op-bar i {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #7c5cff, #b18cff);
  transition: width 0.25s ease;
}
.op-pct {
  display: inline-block;
  margin-top: 8px;
  font-size: 12px;
  color: var(--el-text-color-secondary, #909399);
}

.ver-sync {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 16px;
  align-items: center;
  padding: 8px 10px;
  margin-bottom: 10px;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.04);
  font-size: 12px;
  color: var(--el-text-color-regular);
}
.ver-sync-line b {
  color: var(--el-text-color-primary);
}
.ver-sync-tag {
  padding: 1px 8px;
  border-radius: 999px;
  background: rgba(103, 194, 58, 0.16);
  color: #67c23a;
}
.ver-sync-tag.warn {
  background: rgba(230, 162, 60, 0.16);
  color: #e6a23c;
}

.canvas-root {
  position: relative;
  height: 100%;
  overflow: hidden;
  background: var(--cv-canvas);
  color: var(--cv-text);
  --cv-canvas: #141414;
  --cv-canvas-deep: #0d0e10;
  --cv-node: #1b1c20;
  --cv-node-border: rgba(255, 255, 255, 0.1);
  --cv-node-border-hover: rgba(255, 255, 255, 0.2);
  --cv-surface: rgba(255, 255, 255, 0.04);
  --cv-surface-2: rgba(255, 255, 255, 0.06);
  --cv-surface-3: rgba(255, 255, 255, 0.1);
  --cv-divider: rgba(255, 255, 255, 0.08);
  --cv-text: #e8eaf0;
  --cv-muted: #9aa0ad;
  --cv-faint: #6a707c;
  --cv-dashed: rgba(255, 255, 255, 0.16);
  --cv-dock: rgba(24, 25, 29, 0.88);
  --cv-popover: rgba(26, 27, 32, 0.95);
  /* 清单类弹层（模型下拉等）：背后是提示词大字，半透明会透出轮廓，必须用实色 */
  --cv-popover-solid: #1a1b20;
  --cv-tools: rgba(30, 31, 36, 0.97);
  --cv-node-shadow: 0 8px 22px rgba(0, 0, 0, 0.3);
  --cv-node-shadow-hover: 0 14px 34px rgba(0, 0, 0, 0.42);
  --cv-primary: #f0f1f5;
  --cv-primary-text: #14151a;
  --cv-accent: #a78bfa;
  --cv-accent-soft: rgba(167, 139, 250, 0.28);
  --cv-accent-line: rgba(167, 139, 250, 0.82);
  --cv-handle: #4b5160;
  --cv-edge: rgba(255, 255, 255, 0.3);
}

.canvas-root[data-theme='light'] {
  --cv-canvas: #f1f1ef;
  --cv-canvas-deep: #e7e7e4;
  --cv-node: #ffffff;
  --cv-node-border: rgba(17, 24, 39, 0.12);
  --cv-node-border-hover: rgba(17, 24, 39, 0.24);
  --cv-surface: #f7f7f5;
  --cv-surface-2: #efefec;
  --cv-surface-3: #e7e7e3;
  --cv-divider: rgba(17, 24, 39, 0.08);
  --cv-text: #17181c;
  --cv-muted: #5b6170;
  --cv-faint: #8a8f9b;
  --cv-dashed: rgba(17, 24, 39, 0.18);
  --cv-dock: rgba(255, 255, 255, 0.94);
  --cv-popover: rgba(255, 255, 255, 0.97);
  --cv-popover-solid: #ffffff;
  --cv-tools: rgba(255, 255, 255, 0.98);
  --cv-node-shadow: 0 4px 14px rgba(15, 23, 42, 0.08);
  --cv-node-shadow-hover: 0 10px 26px rgba(15, 23, 42, 0.14);
  --cv-primary: #17181c;
  --cv-primary-text: #ffffff;
  --cv-accent: #6d4aff;
  --cv-accent-soft: rgba(109, 74, 255, 0.16);
  --cv-accent-line: rgba(109, 74, 255, 0.75);
  --cv-handle: #b4b8c2;
  --cv-edge: rgba(17, 24, 39, 0.3);
}

.stage {
  position: absolute;
  inset: 0;
}

/** 拖动对齐参照线：贯穿整个画布的细线，醒目但不拦截交互。 */
/* 连线二次点击出现的剪刀：钉在点击位置，点一下断开关联 */
.edge-scissor {
  position: absolute;
  z-index: 46;
  display: grid;
  width: 30px;
  height: 30px;
  place-items: center;
  transform: translate(-50%, -50%);
  border: 1px solid var(--cv-accent-line);
  border-radius: 50%;
  background: var(--cv-popover);
  color: var(--cv-text);
  box-shadow: 0 6px 18px rgba(0, 0, 0, 0.45);
  cursor: pointer;
}

.edge-scissor:hover {
  background: rgba(239, 68, 68, 0.18);
  color: #f87171;
}

.snap-guide {
  position: absolute;
  z-index: 30;
  background: var(--cv-accent, #f65b8c);
  box-shadow: 0 0 0 0.5px rgba(246, 91, 140, 0.35);
  pointer-events: none;
}

.snap-guide.v {
  top: 0;
  bottom: 0;
  width: 1px;
  transform: translateX(-0.5px);
}

.snap-guide.h {
  left: 0;
  right: 0;
  height: 1px;
  transform: translateY(-0.5px);
}

/** 多选胶囊工具栏：浮在选区上方。 */
.selection-capsule {
  position: absolute;
  z-index: 240;
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 5px 8px;
  transform: translateX(-50%);
  border: 1px solid var(--cv-node-border);
  border-radius: 999px;
  background: var(--cv-dock);
  box-shadow: 0 10px 28px rgba(0, 0, 0, 0.35);
  backdrop-filter: blur(18px);
  pointer-events: auto;
  white-space: nowrap;
}

.cap-group {
  position: relative;
  display: flex;
  align-items: center;
  gap: 2px;
}

.cap-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 10px;
  border: 0;
  border-radius: 999px;
  background: transparent;
  color: var(--cv-text);
  font-size: 12px;
  cursor: pointer;
}

.cap-btn:hover {
  background: rgba(255, 255, 255, 0.08);
}

.cap-btn.strong {
  color: var(--cv-accent);
  font-weight: 600;
}

/* 删除是破坏性操作：悬停才点亮成红色，平时不抢视线 */
.cap-btn.danger {
  color: var(--cv-text-faint, var(--cv-dashed));
}

.cap-btn.danger:hover {
  background: rgba(239, 68, 68, 0.16);
  color: #f87171;
}

.cap-caret {
  display: grid;
  width: 16px;
  height: 22px;
  place-items: center;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--cv-muted);
  cursor: pointer;
}

.cap-caret:hover {
  background: rgba(255, 255, 255, 0.08);
}

.cap-divider {
  width: 1px;
  height: 16px;
  margin: 0 2px;
  background: var(--cv-node-border);
}

.cap-menu {
  position: absolute;
  top: calc(100% + 6px);
  left: 0;
  min-width: 120px;
  padding: 4px;
  border: 1px solid var(--cv-node-border);
  border-radius: 10px;
  background: var(--cv-dock);
  box-shadow: 0 12px 30px rgba(0, 0, 0, 0.4);
}

.cap-menu button {
  display: block;
  width: 100%;
  padding: 6px 10px;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--cv-text);
  font-size: 12px;
  text-align: left;
  cursor: pointer;
}

.cap-menu button:hover:not(:disabled) {
  background: rgba(255, 255, 255, 0.08);
}

.cap-menu button:disabled {
  color: var(--cv-muted);
  opacity: 0.5;
  cursor: not-allowed;
}

/** 选框右侧的批量关联 ⊕。 */
.selection-plus {
  position: absolute;
  z-index: 240;
  display: grid;
  width: 32px;
  height: 32px;
  place-items: center;
  transform: translate(-50%, -50%);
  border: 1px solid var(--cv-node-border);
  border-radius: 50%;
  background: var(--cv-dock);
  color: var(--cv-text);
  box-shadow: 0 8px 22px rgba(0, 0, 0, 0.35);
  cursor: pointer;
  pointer-events: auto;
}

.selection-plus:hover,
.selection-plus.on {
  border-color: var(--cv-accent-line);
  color: var(--cv-accent);
}

.stage :deep(.vue-flow__node) {
  padding: 0;
  border: 0;
  background: transparent;
  font-size: inherit;
  color: inherit;
  width: auto;
  /* Vue Flow 默认给节点挂 grab（张开的小手），静止时看着像可抓取的按钮；
     这里常态用箭头，只有真正拖动时才换成抓手。 */
  cursor: default;
}

.stage :deep(.vue-flow__node.dragging) {
  cursor: grabbing;
}

/* 空白画布同理：Vue Flow 在平移模式下挂 grab、框选模式下挂 pointer，
   两种都是小手。这里统一盖成箭头，只有真正拖动中才是抓手。 */
.stage :deep(.vue-flow__pane),
.stage :deep(.vue-flow__pane.draggable),
.stage :deep(.vue-flow__pane.selection),
.stage :deep(.vue-flow__pane.selection.draggable) {
  cursor: default;
}

.stage :deep(.vue-flow__pane.dragging) {
  cursor: grabbing;
}

/* 按住空格（或切到移动工具）时整块画布都是张开的小手，拖动中是抓紧的手 */
.canvas-root.space-pan .stage,
.canvas-root.space-pan :deep(.vue-flow__pane),
.canvas-root.space-pan :deep(.vue-flow__node) {
  cursor: grab;
}

.canvas-root.space-pan.is-panning .stage,
.canvas-root.space-pan :deep(.vue-flow__pane.dragging),
.canvas-root.space-pan :deep(.vue-flow__node.dragging) {
  cursor: grabbing;
}

/* 框选出来的那块矩形也是「可拖动整组」的抓手 */
.stage :deep(.vue-flow__nodesselection-rect) {
  cursor: default;
}

.stage :deep(.vue-flow__node.selected) {
  box-shadow: none;
  /* 选中节点置顶：节点上方的悬浮工具条（胶囊）不能被相邻节点盖住；
     数值只高于普通节点、低于协同光标/对齐线等 overlay */
  z-index: 10 !important;
}

/* 连线本身也给出「+」光标，和两端端口一致 */
.stage :deep(.vue-flow__edge) {
  cursor: crosshair;
}

.stage :deep(.vue-flow__edge-path) {
  stroke: var(--cv-edge);
  stroke-width: 1.5;
}

.stage :deep(.vue-flow__edge.selected .vue-flow__edge-path),
.stage :deep(.vue-flow__edge:hover .vue-flow__edge-path) {
  stroke: var(--cv-accent);
  stroke-width: 1.8;
}

.stage :deep(.vue-flow__connection-path) {
  stroke: var(--cv-accent);
  stroke-width: 1.6;
}

.stage :deep(.vue-flow__selection) {
  border: 1px solid var(--cv-accent-line);
  background: var(--cv-accent-soft);
}

/* 背景只负责画网格：不接收指针事件，否则框选的 pointerdown 落在 svg 上，
   Vue Flow 判定 target 不是 pane 就直接放弃框选。 */
.stage :deep(.vue-flow__background) {
  pointer-events: none;
}

.stage :deep(.vue-flow__minimap) {
  right: 14px;
  bottom: 16px;
  overflow: hidden;
  border: 1px solid var(--cv-node-border);
  border-radius: 9px;
  background: var(--cv-canvas-deep) !important;
}

.empty-hint {
  position: absolute;
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%);
  text-align: center;
  pointer-events: none;
}

.empty-title {
  color: var(--cv-muted);
  font-size: 15px;
  font-weight: 600;
}

.empty-desc {
  margin-top: 6px;
  color: var(--cv-faint);
  font-size: 12px;
}

.empty-actions {
  display: flex;
  gap: 8px;
  justify-content: center;
  margin-top: 14px;
  pointer-events: auto;
}

.empty-actions button {
  height: 30px;
  padding: 0 12px;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-dock);
  color: var(--cv-text);
  font-size: 12px;
  cursor: pointer;
}

.empty-actions button:hover {
  border-color: var(--cv-accent-line);
}

.drop-mask {
  position: absolute;
  inset: 16px;
  z-index: 40;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  border: 1.5px dashed var(--cv-accent-line);
  border-radius: 16px;
  background: rgba(20, 20, 20, 0.55);
  color: var(--cv-text);
  backdrop-filter: blur(3px);
  pointer-events: none;
}

.drop-mask p {
  font-size: 14px;
  font-weight: 600;
}

.drop-mask span {
  color: var(--cv-muted);
  font-size: 11.5px;
}

/* 顶栏 */
.topbar {
  position: absolute;
  top: 12px;
  right: 12px;
  left: 12px;
  z-index: 18;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  pointer-events: none;
}

.tb-left,
.tb-right {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 40px;
  padding: 0 6px;
  border: 1px solid var(--cv-node-border);
  border-radius: 12px;
  background: var(--cv-dock);
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.3);
  backdrop-filter: blur(18px);
  pointer-events: auto;
}

.tb-icon {
  display: grid;
  width: 28px;
  height: 28px;
  place-items: center;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--cv-muted);
  cursor: pointer;
}

.tb-icon:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.crumb {
  display: flex;
  align-items: center;
  gap: 6px;
  padding-right: 4px;
}

.crumb strong {
  font-size: 12.5px;
}

/* 点一下项目名就地改名 */
.crumb-name {
  padding: 2px 5px;
  border-radius: 6px;
  cursor: text;
}

.crumb-name:hover {
  background: var(--cv-surface-3);
}

.crumb-input {
  width: 180px;
  height: 24px;
  padding: 0 6px;
  border: 1px solid var(--cv-accent-line);
  border-radius: 6px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-size: 12.5px;
  font-weight: 600;
  outline: none;
}

.slash {
  color: var(--cv-faint);
  font-size: 11px;
}

.tb-canvas {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 26px;
  padding: 0 8px;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 12px;
  cursor: pointer;
}

.tb-canvas:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.tb-canvas.open {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

/* ---------- 画布下拉：新建 + 列表 + 每张画布的管理菜单 ---------- */

.canvas-switch {
  position: relative;
  display: flex;
  align-items: center;
}

.canvas-menu {
  position: absolute;
  top: calc(100% + 10px);
  left: -8px;
  z-index: 240;
  width: 300px;
  padding: 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 16px;
  background: var(--cv-popover);
  box-shadow: 0 26px 60px rgba(0, 0, 0, 0.46);
  backdrop-filter: blur(20px);
  color: var(--cv-text);
}

.cm-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 6px 8px 8px 10px;
}

.cm-head > span {
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 0.02em;
}

.cm-add {
  display: grid;
  width: 30px;
  height: 30px;
  place-items: center;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--cv-text);
  cursor: pointer;
}

.cm-add:hover:not(:disabled) {
  background: var(--cv-surface-3);
}

.cm-add:disabled {
  opacity: 0.4;
  cursor: default;
}

.cm-list {
  display: flex;
  max-height: min(58vh, 420px);
  flex-direction: column;
  gap: 2px;
  overflow-y: auto;
  overscroll-behavior: contain;
}

.cm-row {
  position: relative;
  display: flex;
  height: 44px;
  align-items: center;
  gap: 4px;
  padding: 0 4px 0 10px;
  border-radius: 10px;
}

.cm-row:hover,
.cm-row.renaming {
  background: var(--cv-surface-2);
}

.cm-row.current {
  background: var(--cv-surface-3);
}

.cm-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--cv-text);
  font-size: 14px;
  text-align: left;
  text-overflow: ellipsis;
  white-space: nowrap;
  cursor: pointer;
}

.cm-rename {
  flex: 1;
  min-width: 0;
  height: 30px;
  padding: 0 8px;
  border: 1px solid var(--cv-accent-line);
  border-radius: 7px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-size: 13.5px;
  outline: none;
}

.cm-end {
  display: flex;
  align-items: center;
  gap: 2px;
}

.cm-check {
  color: var(--cv-text);
}

.cm-more {
  display: grid;
  width: 28px;
  height: 28px;
  place-items: center;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--cv-muted);
  cursor: pointer;
  opacity: 0;
  transition: opacity 0.12s ease;
}

.cm-row:hover .cm-more,
.cm-row.current .cm-more,
.cm-more:hover {
  opacity: 1;
}

.cm-more:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

.cm-actions {
  position: absolute;
  top: -6px;
  left: calc(100% + 6px);
  z-index: 2;
  display: flex;
  width: 152px;
  flex-direction: column;
  padding: 6px;
  border: 1px solid var(--cv-node-border);
  border-radius: 12px;
  background: var(--cv-popover);
  box-shadow: 0 18px 44px rgba(0, 0, 0, 0.45);
  backdrop-filter: blur(18px);
}

.cm-actions button {
  height: 36px;
  padding: 0 10px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--cv-text);
  font-size: 13px;
  text-align: left;
  cursor: pointer;
}

.cm-actions button:hover:not(:disabled) {
  background: var(--cv-surface-3);
}

.cm-actions button.danger {
  color: #f87171;
}

.cm-actions button:disabled {
  opacity: 0.4;
  cursor: default;
}

.cm-empty {
  margin: 0;
  padding: 18px 10px;
  color: var(--cv-faint);
  font-size: 12px;
  text-align: center;
}

/* 在线成员：小圆点 + 头像，靠 tooltip 看名字，不抢主操作区的位置 */
.collab-strip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 0 8px 0 6px;
  height: 26px;
  border: 1px solid var(--cv-node-border);
  border-radius: 999px;
  background: var(--cv-tools);
}

.collab-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #6b7280;
}

.collab-dot.online {
  background: #34d399;
  box-shadow: 0 0 0 3px rgba(52, 211, 153, 0.16);
}

.collab-dot.connecting {
  background: #fbbf24;
  animation: save-pulse 1s infinite;
}

.collab-avatar {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border-radius: 50%;
  color: #fff;
  font-size: 10px;
  font-weight: 600;
  line-height: 1;
}

.collab-more {
  color: var(--cv-faint);
  font-size: 10px;
}

.save {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0 6px;
  color: var(--cv-faint);
  font-size: 11px;
  white-space: nowrap;
}

.save i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #3ddc97;
}

.save.dirty i {
  background: #f5b544;
}

.save.saving i {
  background: var(--cv-accent);
  animation: save-pulse 1s infinite;
}

.save.conflict {
  color: #ff9f7a;
}

.save.conflict i {
  background: #ff6b57;
}

/* 版本冲突条：和左右两块工具条同高，插在顶栏中间 */
.tb-conflict {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 34px;
  margin: 0 auto;
  padding: 0 10px;
  border: 1px solid rgba(255, 107, 87, 0.45);
  border-radius: 10px;
  background: rgba(60, 20, 18, 0.72);
  color: #ffc4b5;
  font-size: 12px;
  backdrop-filter: blur(18px);
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.3);
  pointer-events: auto;
}

.tb-conflict button {
  height: 22px;
  padding: 0 8px;
  border: 1px solid rgba(255, 196, 181, 0.35);
  border-radius: 7px;
  background: rgba(255, 255, 255, 0.06);
  color: #ffd9ce;
  font-size: 11px;
  cursor: pointer;
}

.tb-conflict button:hover {
  background: rgba(255, 255, 255, 0.14);
}

.tb-conflict button.danger {
  border-color: rgba(255, 107, 87, 0.55);
  color: #ffb4a4;
}

@keyframes save-pulse {
  50% {
    opacity: 0.3;
  }
}

.tb-btn {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 28px;
  padding: 0 9px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--cv-muted);
  font-size: 11.5px;
  cursor: pointer;
}

/* 协作按钮上的待审角标：有新加入申请时提醒创建者 */
.tb-btn.has-badge {
  color: var(--cv-text);
}

.tb-count {
  position: absolute;
  top: -4px;
  right: -3px;
  min-width: 15px;
  height: 15px;
  padding: 0 4px;
  border-radius: 8px;
  background: #f87171;
  color: #fff;
  font-size: 9.5px;
  font-weight: 700;
  line-height: 15px;
  text-align: center;
}

.tb-btn:hover {
  background: var(--cv-surface-3);
  color: var(--cv-text);
}

/* Agent 是这排里唯一的主动作，给渐变和一点光晕，一眼能找到 */
.tb-agent {
  display: inline-flex;
  height: 28px;
  align-items: center;
  gap: 6px;
  padding: 0 11px 0 5px;
  border: 0;
  border-radius: 9px;
  background: linear-gradient(135deg, #7c5cff, #38bdc1);
  color: #fff;
  font-family: inherit;
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.01em;
  cursor: pointer;
  box-shadow: 0 5px 16px rgba(124, 92, 255, 0.3);
}

.tb-agent:hover {
  filter: brightness(1.07);
}

.tb-agent.on {
  box-shadow: 0 0 0 1px rgba(255, 255, 255, 0.24) inset, 0 6px 20px rgba(56, 189, 193, 0.42);
}

.tb-agent .orb {
  display: grid;
  width: 19px;
  height: 19px;
  place-items: center;
  border-radius: 6px;
  background: rgba(255, 255, 255, 0.2);
}

.tb-agent .live {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: #d9fff8;
  box-shadow: 0 0 0 3px rgba(255, 255, 255, 0.16);
}

/* 缩放条 */
.zoom-slot {
  position: absolute;
  bottom: 16px;
  left: 14px;
  z-index: 18;
}

/* 底部 Dock */
.dock-slot {
  position: absolute;
  bottom: 16px;
  left: 50%;
  z-index: 20;
  transform: translateX(-50%);
}

/* 剧集工作台：画布与顶栏给右栏让位，底部让出状态条 */
.is-studio .stage {
  right: 320px;
}

/* 任务胶囊是 stage 的子节点：工作台模式下往下让出步骤条那一行 */
.is-studio :deep(.task-capsule) {
  top: 104px;
}

.is-studio .dock-slot {
  bottom: 42px;
}

.is-studio .zoom-slot {
  bottom: 42px;
}

/* 第 1 步的剧本输入与模型选择（放在引导卡插槽里，样式归父组件作用域） */
.studio-script-input {
  width: 100%;
  padding: 8px 10px;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font: inherit;
  font-size: 12px;
  line-height: 1.65;
  resize: vertical;
}

.studio-script-input:focus {
  border-color: var(--cv-accent-line);
  outline: none;
}

.studio-bands {
  display: flex;
  gap: 6px;
}

.studio-band-ask {
  margin-top: 12px;
}

.studio-band {
  flex: 1;
  padding: 8px 4px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  background: var(--cv-surface-2);
  color: var(--cv-text);
  font-size: 12px;
  cursor: pointer;
}

/* 两个选项未选时也给不同底色：一眼能看出这是两个可选项，不是一块 */
.studio-band.band-a {
  border-color: rgba(167, 139, 250, 0.45);
  background: rgba(167, 139, 250, 0.16);
}

.studio-band.band-b {
  border-color: rgba(93, 196, 255, 0.45);
  background: rgba(93, 196, 255, 0.16);
}

.studio-band.band-c {
  border-color: rgba(74, 222, 128, 0.45);
  background: rgba(74, 222, 128, 0.16);
}

/* hover 只提亮、不换成弹窗底色：一换就分不出这是可选项 */
.studio-band:hover {
  border-color: var(--cv-accent-line);
  filter: brightness(1.18);
}

.studio-band.on,
.studio-band.on.band-a,
.studio-band.on.band-b,
.studio-band.on.band-c {
  border-color: var(--cv-primary);
  background: var(--cv-primary);
  color: var(--cv-primary-text);
  font-weight: 600;
}

/* 第 4 步：集/场列表，每行一个「分镜」按钮 */
.studio-chunks {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.studio-chunk {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 6px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  background: var(--cv-surface);
  font-size: 11.5px;
}

.sc-no {
  flex: none;
  color: var(--cv-accent);
}

.sc-title {
  flex: 1;
  overflow: hidden;
  color: var(--cv-muted);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sc-count {
  flex: none;
  color: var(--cv-faint);
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
}

.sc-done {
  flex: none;
  color: #3ddc97;
  font-size: 10.5px;
  font-style: normal;
}

.sc-btn {
  flex: none;
  padding: 3px 9px;
  border: 1px solid var(--cv-node-border);
  border-radius: 6px;
  background: var(--cv-surface-2);
  color: var(--cv-text);
  font-size: 11.5px;
  cursor: pointer;
}

.sc-btn:hover {
  border-color: var(--cv-node-border-hover);
  background: var(--cv-surface-3);
}

/* 三类资产各自的前后缀：一行一类，两个输入并排 */
.studio-kind-prompts {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.studio-kind-prompt {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--cv-divider);
}

.studio-kind-prompt:last-child {
  padding-bottom: 0;
  border-bottom: 0;
}

/* 前缀/后缀常是一整段描述：独立的多行框（不继承单行输入框的固定高度） */
.studio-area {
  width: 100%;
  min-height: 46px;
  padding: 6px 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-family: inherit;
  font-size: 11.5px;
  line-height: 1.55;
  resize: vertical;
}

.studio-area:focus {
  border-color: var(--cv-accent-line);
  outline: none;
}

.skp-label {
  font-weight: 500;
}

.skp-label {
  color: var(--cv-muted);
  font-size: 11.5px;
}


.studio-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.studio-kinds {
  display: flex;
  gap: 8px;
}

.studio-kind {
  display: flex;
  flex: 1;
  align-items: center;
  gap: 5px;
  padding: 6px 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-size: 12px;
  cursor: pointer;
}

.studio-kind input {
  margin: 0;
  accent-color: var(--cv-accent);
}

.studio-kind em {
  margin-left: auto;
  color: var(--cv-faint);
  font-size: 11px;
  font-style: normal;
}

.studio-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
  color: var(--cv-muted);
  font-size: 11.5px;
}

.studio-select {
  height: 30px;
  padding: 0 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-size: 12px;
}

.studio-tip {
  margin: 0;
  color: #e6a23c;
  font-size: 11.5px;
  line-height: 1.6;
}

/* 引导卡里的生成进度：不点开节点也能看跑到哪一步 */
.studio-progress {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 10px;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-surface);
}

.sp-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  color: var(--cv-text);
  font-size: 12px;
}

.sp-head em {
  color: var(--cv-accent);
  font-style: normal;
  font-variant-numeric: tabular-nums;
}

.sp-track {
  height: 6px;
  overflow: hidden;
  border-radius: 3px;
  background: var(--cv-surface-3);
}

.sp-track i {
  display: block;
  height: 100%;
  background: var(--cv-accent);
  transition: width 0.3s ease;
}

.sp-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  color: var(--cv-faint);
  font-size: 11px;
}

.sp-hint {
  max-width: 70%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 模型停下问话：冲突说明 + 人给决定的地方 */
.studio-conflict {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 10px;
  border: 1px solid rgba(230, 162, 60, 0.45);
  border-radius: 8px;
  background: rgba(230, 162, 60, 0.1);
}

.studio-script-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  color: var(--cv-faint);
  font-size: 11.5px;
}

.studio-link {
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--cv-accent);
  font-size: 11.5px;
  text-align: left;
  cursor: pointer;
}

.studio-link:hover {
  text-decoration: underline;
}

.studio-secondary {
  width: 100%;
  padding: 7px 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-surface-2);
  color: var(--cv-text);
  font-size: 12px;
  cursor: pointer;
}

.studio-secondary:hover {
  border-color: var(--cv-node-border-hover);
  background: var(--cv-surface-3);
}

/* 弹窗底部并排按钮：studio-secondary 默认整宽，这里按内容平分会话框 */
.studio-dialog-actions {
  display: flex;
  gap: 8px;
}

.studio-dialog-actions .studio-secondary {
  width: auto;
  flex: 1;
}

.studio-dialog-actions .studio-action-main {
  border-color: transparent;
  background: var(--cv-primary);
  color: var(--cv-primary-text);
  font-weight: 600;
}

.studio-conflict-hint {
  margin: 0;
  color: var(--cv-muted);
  font-size: 11.5px;
  line-height: 1.6;
}

.studio-history {
  display: flex;
  flex-direction: column;
  gap: 14px;
  max-height: 60vh;
  overflow-y: auto;
}

.studio-history-row {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.studio-history-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  color: var(--cv-muted);
  font-size: 12px;
}

.studio-history-text {
  margin: 0;
  max-height: 180px;
  padding: 8px 10px;
  overflow-y: auto;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font: inherit;
  font-size: 12px;
  line-height: 1.65;
  white-space: pre-wrap;
}

.studio-conflict-title {
  margin: 0;
  color: #e6a23c;
  font-size: 12px;
  font-weight: 600;
}

.studio-conflict-text {
  margin: 0;
  color: var(--cv-text);
  font-size: 12px;
  line-height: 1.65;
  white-space: pre-wrap;
}

.studio-status {
  position: absolute;
  right: 320px;
  bottom: 0;
  left: 0;
  z-index: 17;
  display: flex;
  align-items: center;
  gap: 14px;
  height: 26px;
  padding: 0 14px;
  border-top: 1px solid var(--cv-divider);
  background: var(--cv-canvas-deep);
  color: var(--cv-muted);
  font-size: 11.5px;
}

.studio-status .ss-mode {
  margin-left: auto;
  color: var(--cv-faint);
}

@media (max-width: 1180px) {
  .is-studio .stage {
    right: 260px;
  }

  .is-studio .dock-slot {
    bottom: 42px;
  }

  .studio-status {
    right: 260px;
  }
}

.dock-popover {
  position: absolute;
  bottom: 54px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 3;
}

/* 节点搜索 */
.node-search {
  position: absolute;
  top: 64px;
  left: 50%;
  z-index: 24;
  width: 300px;
  overflow: hidden;
  border: 1px solid var(--cv-node-border);
  border-radius: 12px;
  background: var(--cv-popover);
  box-shadow: 0 18px 44px rgba(0, 0, 0, 0.42);
  transform: translateX(-50%);
  backdrop-filter: blur(18px);
}

.search-row {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 34px;
  padding: 0 9px;
  border-bottom: 1px solid var(--cv-divider);
  color: var(--cv-faint);
}

.search-row input {
  flex: 1;
  min-width: 0;
  border: 0;
  background: transparent;
  color: var(--cv-text);
  font-size: 12px;
  outline: none;
}

.search-row button {
  display: grid;
  width: 20px;
  height: 20px;
  place-items: center;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--cv-muted);
  cursor: pointer;
}

.search-item {
  display: flex;
  width: 100%;
  align-items: center;
  gap: 7px;
  height: 32px;
  padding: 0 10px;
  border: 0;
  background: transparent;
  color: var(--cv-text);
  font-size: 12px;
  text-align: left;
  cursor: pointer;
}

.search-item:hover {
  background: var(--cv-surface-3);
}

.search-item .dot {
  width: 6px;
  height: 6px;
  border-radius: 2px;
}

.search-item .name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.search-item em {
  color: var(--cv-faint);
  font-size: 10px;
  font-style: normal;
}

.search-empty {
  padding: 14px;
  color: var(--cv-faint);
  font-size: 11px;
  text-align: center;
}

/* 素材抽屉 */
.drawer-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 10px;
}

.dtab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 30px;
  padding: 0 11px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: var(--muted);
  font-family: inherit;
  font-size: 12.5px;
  cursor: pointer;
}

.dtab em {
  padding: 0 5px;
  border-radius: 5px;
  background: var(--surface-2, rgba(255, 255, 255, 0.06));
  color: inherit;
  font-size: 10.5px;
  font-style: normal;
  line-height: 16px;
}

.dtab.on {
  border-color: var(--border);
  background: var(--surface);
  color: var(--text);
  font-weight: 600;
}

.dbar-up {
  display: inline-flex;
  height: 30px;
  align-items: center;
  gap: 5px;
  margin-left: auto;
  padding: 0 11px;
  border: 1px solid var(--border);
  border-radius: 8px;
  color: var(--text);
  font-size: 12px;
  cursor: pointer;
}

.dbar-up:hover {
  border-color: var(--accent);
}

.drawer-hint {
  margin-bottom: 12px;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.7;
}

.asset-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 12px;
}

.asset {
  overflow: hidden;
  border: 1px solid var(--border);
  border-radius: 11px;
  background: var(--surface);
  cursor: pointer;
}

.asset:hover {
  border-color: var(--accent);
}

.asset.picked {
  border-color: var(--accent);
  box-shadow: 0 0 0 1px var(--accent) inset;
}

.asset-thumb {
  position: relative;
  aspect-ratio: 16 / 9;
  background: #0f1115;
}

.asset-thumb img,
.asset-thumb video {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.asset-tag {
  position: absolute;
  top: 7px;
  left: 7px;
  padding: 1px 6px;
  border-radius: 5px;
  background: rgba(0, 0, 0, 0.55);
  color: #e8ecf4;
  font-size: 10px;
  line-height: 16px;
  backdrop-filter: blur(6px);
}

.asset-in {
  position: absolute;
  right: 7px;
  bottom: 7px;
  padding: 1px 6px;
  border-radius: 5px;
  background: rgba(56, 189, 193, 0.9);
  color: #04201f;
  font-size: 10px;
  font-weight: 600;
  line-height: 16px;
}
.asset-add {
  position: absolute;
  right: 6px;
  bottom: 6px;
  padding: 1px 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 999px;
  background: rgba(20, 22, 28, 0.82);
  color: var(--cv-text);
  font-size: 10.5px;
  line-height: 18px;
  cursor: pointer;
  z-index: 2;
}
.asset-add:hover {
  border-color: var(--el-color-primary);
  color: var(--el-color-primary);
}

.asset-ph {
  display: flex;
  height: 100%;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  color: #6d7380;
  font-size: 11px;
}

.asset p {
  overflow: hidden;
  padding: 8px 9px;
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.asset-empty {
  grid-column: 1 / -1;
  padding: 30px 8px;
  color: var(--muted);
  font-size: 12.5px;
  line-height: 1.8;
  text-align: center;
}

/* 连线 / 拖拽中的连线：线宽按屏幕像素算，缩放画布时不会越缩越细（对齐 libTV） */
:deep(.vue-flow__edge-path),
:deep(.vue-flow__connection-path) {
  vector-effect: non-scaling-stroke;
}
.wm-dialog {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.wm-label {
  margin: 0;
  color: var(--cv-muted);
  font-size: 12px;
}

.wm-textarea {
  width: 100%;
  min-height: 180px;
  padding: 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 8px;
  background: var(--cv-surface-2);
  color: var(--cv-text);
  font-size: 12px;
  line-height: 1.6;
  resize: vertical;
}

.wm-result {
  max-height: 180px;
  margin: 0;
  padding: 8px;
  overflow: auto;
  border-radius: 8px;
  background: var(--cv-surface-2);
  color: var(--cv-text);
  font-size: 11px;
  white-space: pre-wrap;
}

.wm-error {
  margin: 0;
  color: #f87171;
  font-size: 12px;
}

.wm-tip {
  margin: 0;
  color: var(--cv-muted);
  font-size: 11px;
}
</style>

<style>
/* 拖动期间关掉节点卡片的过渡与毛玻璃：资产多时这两项会让每帧重绘成倍放大。 */
.canvas-root.is-dragging .cv-node,
.canvas-root.is-dragging .node-tools,
.canvas-root.is-panning .cv-node,
.canvas-root.is-panning .node-tools {
  transition: none !important;
  backdrop-filter: none !important;
}
/* 平移/缩放时所有浮层统一去掉毛玻璃：否则视口每帧变化都要重新采样整块背景。 */
.canvas-root.is-panning * {
  backdrop-filter: none !important;
}

/* 节点预览 / 信息弹窗：dialog 挂到 body，故用全局样式。 */
.node-preview-dialog,
.node-info-dialog {
  border-radius: 14px;
}

/* 预览弹窗宽度跟着图片比例走，避免左右两条空白 */
.node-preview-dialog {
  width: fit-content !important;
  max-width: 94vw;
}

.node-preview-dialog .el-dialog__body,
.node-info-dialog .el-dialog__body {
  padding-top: 8px;
}

.collab-modes {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.collab-mode {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 14px;
  border: 1px solid var(--cv-node-border);
  border-radius: 12px;
  background: var(--cv-surface);
  color: var(--cv-text);
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s;
}

.collab-mode:hover:not(:disabled) {
  border-color: var(--cv-accent-line);
  background: var(--cv-surface-2);
}

.collab-mode:disabled {
  opacity: 0.55;
  cursor: wait;
}

.collab-mode .cm-ico {
  flex: none;
  font-size: 22px;
  line-height: 1;
}

.collab-mode .cm-body {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 5px;
}

.collab-mode .cm-body strong {
  font-size: 13.5px;
}

.collab-mode .cm-body small {
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.6;
}

.invite-result {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 4px 2px;
}

.invite-result p {
  margin: 0;
  color: var(--cv-text);
  font-size: 12.5px;
  line-height: 1.7;
}

.invite-result .invite-note {
  color: var(--muted);
  font-size: 11px;
}

.invite-code {
  padding: 16px;
  border: 1px dashed var(--cv-accent-line);
  border-radius: 10px;
  background: var(--cv-surface-2);
  color: var(--cv-accent);
  font-size: 28px;
  font-weight: 700;
  letter-spacing: 6px;
  text-align: center;
  user-select: all;
}

.invite-input {
  height: 40px;
  padding: 0 12px;
  border: 1px solid var(--cv-node-border);
  border-radius: 9px;
  background: var(--cv-surface);
  color: var(--cv-text);
  font-size: 15px;
  letter-spacing: 3px;
  outline: none;
  text-transform: uppercase;
}

.invite-input:focus {
  border-color: var(--cv-accent-line);
}

/* 等待创建者批准：三个呼吸的小点，避免弹窗看着像卡住 */
.waiting-dots {
  display: inline-flex;
  gap: 5px;
  padding: 2px 0;
}

.waiting-dots i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--cv-accent);
  animation: waiting-dot 1.2s ease-in-out infinite;
}

.waiting-dots i:nth-child(2) {
  animation-delay: 0.15s;
}

.waiting-dots i:nth-child(3) {
  animation-delay: 0.3s;
}

@keyframes waiting-dot {
  0%,
  100% {
    opacity: 0.25;
    transform: scale(0.85);
  }
  50% {
    opacity: 1;
    transform: scale(1);
  }
}

.invite-copy {
  align-self: flex-start;
  height: 34px;
  padding: 0 16px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: var(--cv-primary);
  color: var(--cv-primary-text);
  font-size: 12.5px;
  cursor: pointer;
}

.invite-copy:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.np-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.np-title {
  overflow: hidden;
  font-size: 14px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.np-close {
  display: inline-flex;
  width: 28px;
  height: 28px;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--cv-node-border, rgba(255, 255, 255, 0.14));
  border-radius: 7px;
  background: rgba(127, 127, 127, 0.16);
  color: var(--cv-text, #fff);
  cursor: pointer;
}

.np-close:hover {
  background: rgba(127, 127, 127, 0.16);
}

.np-stage {
  display: flex;
  max-height: 76vh;
  align-items: center;
  justify-content: center;
  overflow: auto;
  border-radius: 10px;
  background: var(--cv-canvas-deep, #0d0e10);
}

.np-stage img,
.np-stage video {
  display: block;
  max-width: 100%;
  max-height: 76vh;
  object-fit: contain;
}

/* 视频按自身尺寸显示（不放大、不铺满固定 1280），超出视口时按比例收缩 */
.np-stage video {
  width: auto;
  max-width: 92vw;
  max-height: 76vh;
  border-radius: 10px;
  background: #000;
}

.np-stage audio {
  width: 560px;
  max-width: 86vw;
  padding: 20px;
}

/* 图片预览：容器跟随图片尺寸（受视口约束），靠 transform 缩放与拖动 */
.np-stage.zoomable {
  position: relative;
  display: flex;
  width: fit-content;
  max-width: 92vw;
  height: auto;
  max-height: 76vh;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  border-radius: 10px;
  background: transparent;
  touch-action: none;
  cursor: zoom-in;
}

.np-stage.zoomable.zoomed {
  cursor: grab;
}

.np-stage.zoomable.dragging {
  cursor: grabbing;
}

.np-stage.zoomable img {
  display: block;
  width: auto;
  height: auto;
  max-width: 92vw;
  max-height: 76vh;
  object-fit: contain;
  transform-origin: center center;
  user-select: none;
  transition: transform 0.1s ease-out;
}

.np-stage.zoomable.dragging img {
  transition: none;
}

/* 版本胶片条：大图下面一条小图，当前版描边高亮，hover 出右上角移除键 */
.np-filmstrip {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  justify-content: center;
  padding: 10px 2px 2px;
}

.np-ver {
  position: relative;
  flex: none;
}

.np-ver-pick {
  position: relative;
  display: block;
  width: 56px;
  height: 56px;
  overflow: hidden;
  padding: 0;
  border: 2px solid transparent;
  border-radius: 8px;
  background: var(--cv-surface-3, rgba(127, 127, 127, 0.12));
  cursor: pointer;
  opacity: 0.72;
  transition: opacity 0.12s ease, border-color 0.12s ease, transform 0.12s ease;
}

.np-ver-pick:hover {
  opacity: 1;
  transform: translateY(-1px);
}

.np-ver.active .np-ver-pick {
  border-color: var(--cv-accent-line, #a78bfa);
  opacity: 1;
}

.np-ver-pick img,
.np-ver-pick video {
  width: 100%;
  height: 100%;
  object-fit: cover;
  pointer-events: none;
}

.np-ver-audio {
  display: grid;
  width: 100%;
  height: 100%;
  place-items: center;
  color: var(--cv-muted, #9aa0ad);
}

/* 序号：左下角黑底小标，和参考界面一致 */
.np-ver-pick em {
  position: absolute;
  bottom: 2px;
  left: 2px;
  padding: 0 3px;
  border-radius: 3px;
  background: rgba(0, 0, 0, 0.68);
  color: #fff;
  font-size: 10px;
  font-style: normal;
  font-weight: 500;
  line-height: 14px;
  font-variant-numeric: tabular-nums;
}

/* 移除键：默认藏着，hover 小图才出现，避免误点 */
.np-ver-del {
  position: absolute;
  top: -6px;
  right: -6px;
  display: none;
  width: 18px;
  height: 18px;
  place-items: center;
  padding: 0;
  border: 1px solid var(--cv-node-border, rgba(17, 24, 39, 0.16));
  border-radius: 50%;
  background: var(--cv-surface, #fff);
  color: var(--cv-text, #1f2937);
  cursor: pointer;
}

.np-ver:hover .np-ver-del {
  display: grid;
}

.np-ver-del:hover {
  border-color: #f87171;
  color: #f87171;
}

.np-zoom {
  display: flex;
  align-items: center;
  gap: 6px;
}

.np-zoom-btn {
  display: inline-flex;
  width: 28px;
  height: 28px;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--cv-node-border, rgba(17, 24, 39, 0.12));
  border-radius: 7px;
  background: transparent;
  color: inherit;
  font-size: 15px;
  line-height: 1;
  cursor: pointer;
}

.np-zoom-btn:hover {
  background: rgba(127, 127, 127, 0.12);
}

.np-zoom-val {
  min-width: 44px;
  text-align: center;
  font-variant-numeric: tabular-nums;
}

.np-hint {
  margin-left: 4px;
  color: var(--cv-muted, #9aa0ad);
  font-size: 11.5px;
}

.np-btn.sm {
  height: 26px;
  padding: 0 10px;
}

.np-empty {
  padding: 48px 0;
  color: var(--cv-muted, #9aa0ad);
  text-align: center;
}

.np-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  color: var(--cv-muted, #9aa0ad);
  font-size: 12px;
}

.np-btn {
  height: 30px;
  padding: 0 16px;
  border: 1px solid var(--cv-node-border, rgba(17, 24, 39, 0.12));
  border-radius: 7px;
  background: transparent;
  color: inherit;
  font-size: 12px;
  cursor: pointer;
}

.np-btn:hover {
  background: rgba(127, 127, 127, 0.12);
}

.np-btn.primary {
  border-color: transparent;
  background: var(--cv-accent, #4c8dff);
  color: #fff;
}

.np-btn.primary:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

/* 云端历史版本 */
.export-types {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 14px 0;
}

.export-type {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--border, rgba(255, 255, 255, 0.1));
  border-radius: 10px;
  cursor: pointer;
}

.export-type em {
  margin-left: auto;
  font-style: normal;
  font-size: 12px;
  color: var(--muted, #9aa0aa);
}

.export-progress {
  margin-top: 6px;
}

.export-progress-text {
  margin: 8px 0 0;
  font-size: 12.5px;
  color: var(--muted, #9aa0aa);
}

.ver-hint {
  margin: 0 0 12px;
  color: var(--cv-muted, #9aa0ad);
  font-size: 12px;
  line-height: 1.6;
}

.ver-list {
  min-height: 120px;
  max-height: min(46vh, 380px);
  overflow: auto;
}

.ver-row {
  display: flex;
  align-items: center;
  gap: 12px;
  width: 100%;
  margin-bottom: 8px;
  padding: 10px 12px;
  border: 1px solid var(--cv-divider, rgba(17, 24, 39, 0.08));
  border-radius: 8px;
  background: transparent;
  color: inherit;
  font-size: 12.5px;
  text-align: left;
  cursor: pointer;
}

.ver-row:hover {
  background: rgba(127, 127, 127, 0.08);
}

.ver-row.picked {
  border-color: var(--cv-accent, #4c8dff);
  background: var(--cv-accent-soft, rgba(76, 141, 255, 0.12));
}

.ver-no {
  flex: none;
  font-weight: 600;
}

.ver-meta {
  flex: 1;
  color: var(--cv-muted, #9aa0ad);
}

.ver-by {
  flex: none;
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--cv-muted, #9aa0ad);
}

.ver-time {
  flex: none;
  color: var(--cv-muted, #9aa0ad);
  font-variant-numeric: tabular-nums;
}

.ver-empty {
  padding: 40px 0;
  color: var(--cv-muted, #9aa0ad);
  font-size: 12.5px;
  text-align: center;
}

.ver-pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--cv-divider, rgba(17, 24, 39, 0.08));
}

.ver-pager-tip {
  color: var(--cv-muted, #9aa0ad);
  font-size: 12px;
}

.ver-foot {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
}

.ni-list {
  margin: 0;
}

.ni-list > div {
  display: flex;
  gap: 12px;
  padding: 8px 0;
  border-bottom: 1px solid var(--cv-divider, rgba(17, 24, 39, 0.08));
  font-size: 12.5px;
}

.ni-list dt {
  flex: none;
  width: 72px;
  color: var(--cv-muted, #9aa0ad);
}

.ni-list dd {
  flex: 1;
  margin: 0;
  overflow-wrap: anywhere;
}

.ni-list .ni-prompt dd {
  max-height: 160px;
  overflow: auto;
  line-height: 1.7;
  white-space: pre-wrap;
}

.ni-list .ni-error dd {
  color: #ff9b9b;
}
</style>
