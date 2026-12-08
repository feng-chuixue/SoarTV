<template>
  <div class="d3-panel">
    <header class="d3-titlebar">
      <button type="button" class="d3-iconbtn" title="关闭" @click="saveAndClose">×</button>
      <strong>3D导演台</strong>
      <span class="d3-spacer" />
      <div class="d3-viewtoggle">
        <button type="button" :class="{ on: viewMode === 'director' }" @click="enterDirectorView">导演视角</button>
        <button type="button" :class="{ on: viewMode === 'camera' }" @click="viewFromCamera(); viewMode = 'camera'">机位视角</button>
      </div>
      <button type="button" class="d3-iconbtn" title="收起并保存" @click="saveAndClose">⤢</button>
    </header>

    <div class="d3-body">
      <nav class="d3-rail">
        <button
          v-for="tab in TABS"
          :key="tab.id"
          type="button"
          :class="{ on: activeTab === tab.id }"
          :title="tab.label"
          @click="activeTab = tab.id"
        >
          <el-icon :size="18"><component :is="tab.icon" /></el-icon>
        </button>
      </nav>

      <aside class="d3-side">
        <template v-if="activeTab === 'scene'">
          <h4>场景</h4>
          <input v-model="sceneSearch" class="d3-search" placeholder="请输入搜索内容" />
          <template v-if="whiteModelPrompt">
            <p class="d3-label">白膜提示词</p>
            <textarea class="d3-wm-prompt" :value="whiteModelPrompt" readonly />
          </template>
          <p class="d3-label">机位</p>
          <ul class="d3-list">
            <li v-for="(shot, index) in filteredShots" :key="shot.id">
              <button type="button" class="d3-row" :class="{ on: selectedShot?.id === shot.id }" @click="selectShot(shot)">
                <el-icon :size="13"><VideoCamera /></el-icon>
                <span>{{ shot.name || `机位${index + 1}` }}</span>
              </button>
              <button type="button" class="d3-rowicon" title="删除机位" @click="deleteShot(shot.id)">×</button>
            </li>
          </ul>
          <p class="d3-label">角色 / 物体</p>
          <ul class="d3-list">
            <li v-for="row in filteredObjects" :key="row.id">
              <button type="button" class="d3-row" :class="{ on: row.selected, off: row.hidden }" @click="selectAt(row.index)">
                <input
                  type="checkbox"
                  class="d3-check-inline"
                  :checked="row.checked"
                  title="勾选后可打组"
                  @click.stop="toggleChecked(row.uuid)"
                />
                <el-icon :size="13"><User /></el-icon>
                <span>{{ row.name }}</span>
              </button>
              <button type="button" class="d3-rowicon" :title="row.hidden ? '显示' : '隐藏'" @click="toggleHidden(row.index)">
                {{ row.hidden ? '显' : '隐' }}
              </button>
              <button type="button" class="d3-rowicon" title="删除" @click="removeAt(row.index)">×</button>
            </li>
          </ul>
          <p class="d3-tip">点选角色/物体后可直接拖动；机位点一下切换视角。</p>
        </template>

        <template v-else-if="activeTab === 'role'">
          <h4>添加角色</h4>
          <button type="button" class="d3-btn" :disabled="modelUploading" @click="modelInput?.click()">
            <el-icon :size="14"><Upload /></el-icon> {{ modelUploading ? '上传中…' : '本地上传（glb / gltf / fbx）' }}
          </button>
          <input ref="modelInput" type="file" accept=".glb,.gltf,.fbx" hidden @change="onModelPicked" />
          <button
            v-for="item in ROLE_PRESETS"
            :key="item.id"
            type="button"
            class="d3-btn"
            @click="addPerson(item.gender, undefined, 0, 'stand', item.build)"
          >
            <el-icon :size="14"><User /></el-icon> {{ item.label }}
          </button>
          <button type="button" class="d3-btn" @click="addCrowd">群众（3×3）</button>
          <button type="button" class="d3-btn" @click="activeTab = 'geom'">几何模型 ›</button>
        </template>

        <template v-else-if="activeTab === 'camera'">
          <h4>添加机位</h4>
          <div class="d3-grid2">
            <button v-for="item in CAMERA_PRESETS" :key="item.id" type="button" class="d3-preset" @click="applyPreset(item)">
              <el-icon :size="16"><Camera /></el-icon>
              <span>{{ item.label }}</span>
            </button>
          </div>
          <button type="button" class="d3-btn" @click="saveCurrentShot">保存当前机位</button>
        </template>

        <template v-else-if="activeTab === 'ratio'">
          <h4>选择画幅比例</h4>
          <div class="d3-grid2">
            <button
              v-for="item in ASPECTS"
              :key="item.id"
              type="button"
              class="d3-preset"
              :class="{ on: aspect === item.id }"
              @click="aspect = item.id"
            >
              <span class="d3-ratio-box" :style="ratioBoxStyle(item.id)" />
              <span>{{ item.label }}</span>
            </button>
          </div>
          <p class="d3-tip">截图和「全部机位截图」按所选画幅输出。</p>
          <label class="d3-check">
            <input v-model="showGuides" type="checkbox" />
            构图参考线（三分线）
          </label>
        </template>

        <template v-else-if="activeTab === 'geom'">
          <h4>场景与道具</h4>
          <p class="d3-label">场景模板</p>
          <div class="d3-grid2">
            <button v-for="item in SCENE_TEMPLATES" :key="item.id" type="button" class="d3-preset" @click="applyTemplate(item.id)">
              {{ item.label }}
            </button>
          </div>
          <p class="d3-label">场景体块</p>
          <div class="d3-grid2">
            <button v-for="item in PROPS" :key="item.id" type="button" class="d3-preset" @click="addProp(item.id)">
              {{ item.label }}
            </button>
          </div>
          <p class="d3-label">几何</p>
          <div class="d3-grid2">
            <button type="button" class="d3-preset" @click="addShape('box')">方块</button>
            <button type="button" class="d3-preset" @click="addShape('cylinder')">圆柱</button>
            <button type="button" class="d3-preset" @click="addShape('sphere')">球体</button>
          </div>
          <p class="d3-label">一键搭场景</p>
          <textarea v-model="scenePrompt" class="d3-prompt" rows="2" placeholder="例如：两个人在办公室吵架，中景" @keydown.enter.exact.prevent="aiBuild" />
          <button type="button" class="d3-btn" @click="buildFromPrompt">按描述搭建（规则）</button>
          <button type="button" class="d3-btn" :disabled="aiLoading" @click="aiBuild">
            {{ aiLoading ? 'AI 搭建中…' : 'AI 搭场景' }}
          </button>
        </template>

        <template v-else>
          <h4>操作</h4>
          <div class="d3-grid2">
            <button type="button" class="d3-preset" :disabled="!history.length" @click="undo">
              ⟲ 撤销<span v-if="history.length" class="d3-badge">{{ history.length }}</span>
            </button>
            <button type="button" class="d3-preset" :disabled="!selected" @click="copySelected">复制</button>
            <button type="button" class="d3-preset" :disabled="!clipboard" @click="pasteClipboard">粘贴</button>
            <button type="button" class="d3-preset" :class="{ on: selected?.userData?.stage3d?.locked }" :disabled="!selected" @click="toggleLock">
              {{ selected?.userData?.stage3d?.locked ? '已锁定' : '锁定' }}
            </button>
          </div>
          <label class="d3-check">
            <input v-model="snapToGrid" type="checkbox" />
            网格吸附（0.25 米）
          </label>
          <div class="d3-grid2">
            <button type="button" class="d3-preset" :disabled="checkedCount < 2" @click="groupChecked">
              打组{{ checkedCount ? `（${checkedCount}）` : '' }}
            </button>
            <button
              type="button"
              class="d3-preset"
              :disabled="selected?.userData?.stage3d?.kind !== 'group'"
              @click="ungroupSelected"
            >
              解组
            </button>
          </div>
          <button type="button" class="d3-btn" :disabled="!selected" @click="removeSelected">删除选中</button>
          <button type="button" class="d3-btn" @click="clearObjects">清空场景</button>
          <button type="button" class="d3-btn" @click="saveStage">保存场景</button>
          <p class="d3-label">分镜</p>
          <button type="button" class="d3-btn" @click="applyStoryboard">按分镜摆机位</button>
          <p class="d3-label">机位库</p>
          <button type="button" class="d3-btn" @click="saveCurrentShot">保存当前机位</button>
          <p class="d3-credit">人物素模：Cesium Man © Cesium，CC-BY 4.0</p>
        </template>
      </aside>

      <div class="d3-stage">
        <div ref="host" class="d3-host" />
        <button type="button" class="d3-reset" title="重置视角" @click="resetView">⟲</button>
        <div class="d3-viewlabel">{{ viewMode === 'director' ? '导演视角' : '机位视角' }}</div>
        <template v-if="frameRect && viewMode === 'camera'">
          <div class="d3-blur" :style="{ top: '0px', left: '0px', width: '100%', height: frameRect.top + 'px' }" />
          <div class="d3-blur" :style="{ top: (frameRect.top + frameRect.h) + 'px', left: '0px', width: '100%', height: (stageSize.h - frameRect.top - frameRect.h) + 'px' }" />
          <div class="d3-blur" :style="{ top: frameRect.top + 'px', left: '0px', width: frameRect.left + 'px', height: frameRect.h + 'px' }" />
          <div class="d3-blur" :style="{ top: frameRect.top + 'px', left: (frameRect.left + frameRect.w) + 'px', width: (stageSize.w - frameRect.left - frameRect.w) + 'px', height: frameRect.h + 'px' }" />
          <div
            class="d3-frame"
            :style="{ left: frameRect.left + 'px', top: frameRect.top + 'px', width: frameRect.w + 'px', height: frameRect.h + 'px' }"
          >
            <template v-if="showGuides">
              <span class="d3-guide v" style="left: 33.33%" />
              <span class="d3-guide v" style="left: 66.66%" />
              <span class="d3-guide h" style="top: 33.33%" />
              <span class="d3-guide h" style="top: 66.66%" />
            </template>
          </div>
        </template>
      </div>

      <aside class="d3-props">
        <div class="d3-proptabs">
          <button type="button" :class="{ on: propTab === 'attr' }" @click="propTab = 'attr'">属性</button>
          <button type="button" :class="{ on: propTab === 'pose' }" @click="propTab = 'pose'">姿势</button>
        </div>
        <template v-if="selectedShot">
          <p class="d3-group">摄像机</p>
          <label class="d3-field">名称
            <input :value="selectedShot.name" @change="renameShot" />
          </label>
          <p class="d3-label">位置</p>
          <div class="d3-xyz">
            <label>X <input type="number" step="0.1" :value="num(selectedShot.position[0])" @change="setShotAxis('position', 0, $event)" /></label>
            <label>Y <input type="number" step="0.1" :value="num(selectedShot.position[1])" @change="setShotAxis('position', 1, $event)" /></label>
            <label>Z <input type="number" step="0.1" :value="num(selectedShot.position[2])" @change="setShotAxis('position', 2, $event)" /></label>
          </div>
          <p class="d3-label">注视</p>
          <div class="d3-xyz">
            <label>X <input type="number" step="0.1" :value="num(selectedShot.target[0])" @change="setShotAxis('target', 0, $event)" /></label>
            <label>Y <input type="number" step="0.1" :value="num(selectedShot.target[1])" @change="setShotAxis('target', 1, $event)" /></label>
            <label>Z <input type="number" step="0.1" :value="num(selectedShot.target[2])" @change="setShotAxis('target', 2, $event)" /></label>
          </div>
          <label class="d3-field">视野角度 FOV
            <input type="range" min="20" max="90" step="1" :value="selectedShot.fov" @input="setShotFov" />
          </label>
          <button type="button" class="d3-btn" @click="deleteShot(selectedShot.id)">删除该机位</button>
        </template>
        <template v-else-if="selected">
          <div class="d3-modes">
            <button type="button" :class="{ on: transformMode === 'translate' }" @click="setTransformMode('translate')">移动</button>
            <button type="button" :class="{ on: transformMode === 'rotate' }" @click="setTransformMode('rotate')">旋转</button>
            <button type="button" :class="{ on: transformMode === 'scale' }" @click="setTransformMode('scale')">缩放</button>
          </div>
          <template v-if="propTab === 'attr'">
            <label class="d3-field">名称
              <input :value="selectedName" @change="renameSelected" />
            </label>
            <p class="d3-label">位置</p>
            <div class="d3-xyz">
              <label>X <input type="number" step="0.1" :value="num(selected.position.x)" @change="setAxis('position', 'x', $event)" /></label>
              <label>Y <input type="number" step="0.1" :value="num(selected.position.y)" @change="setAxis('position', 'y', $event)" /></label>
              <label>Z <input type="number" step="0.1" :value="num(selected.position.z)" @change="setAxis('position', 'z', $event)" /></label>
            </div>
            <p class="d3-label">旋转</p>
            <div class="d3-xyz">
              <label>X <input type="number" step="1" :value="deg(selected.rotation.x)" @change="setAxis('rotation', 'x', $event)" /></label>
              <label>Y <input type="number" step="1" :value="deg(selected.rotation.y)" @change="setAxis('rotation', 'y', $event)" /></label>
              <label>Z <input type="number" step="1" :value="deg(selected.rotation.z)" @change="setAxis('rotation', 'z', $event)" /></label>
            </div>
            <p class="d3-label">缩放</p>
            <div class="d3-xyz">
              <label>X <input type="number" step="0.05" :value="num(selected.scale.x)" @change="setAxis('scale', 'x', $event)" /></label>
              <label>Y <input type="number" step="0.05" :value="num(selected.scale.y)" @change="setAxis('scale', 'y', $event)" /></label>
              <label>Z <input type="number" step="0.05" :value="num(selected.scale.z)" @change="setAxis('scale', 'z', $event)" /></label>
            </div>
            <label class="d3-field">统一缩放
              <input type="range" min="0.2" max="3" step="0.05" :value="selected.scale.x" @input="setUniformScale" />
            </label>
            <label class="d3-field">颜色
              <input type="color" :value="selectedColor" @change="setColor" />
            </label>
          </template>
          <template v-else>
            <template v-if="selectedPose">
              <p class="d3-label">姿势</p>
              <div class="d3-grid3">
                <button
                  v-for="item in POSES"
                  :key="item.id"
                  type="button"
                  class="d3-pose"
                  :class="{ on: selectedPose === item.id }"
                  @click="setPose(item.id)"
                >
                  {{ item.label }}
                </button>
              </div>
              <label class="d3-check">
                <input v-model="showBones" type="checkbox" @change="onToggleBones" />
                显示骨骼
              </label>
              <p class="d3-label">身体</p>
              <label v-for="item in ROT_AXES.body" :key="`body-${item.key}`" class="d3-slider">
                <span>{{ item.label }}</span>
                <input type="range" min="-360" max="360" step="1" :value="currentRot.body[item.key]" @input="setRot('body', item.key, $event)" />
                <em>{{ Math.round(currentRot.body[item.key]) }}</em>
              </label>
              <p class="d3-label">躯干</p>
              <label v-for="item in ROT_AXES.torso" :key="`torso-${item.key}`" class="d3-slider">
                <span>{{ item.label }}</span>
                <input type="range" min="-360" max="360" step="1" :value="currentRot.torso[item.key]" @input="setRot('torso', item.key, $event)" />
                <em>{{ Math.round(currentRot.torso[item.key]) }}</em>
              </label>
              <p class="d3-label">头部</p>
              <label v-for="item in ROT_AXES.head" :key="`head-${item.key}`" class="d3-slider">
                <span>{{ item.label }}</span>
                <input type="range" min="-360" max="360" step="1" :value="currentRot.head[item.key]" @input="setRot('head', item.key, $event)" />
                <em>{{ Math.round(currentRot.head[item.key]) }}</em>
              </label>
            </template>
            <p v-else class="d3-tip">当前对象没有姿势。</p>
          </template>
        </template>
        <p v-else class="d3-tip">点选场景里的角色/物体查看/调整。</p>
      </aside>
    </div>

    <footer class="d3-footer">
      <button type="button" class="d3-footbtn" @click="capture">截图到画布</button>
      <button type="button" class="d3-footbtn" :disabled="!shots.length" @click="captureAll">全部机位截图</button>
      <button type="button" class="d3-footbtn" :disabled="!states.length" @click="captureStates">
        站位图
      </button>
      <button type="button" class="d3-footbtn" @click="capture12Views">12 视角</button>
      <button type="button" class="d3-footbtn" :disabled="recording || shots.length < 2" @click="recordPreview">
        {{ recording ? '录制中…' : '预演视频' }}
      </button>
      <button type="button" class="d3-footbtn" :disabled="regenerating" @click="emit('open-white-model')">
        {{ regenerating ? '生成中…' : '白膜脚本' }}
      </button>
      <button type="button" class="d3-footbtn" @click="emit('rebuild-stage-refs')">重建站位图</button>
      <button
        type="button"
        class="d3-footbtn"
        :disabled="recording || !script?.shots?.length || !hasWhiteModelMotion"
        :title="
          !script?.shots?.length
            ? '本次分镜没有白膜脚本'
            : hasWhiteModelMotion
              ? '按分镜脚本逐镜录制白膜，并截每镜首帧'
              : '白膜缺少人物轨迹（tracks 为空）：先点「白膜脚本」生成'
        "
        @click="recordScript()"
      >
        {{ recording ? '录制中…' : '录白膜' }}
      </button>
      <span class="d3-spacer" />
      <input v-model="scenePrompt" class="d3-ai" placeholder="描述想搭建的场景" @keydown.enter="aiBuild" />
      <button type="button" class="d3-footbtn primary" :disabled="aiLoading" @click="aiBuild">
        {{ aiLoading ? '生成中…' : 'AI 搭建' }}
      </button>
    </footer>
  </div>
</template>


<script setup lang="ts">
import { computed, markRaw, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import * as THREE from 'three'
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js'
import { TransformControls } from 'three/examples/jsm/controls/TransformControls.js'
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js'
import * as SkeletonUtils from 'three/examples/jsm/utils/SkeletonUtils.js'
import { FBXLoader } from 'three/examples/jsm/loaders/FBXLoader.js'
import { agentApi, assetApi } from '@/api'
import { ElMessage } from 'element-plus'
import type { RenderCamera, RenderScript, Stage3DData, Stage3DState, Stage3DStatePerson } from './actions'
import { Camera, Collection, Grid, Picture, Setting, Upload, User, VideoCamera } from '@element-plus/icons-vue'

const props = defineProps<{
  canvasId?: number
  /** 当前分镜（可选）：用来按景别/角度/方位自动摆机位 */
  storyboard?: { shotSize?: string; camera?: string; description?: string } | null
  /** 导演台节点里已保存的场景（打开时恢复） */
  initial?: Stage3DData | null
  /** 分镜模型产出的白膜脚本：每镜起止机位 + 停留时长 */
  script?: RenderScript | null
  /** 打开即按 script 自动录制（工作流用），录完把整场视频与每镜首帧回传画布 */
  autoRecord?: boolean
  /** 打开即按 stateShots 自动出站位图（工作流用）：导演台派生站位参考图 */
  autoStates?: boolean
  /** 需要出站位图的组合：stateId + cameraId（不传则按全部状态 × 全部机位） */
  stateShots?: Array<{ stateId: string; cameraId: string }> | null
  /** 白膜执行单（分镜模型给的 prompt），录白膜前在这里核对 */
  whiteModelPrompt?: string | null
  /** 白膜脚本重生成中 */
  regenerating?: boolean
  /** 上传 3D 模型时挂到哪个项目下 */
  projectId?: number
}>()

const emit = defineEmits<{
  (event: 'close'): void
  // 白膜录制会自动带上 shotNo + purpose，父组件据此把首帧收进 whiteModel（而不是每张都建节点）
  (event: 'capture', payload: {
    blob: Blob
    name: string
    shotNo?: number
    /** 组号-镜号（v3 白膜跨组录制时用） */
    shotLabel?: string
    purpose?: 'white-model' | 'stage-state'
    /** 站位图：哪个走位状态 */
    stateId?: string
    /** 站位图：哪个机位 */
    cameraId?: string
  }): void
  (event: 'capture-video', payload: { blob: Blob; name: string; purpose?: 'white-model' }): void
  (event: 'save', payload: Stage3DData): void
  (event: 'open-white-model'): void
  (event: 'rebuild-stage-refs'): void
}>()

const host = ref<HTMLDivElement | null>(null)
const cameraFov = ref(40)
const cameraRoll = ref(0)
/** 显示选中人物的骨骼线框（看清关节与骨骼朝向） */
const showBones = ref(true)
const selected = shallowRef<THREE.Object3D | null>(null)
const selectedColor = ref('#8b8f98')

let renderer: THREE.WebGLRenderer | null = null
let scene: THREE.Scene | null = null
let orbit: OrbitControls | null = null
let transform: TransformControls | null = null
let raycaster: THREE.Raycaster | null = null
let animation = 0
let observer: ResizeObserver | null = null

/** 机位：独立于「观察视角」的相机，截图按它渲染。 */
const cameraRig = {
  position: new THREE.Vector3(0, 2.2, 6),
  target: new THREE.Vector3(0, 1, 0)
}
let cameraHelper: THREE.CameraHelper | null = null
let selectionRing: THREE.Mesh | null = null
let boneVisuals: THREE.Group | null = null
const bonePairs: Array<{ bone: THREE.Bone; parent: THREE.Bone; mesh: THREE.Mesh }> = []
const boneJoints: Array<{ bone: THREE.Bone; mesh: THREE.Mesh }> = []
let shotCamera: THREE.PerspectiveCamera | null = null
let orbitCamera: THREE.PerspectiveCamera | null = null

const objects: THREE.Object3D[] = []
const objectVersion = ref(0)
/** 清单里的多选（打组用） */
const checkedObjects = ref<Set<string>>(new Set())
const modelUploading = ref(false)
const modelInput = ref<HTMLInputElement | null>(null)
const pointerStart = { x: 0, y: 0 }

const POSES: Array<{ id: PersonPose; label: string }> = [
  { id: 'stand', label: '站立' },
  { id: 'tpose', label: 'T型' },
  { id: 'walk', label: '行走' },
  { id: 'run', label: '跑步' },
  { id: 'sit', label: '坐姿' },
  { id: 'crouch', label: '蹲下' },
  { id: 'kneel', label: '单膝跪' },
  { id: 'kneel2', label: '双膝跪' },
  { id: 'hips', label: '叉腰' },
  { id: 'lean', label: '倚靠' },
  { id: 'bow', label: '鞠躬' },
  { id: 'think', label: '思考' },
  { id: 'fight', label: '格斗' },
  { id: 'kick', label: '踢球' },
  { id: 'throw', label: '投掷' },
  { id: 'push', label: '推进' },
  { id: 'wave', label: '招手' },
  { id: 'reach', label: '伸手' },
  { id: 'arms', label: '抱臂' },
  { id: 'phone', label: '看手机' },
  { id: 'lie', label: '躺' }
]

const ROT_AXES: Record<'body' | 'torso' | 'head', Array<{ key: 'x' | 'y' | 'z'; label: string }>> = {
  body: [{ key: 'x', label: '前倾' }, { key: 'y', label: '转身' }, { key: 'z', label: '侧倾' }],
  torso: [{ key: 'x', label: '前倾' }, { key: 'y', label: '扭转' }, { key: 'z', label: '侧倾' }],
  head: [{ key: 'x', label: '点头' }, { key: 'y', label: '转头' }, { key: 'z', label: '歪头' }]
}

const currentRot = ref<PersonRot>(defaultRot())
/** 选中的机位（右侧显示摄像机配置） */
const selectedShot = ref<{ id: string; name: string; position: [number, number, number]; target: [number, number, number]; fov: number } | null>(null)
/** 变换模式：移动 / 旋转 / 缩放 */
const transformMode = ref<'translate' | 'rotate' | 'scale'>('translate')

function setTransformMode(mode: 'translate' | 'rotate' | 'scale') {
  transformMode.value = mode
  if (transform) {
    transform.setMode(mode)
  }
}

/** 选中对象的类型标签：角色 / 物体 / 场景体块 / 分组 / 模型。 */
const selectedKindLabel = computed(() => {
  const kind = String(selected.value?.userData?.stage3d?.kind ?? '')
  if (kind === 'person') return '角色'
  if (kind === 'prop') return '场景体块'
  if (kind === 'group') return '分组'
  if (kind === 'model') return '模型'
  return '物体'
})

/** 当前选中人物的姿势（不是人物则为空）。 */
const selectedPose = computed(() => {
  const object = selected.value
  if (!object || object.userData.stage3d?.kind !== 'person') {
    return ''
  }
  return String(object.userData.stage3d?.pose ?? 'stand')
})

/** 换姿势：重建这个人物（保留位置/朝向/颜色/名字）。 */
function setPose(pose: PersonPose) {
  pushHistory()
  const object = selected.value
  const meta = object?.userData.stage3d
  if (!object || !meta || meta.kind !== 'person') {
    return
  }
  const replacement = createPersonV2(meta.gender === 'female' ? 'female' : 'male',
    new THREE.Color(String(meta.color ?? '#8b8f98')).getHex(), pose,
    JSON.parse(JSON.stringify(meta.rot ?? defaultRot())) as PersonRot,
    (meta.build ?? 'standard') as PersonBuild)
  replacement.position.copy(object.position)
  replacement.rotation.copy(object.rotation)
  replacement.scale.copy(object.scale)
  replacement.userData.stage3d = { ...meta, pose }
  const index = objects.indexOf(object)
  scene?.remove(object)
  if (index >= 0) {
    objects.splice(index, 1, replacement)
  } else {
    objects.push(replacement)
  }
  scene?.add(replacement)
  select(replacement)
  bumpObjects()
}

/** 滑块调节：实时叠加到人物，并写回场景数据。 */
function setRot(part: 'body' | 'torso' | 'head', axis: 'x' | 'y' | 'z', event: Event) {
  const value = Number((event.target as HTMLInputElement).value)
  currentRot.value[part][axis] = value
  const object = selected.value
  if (object?.userData.stage3d?.kind === 'person') {
    applyPersonRot(object, currentRot.value)
    object.userData.stage3d.rot = JSON.parse(JSON.stringify(currentRot.value))
    bumpObjects()
  }
}

watch(selected, (object) => {
  const rot = object?.userData?.stage3d?.rot as PersonRot | undefined
  currentRot.value = rot ? (JSON.parse(JSON.stringify(rot)) as PersonRot) : defaultRot()
})

/** 新对象的默认位置：按已有对象数量铺开，避免全部叠在原点。 */
function nextSpawnPosition(): [number, number, number] {
  const index = objects.length
  const col = index % 4
  const row = Math.floor(index / 4)
  return [(col - 1.5) * 1.3, 0, 1.6 + row * 1.3]
}

function selectAt(index: number) {
  const object = objects[index]
  if (object) {
    select(object)
  }
}

function toggleHidden(index: number) {
  pushHistory()
  const object = objects[index]
  if (!object) {
    return
  }
  object.visible = !object.visible
  object.userData.stage3d = { ...(object.userData.stage3d ?? {}), hidden: !object.visible }
  if (!object.visible) {
    select(null)
  }
  bumpObjects()
}

function toggleChecked(id: string) {
  const next = new Set(checkedObjects.value)
  if (next.has(id)) {
    next.delete(id)
  } else {
    next.add(id)
  }
  checkedObjects.value = next
}

/** 打组：把勾选的对象放进一个 Group，整体移动/旋转；组按 kind=group 保存子对象。 */
function groupChecked() {
  const members = objects.filter((item) => checkedObjects.value.has(item.uuid))
  if (members.length < 2) {
    ElMessage.warning('至少勾选两个对象')
    return
  }
  if (members.some((item) => item.userData.stage3d?.kind === 'model')) {
    ElMessage.warning('上传的模型暂不支持打组')
    return
  }
  select(null)
  const group = new THREE.Group()
  group.userData.stage3d = { kind: 'group', color: '#8b8f98' }
  for (const member of members) {
    scene?.remove(member)
    const index = objects.indexOf(member)
    if (index >= 0) {
      objects.splice(index, 1)
    }
    group.add(member)
  }
  objects.push(group)
  scene?.add(group)
  checkedObjects.value = new Set()
  select(group)
  bumpObjects()
  ElMessage.success(`已打组：${members.length} 个对象`)
}

const checkedCount = computed(() => checkedObjects.value.size)

/** 解组：把子对象放回场景根，保留各自的变换。 */
function ungroupSelected() {
  const group = selected.value
  if (!group || group.userData.stage3d?.kind !== 'group' || !scene) {
    return
  }
  pushHistory()
  const index = objects.indexOf(group)
  if (index >= 0) {
    objects.splice(index, 1)
  }
  const children = [...group.children]
  for (const child of children) {
    group.remove(child)
    // 组的变换要吃到子对象上，否则解组后位置会跳
    child.position.add(group.position)
    child.rotation.y += group.rotation.y
    objects.push(child)
    scene.add(child)
  }
  scene.remove(group)
  select(null)
  bumpObjects()
  ElMessage.success(`已解组：${children.length} 个对象`)
}

function disposeNameLabel(object: THREE.Object3D) {
  const label = object.userData.nameLabel as THREE.Sprite | undefined
  if (label) {
    scene?.remove(label)
    label.material?.map?.dispose?.()
    label.material?.dispose?.()
    object.userData.nameLabel = undefined
  }
}

function removeAt(index: number) {
  pushHistory()
  const object = objects[index]
  if (!object) {
    return
  }
  select(null)
  scene?.remove(object)
  disposeNameLabel(object)
  objects.splice(index, 1)
  // 不要 dispose 几何/材质：骨骼模型克隆体共享 geometry，释放后其他角色会消失
  bumpObjects()
}

const objectRows = ref<
  Array<{
    id: string
    uuid: string
    index: number
    name: string
    hidden: boolean
    selected: boolean
    checked: boolean
    locked: boolean
  }>
>([])

/** 角色/物体列表：用 ref 数组而不是 computed 读普通数组，避免列表不刷新。 */
function refreshObjectRows() {
  objectRows.value = objects.map((object, index) => {
    const meta = (object.userData.stage3d ?? {}) as { name?: string; hidden?: boolean; locked?: boolean }
    return {
      id: object.uuid,
      uuid: object.uuid,
      locked: !!meta.locked,
      index,
      name: meta.name ?? `对象 ${index + 1}`,
      hidden: !object.visible || !!meta.hidden,
      selected: selected.value === object,
      checked: checkedObjects.value.has(object.uuid)
    }
  })
}

function bumpObjects() {
  objectVersion.value += 1
  refreshObjectRows()
}


/** 机位库：只存位置/注视点/FOV，按画布存在本机（后续可改为画布级共享）。 */
interface ShotDef {
  id: string
  name: string
  position: [number, number, number]
  target: [number, number, number]
  fov: number
}

const shots = ref<ShotDef[]>([])
const recording = ref(false)
/** 本次白膜是否带人物轨迹：没有 tracks 不允许录 */
const hasWhiteModelMotion = computed(() =>
  (props.script?.shots ?? []).some((item) => (item.people?.length ?? 0) > 0)
)
/** 整场走位状态池（v3 契约）：从导演台节点带进来，只读；用来出站位图。 */
const states = computed(() => props.initial?.states ?? [])
const shotKey = () => `soartv.3d.shots.${props.canvasId ?? 'local'}`

function loadShots() {
  try {
    const raw = localStorage.getItem(shotKey())
    if (raw) {
      shots.value = JSON.parse(raw) as ShotDef[]
    }
  } catch {
    shots.value = []
  }
}

function saveShots() {
  try {
    localStorage.setItem(shotKey(), JSON.stringify(shots.value))
  } catch {
    // 存不进去不影响使用
  }
}

function saveCurrentShot() {
  const shot: ShotDef = {
    id: `${Date.now()}-${Math.random().toString(16).slice(2, 6)}`,
    name: `机位 ${shots.value.length + 1}`,
    position: [cameraRig.position.x, cameraRig.position.y, cameraRig.position.z],
    target: [cameraRig.target.x, cameraRig.target.y, cameraRig.target.z],
    fov: cameraFov.value
  }
  shots.value.push(shot)
  saveShots()
  ElMessage.success(`已保存 ${shot.name}`)
}

let shotHandle: THREE.Object3D | null = null

/** 选中机位时「机位到注视点」的距离：旋转手柄改朝向时用它反算 target。 */
let shotDistance = 5

function selectShot(shot: ShotDef) {
  select(null)
  selectedShot.value = shot
  setTransformMode('translate')
  // 机位视角下点机位就是切视角；导演视角下只选中机位（不把俯视相机搬到机位里）
  if (viewMode.value === 'camera') {
    cameraRig.position.set(...shot.position)
    cameraRig.target.set(...shot.target)
    cameraFov.value = shot.fov
    applyCameraRig()
    if (orbitCamera && orbit) {
      orbitCamera.position.set(...shot.position)
      orbit.target.set(...shot.target)
      orbitCamera.fov = shot.fov
      orbitCamera.updateProjectionMatrix()
      orbit.enabled = false
      orbit.enableZoom = false
      orbit.update()
    }
  } else if (orbit) {
    orbit.enabled = true
    orbit.enableZoom = true
  }
  if (transform) {
    ;(transform as unknown as { visible: boolean }).visible = true
  }
  // 选中反馈：贴在机位脚下的圆环（原来直接隐藏，选中了看不出选的是哪台）
  if (selectionRing) {
    selectionRing.visible = true
    ;(selectionRing.material as THREE.MeshBasicMaterial).color.setHex(0xffb020)
    selectionRing.position.set(shot.position[0], 0.02, shot.position[2])
  }
  const dir = new THREE.Vector3(...shot.target).sub(new THREE.Vector3(...shot.position))
  shotDistance = Math.max(0.5, dir.length())
  if (scene && transform) {
    if (!shotHandle) {
      shotHandle = new THREE.Object3D()
      scene.add(shotHandle)
    }
    shotHandle.position.set(...shot.position)
    // 把 position→target 的朝向反算成四元数，旋转手柄才有正确起点
    if (dir.length() > 1e-4) {
      shotHandle.quaternion.setFromUnitVectors(new THREE.Vector3(0, 0, -1), dir.normalize())
    }
    transform.attach(shotHandle)
  }
  rebuildShotMarkers()
}

function updateShot() {
  const shot = selectedShot.value
  if (!shot) {
    return
  }
  cameraRig.position.set(...shot.position)
  cameraRig.target.set(...shot.target)
  cameraFov.value = shot.fov
  cameraRoll.value = 0
  applyCameraRig()
  saveShots()
  if (shotHandle) {
    shotHandle.position.set(...shot.position)
    const dir = new THREE.Vector3(...shot.target).sub(new THREE.Vector3(...shot.position))
    shotDistance = Math.max(0.5, dir.length())
    if (dir.length() > 1e-4) {
      shotHandle.quaternion.setFromUnitVectors(new THREE.Vector3(0, 0, -1), dir.normalize())
    }
  }
  rebuildShotMarkers()
}

function renameShot(event: Event) {
  const shot = selectedShot.value
  if (!shot) {
    return
  }
  shot.name = (event.target as HTMLInputElement).value.trim() || shot.name
  updateShot()
}

function setShotAxis(kind: 'position' | 'target', axis: 0 | 1 | 2, event: Event) {
  const shot = selectedShot.value
  if (!shot) {
    return
  }
  const value = Number((event.target as HTMLInputElement).value)
  if (!Number.isFinite(value)) {
    return
  }
  shot[kind][axis] = value
  updateShot()
}

function setShotFov(event: Event) {
  const shot = selectedShot.value
  if (!shot) {
    return
  }
  const value = Number((event.target as HTMLInputElement).value)
  if (!Number.isFinite(value)) {
    return
  }
  shot.fov = value
  updateShot()
}

function applyShot(shot: ShotDef) {
  cameraRig.position.set(...shot.position)
  cameraRig.target.set(...shot.target)
  cameraFov.value = shot.fov
  applyCameraRig()
  viewFromCamera()
}

function deleteShot(id: string) {
  shots.value = shots.value.filter((item) => item.id !== id)
  saveShots()
  if (selectedShot.value?.id === id) {
    selectedShot.value = null
    if (transform) {
      transform.detach()
    }
    if (selectionRing) {
      selectionRing.visible = false
    }
  }
  rebuildShotMarkers()
}

function init() {
  const el = host.value
  if (!el) {
    return
  }
  scene = new THREE.Scene()
  scene.background = new THREE.Color(0x111317)

  const width = el.clientWidth || 800
  const height = el.clientHeight || 560
  orbitCamera = new THREE.PerspectiveCamera(45, width / height, 0.1, 200)
  orbitCamera.position.set(6, 5, 8)
  orbitCamera.lookAt(0, 1, 0)
  shotCamera = new THREE.PerspectiveCamera(cameraFov.value, width / height, 0.1, 200)

  renderer = new THREE.WebGLRenderer({ antialias: true, preserveDrawingBuffer: true })
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2))
  renderer.setSize(width, height)
  el.appendChild(renderer.domElement)

  orbit = new OrbitControls(orbitCamera, renderer.domElement)
  orbit.target.set(0, 1, 0)
  orbit.enableDamping = true
  orbit.dampingFactor = 0.08
  orbit.maxPolarAngle = Math.PI / 2 - 0.02

  scene.add(new THREE.HemisphereLight(0xffffff, 0x444455, 1.1))
  const sun = new THREE.DirectionalLight(0xffffff, 1.4)
  sun.position.set(5, 10, 6)
  scene.add(sun)

  const grid = new THREE.GridHelper(24, 24, 0x3a3f4b, 0x23262d)
  scene.add(grid)
  const floor = new THREE.Mesh(
    new THREE.PlaneGeometry(24, 24),
    new THREE.MeshStandardMaterial({ color: 0x1a1d22, roughness: 1, metalness: 0 })
  )
  floor.rotation.x = -Math.PI / 2
  floor.position.y = -0.01
  floor.userData.floor = true
  scene.add(floor)

  // 选中高亮：贴地圆环，按类型换颜色（角色绿 / 物体蓝 / 分组紫 / 模型橙）
  selectionRing = new THREE.Mesh(
    new THREE.RingGeometry(0.34, 0.44, 40),
    new THREE.MeshBasicMaterial({ color: 0x3ddc97, transparent: true, opacity: 0.95, side: THREE.DoubleSide })
  )
  selectionRing.rotation.x = -Math.PI / 2
  selectionRing.position.y = 0.02
  selectionRing.visible = false
  scene.add(selectionRing)

  // 机位辅助：一个照相机线框 + 视锥
  applyCameraRig()

  transform = new TransformControls(orbitCamera, renderer.domElement)
  const onGizmoChange = () => {
    if (!transform || !shotHandle || !selectedShot.value) {
      return
    }
    const attached = (transform as unknown as { object?: THREE.Object3D }).object
    if (attached !== shotHandle) {
      return
    }
    const shot = selectedShot.value
    shot.position = [shotHandle.position.x, shotHandle.position.y, shotHandle.position.z]
    // 旋转手柄同样要写回：原来只读 position，切到「旋转」转动机位根本没有效果。
    // 朝向 = 手柄的 -Z（相机看向的方向），距离沿用选中时的机位-注视点距离。
    const forward = new THREE.Vector3(0, 0, -1).applyQuaternion(shotHandle.quaternion)
    shot.target = [
      shot.position[0] + forward.x * shotDistance,
      shot.position[1] + forward.y * shotDistance,
      shot.position[2] + forward.z * shotDistance
    ]
    if (selectionRing) {
      selectionRing.position.set(shot.position[0], 0.02, shot.position[2])
    }
    saveShots()
    rebuildShotMarkers()
  }

  transform.addEventListener('objectChange', onGizmoChange)
  transform.addEventListener('dragging-changed', (event) => {
    const dragging = (event as unknown as { value: boolean }).value
    if (orbit) {
      orbit.enabled = !dragging
    }
    // 坐标轴拖完/转完也要保存（角色与机位都算）
    if (!dragging) {
      bumpObjects()
      saveStage()
    }
    // 开始拖的那一刻记快照：撤销回到「拖动之前」，而不是拖到一半
    if (dragging) {
      pushHistory()
    } else if (snapToGrid.value) {
      const object = (transform as unknown as { object?: THREE.Object3D } | null)?.object
      if (object && object !== shotHandle) {
        applySnap(object)
        bumpObjects()
      }
    }
  })
  scene.add(transform as unknown as THREE.Object3D)

  raycaster = new THREE.Raycaster()
  renderer.domElement.addEventListener('wheel', onWheel, { passive: false })
  renderer.domElement.addEventListener('pointerdown', onPointerDown)
  renderer.domElement.addEventListener('pointermove', onPointerMove)
  renderer.domElement.addEventListener('pointerup', onPointerUp)

  stageSize.value = { w: el.clientWidth, h: el.clientHeight }
  observer = new ResizeObserver(() => {
    resize()
    stageSize.value = { w: el.clientWidth, h: el.clientHeight }
  })
  observer.observe(el)

  /** 名称浮标跟随对象（头顶 2.05m）。 */
  const updateNameLabels = () => {
    for (const object of objects) {
      const label = object.userData.nameLabel as THREE.Sprite | undefined
      if (!label) {
        continue
      }
      label.visible = object.visible
      const p = new THREE.Vector3()
      object.getWorldPosition(p)
      label.position.set(p.x, p.y + 2.05, p.z)
      const meta = object.userData.stage3d as { name?: string } | undefined
      const text = meta?.name
      if (text && label.userData.text !== text) {
        label.userData.text = text
      }
    }
  }

  /** 站立呼吸、行走/跑步循环摆臂摆腿（程序化微动作）。 */
  const animatePeople = (time: number) => {
    for (const object of objects) {
      const meta = object.userData.stage3d as { kind?: string; pose?: string } | undefined
      if (!meta || meta.kind !== 'person') {
        continue
      }
      const pose = (meta.pose ?? 'stand') as PersonPose
      if (pose !== 'walk' && pose !== 'run' && pose !== 'stand') {
        continue
      }
      const body = object.children[0] as THREE.Group | undefined
      if (!body) {
        continue
      }
      const seed = (object.id % 97) / 97
      const speed = pose === 'run' ? 7 : pose === 'walk' ? 4.5 : 1.2
      const phase = time * speed + seed * Math.PI * 2
      applyModelPose(object, body, pose, phase)
      // 重新记录姿势基准，再叠加用户的滑块调节（避免每帧覆盖滑块）
      const parts = object.userData.parts as
        | { body: THREE.Group; torso: THREE.Object3D; head: THREE.Object3D }
        | undefined
      if (parts) {
        object.userData.baseRot = {
          body: parts.body.rotation.clone(),
          torso: parts.torso.rotation.clone(),
          head: parts.head.rotation.clone()
        }
      }
      const rot = object.userData.stage3d?.rot as PersonRot | undefined
      if (rot) {
        applyPersonRot(object, rot)
      }
      const baseY = Number(object.userData.baseBodyY ?? 0)
      const bob = pose === 'stand' ? Math.sin(phase * 2) * 0.006 : Math.abs(Math.sin(phase)) * 0.02
      body.position.y = baseY + bob
    }
  }

  const tick = () => {
    animation = requestAnimationFrame(tick)
    orbit?.update()
    updateBoneVisuals()
    updateNameLabels()
    animatePeople(performance.now() / 1000)
    if (renderer && scene) {
      renderer.render(scene, orbitCamera!)
    }
  }
  tick()
}

function resize() {
  const el = host.value
  if (!el || !renderer || !orbitCamera) {
    return
  }
  const width = el.clientWidth || 800
  const height = el.clientHeight || 560
  renderer.setSize(width, height)
  orbitCamera.aspect = width / height
  orbitCamera.updateProjectionMatrix()
  if (shotCamera) {
    shotCamera.aspect = width / height
    shotCamera.updateProjectionMatrix()
  }
}

let dragTarget: THREE.Object3D | null = null
const dragPlane = new THREE.Plane(new THREE.Vector3(0, 1, 0), 0)
const dragPoint = new THREE.Vector3()
/** 按下时的地面交点与对象原位置：拖动按相对位移算，避免一点击就跳到很远。 */
const dragStartPoint = new THREE.Vector3()
const dragStartPos = new THREE.Vector3()

function pickObject(event: PointerEvent): THREE.Object3D | null {
  if (!raycaster || !orbitCamera || !renderer) {
    return null
  }
  const rect = renderer.domElement.getBoundingClientRect()
  const pointer = new THREE.Vector2(
    ((event.clientX - rect.left) / rect.width) * 2 - 1,
    -((event.clientY - rect.top) / rect.height) * 2 + 1
  )
  raycaster.setFromCamera(pointer, orbitCamera)
  const hits = raycaster.intersectObjects(objects, true)
  return (
    hits
      .map((item) => rootOf(item.object))
      .find((item) => item && objects.includes(item) && !item.userData.stage3d?.locked) ?? null
  )
}

/** 场景里点中机位标记：返回机位 id（机位不在 objects 里，要单独拾取）。 */
function pickShot(event: PointerEvent): string | null {
  if (!raycaster || !orbitCamera || !renderer || !shotMarkers) {
    return null
  }
  const rect = renderer.domElement.getBoundingClientRect()
  const pointer = new THREE.Vector2(
    ((event.clientX - rect.left) / rect.width) * 2 - 1,
    -((event.clientY - rect.top) / rect.height) * 2 + 1
  )
  raycaster.setFromCamera(pointer, orbitCamera)
  const hits = raycaster.intersectObjects(shotMarkers.children, true)
  for (const hit of hits) {
    let node: THREE.Object3D | null = hit.object
    while (node && !node.userData.shotId) {
      node = node.parent
    }
    if (node?.userData.shotId) {
      return String(node.userData.shotId)
    }
  }
  return null
}

function onWheel(event: WheelEvent) {
  if (viewMode.value !== 'camera') {
    return
  }
  event.preventDefault()
  cameraFov.value = Math.max(20, Math.min(90, cameraFov.value + (event.deltaY > 0 ? 2 : -2)))
  applyCameraRig()
  if (selectedShot.value) {
    selectedShot.value.fov = cameraFov.value
    saveShots()
  }
}

function onPointerDown(event: PointerEvent) {
  pointerStart.x = event.clientX
  pointerStart.y = event.clientY
  dragTarget = null
  if ((transform as unknown as { dragging?: boolean } | null)?.dragging) {
    return
  }
  // 先看有没有点中机位标记：机位不在 objects 里，原来看不到也选不中
  const shotId = pickShot(event)
  if (shotId) {
    const target = shots.value.find((item) => item.id === shotId)
    if (target) {
      selectShot(target)
      return
    }
  }
  const hit = pickObject(event)
  if (hit && hit === selected.value && raycaster && orbitCamera && renderer) {
    // 已选中的角色/物体：按住直接拖，沿地面移动
    const rect = renderer.domElement.getBoundingClientRect()
    const pointer = new THREE.Vector2(
      ((event.clientX - rect.left) / rect.width) * 2 - 1,
      -((event.clientY - rect.top) / rect.height) * 2 + 1
    )
    raycaster.setFromCamera(pointer, orbitCamera)
    if (raycaster.ray.intersectPlane(dragPlane, dragStartPoint)) {
      pushHistory()
      dragStartPos.copy(hit.position)
      dragTarget = hit
      if (orbit) {
        orbit.enabled = false
      }
    }
  }
}

function onPointerMove(event: PointerEvent) {
  if (!dragTarget || !raycaster || !orbitCamera || !renderer) {
    return
  }
  // 轻微抖动不算拖动：避免点一下就把角色拖走
  if (Math.abs(event.clientX - pointerStart.x) < 4 && Math.abs(event.clientY - pointerStart.y) < 4) {
    return
  }
  // 拖坐标轴时 TransformControls 自己接管，别再整体移动
  if ((transform as unknown as { dragging?: boolean } | null)?.dragging) {
    dragTarget = null
    return
  }
  const rect = renderer.domElement.getBoundingClientRect()
  const pointer = new THREE.Vector2(
    ((event.clientX - rect.left) / rect.width) * 2 - 1,
    -((event.clientY - rect.top) / rect.height) * 2 + 1
  )
  raycaster.setFromCamera(pointer, orbitCamera)
  if (raycaster.ray.intersectPlane(dragPlane, dragPoint)) {
    // 相对按下点位移：轻点手抖不会把角色瞬移到远处
    let x = Math.max(-40, Math.min(40, dragStartPos.x + (dragPoint.x - dragStartPoint.x)))
    let z = Math.max(-40, Math.min(40, dragStartPos.z + (dragPoint.z - dragStartPoint.z)))
    if (snapToGrid.value) {
      const step = 0.25
      x = Math.round(x / step) * step
      z = Math.round(z / step) * step
    }
    dragTarget.position.x = x
    dragTarget.position.z = z
    if (selectionRing) {
      selectionRing.position.set(x, 0.02, z)
    }
  }
}

function onPointerUp(event: PointerEvent) {
  if (dragTarget) {
    dragTarget = null
    if (orbit) {
      orbit.enabled = true
    }
    bumpObjects()
    // 拖动角色结束要写回节点，否则关掉导演台位置就丢了
    saveStage()
    return
  }
  if (!raycaster || !orbitCamera || !scene) {
    return
  }
  // 拖动视角时不改变选择
  if (Math.abs(event.clientX - pointerStart.x) > 4 || Math.abs(event.clientY - pointerStart.y) > 4) {
    return
  }
  const rect = renderer!.domElement.getBoundingClientRect()
  const pointer = new THREE.Vector2(
    ((event.clientX - rect.left) / rect.width) * 2 - 1,
    -((event.clientY - rect.top) / rect.height) * 2 + 1
  )
  raycaster.setFromCamera(pointer, orbitCamera)
  const hits = raycaster.intersectObjects(objects, true)
  const hit = hits.map((item) => rootOf(item.object)).find((item) => item && objects.includes(item)) ?? null
  select(hit)
}

/** 找到对象所属的顶层组（人物是 Group，点中手臂也要选中整体）。 */
function rootOf(object: THREE.Object3D): THREE.Object3D | null {
  let current: THREE.Object3D | null = object
  while (current) {
    if (objects.includes(current)) {
      return current
    }
    current = current.parent
  }
  return null
}

function onToggleBones() {
  if (showBones.value && selected.value?.userData?.stage3d?.kind !== 'person') {
    ElMessage.warning('先选中一个人物再显示骨骼')
  }
  refreshSkeletonHelper()
  refreshObjectRows()
}

function clearBoneVisuals() {
  if (boneVisuals) {
    scene?.remove(boneVisuals)
    boneVisuals.traverse((child) => {
      const mesh = child as THREE.Mesh
      mesh.geometry?.dispose?.()
      if (Array.isArray(mesh.material)) {
        mesh.material.forEach((item) => item.dispose())
      } else {
        mesh.material?.dispose?.()
      }
    })
    boneVisuals = null
  }
  bonePairs.length = 0
  boneJoints.length = 0
}

/** 每帧更新骨骼线：按骨骼世界坐标画粗圆柱 + 关节球。 */
function updateBoneVisuals() {
  if (!boneVisuals) {
    return
  }
  const pa = new THREE.Vector3()
  const pb = new THREE.Vector3()
  const dir = new THREE.Vector3()
  const up = new THREE.Vector3(0, 1, 0)
  for (const pair of bonePairs) {
    pair.parent.getWorldPosition(pa)
    pair.bone.getWorldPosition(pb)
    dir.subVectors(pb, pa)
    const length = dir.length()
    pair.mesh.position.copy(pa).addScaledVector(dir, 0.5)
    pair.mesh.scale.set(1, Math.max(0.001, length), 1)
    if (length > 0.0001) {
      pair.mesh.quaternion.setFromUnitVectors(up, dir.clone().normalize())
    }
  }
  for (const joint of boneJoints) {
    joint.bone.getWorldPosition(joint.mesh.position)
  }
}

/** 选中人物时按需显示骨骼（粗线 + 关节球，不受模型遮挡）。 */
/** 生成文字标签 Sprite（相机图标/机位名）。 */
function makeLabelSprite(text: string, color = '#ffb020', bg: string | null = 'rgba(20,22,28,0.85)'): THREE.Sprite {
  const canvas = document.createElement('canvas')
  canvas.width = 512
  canvas.height = 128
  const ctx = canvas.getContext('2d')!
  if (bg) {
    ctx.fillStyle = bg
    ctx.beginPath()
    ctx.roundRect(0, 20, 512, 88, 20)
    ctx.fill()
  }
  ctx.font = 'bold 44px system-ui, -apple-system, sans-serif'
  ctx.textAlign = 'center'
  ctx.textBaseline = 'middle'
  // 无底色时加黑描边，亮场景也看得清，又不挡别人
  if (!bg) {
    ctx.lineWidth = 8
    ctx.strokeStyle = 'rgba(0,0,0,0.85)'
    ctx.strokeText(text, 256, 64)
  }
  ctx.fillStyle = color
  ctx.fillText(text, 256, 64)
  const texture = new THREE.CanvasTexture(canvas)
  texture.colorSpace = THREE.SRGBColorSpace
  const material = new THREE.SpriteMaterial({ map: texture, depthTest: false, transparent: true })
  const sprite = new THREE.Sprite(material)
  sprite.scale.set(1.6, 0.4, 1)
  return sprite
}

let shotMarkers: THREE.Group | null = null

/** 在场景里给每个机位画相机图标 + 名称 + 取景框。 */
function rebuildShotMarkers() {
  if (shotMarkers) {
    scene?.remove(shotMarkers)
    shotMarkers.traverse((child) => {
      const mesh = child as THREE.Mesh
      mesh.geometry?.dispose?.()
      if (!Array.isArray(mesh.material) && mesh.material) {
        mesh.material.dispose()
      }
    })
    shotMarkers = null
  }
  if (!scene) {
    return
  }
  // 机位：只显示小相机图标 + 名称标签（不画取景框，避免遮挡画面）
  const group = new THREE.Group()
  for (const shot of shots.value) {
    const marker = new THREE.Group()
    marker.position.set(...shot.position)
    const dir = new THREE.Vector3(...shot.target).sub(marker.position)
    if (dir.length() > 1e-4) {
      marker.quaternion.setFromUnitVectors(new THREE.Vector3(0, 0, -1), dir.normalize())
    }
    const label = makeLabelSprite(`🎥 ${shot.name}`)
    label.scale.set(0.9, 0.22, 1)
    label.position.set(0, 0.22, 0)
    marker.add(label)
    const body = new THREE.Mesh(
      new THREE.BoxGeometry(0.1, 0.07, 0.06),
      new THREE.MeshBasicMaterial({ color: shot.id === selectedShot.value?.id ? 0x3ddc97 : 0xffb020 })
    )
    marker.add(body)
    // 透明拾取盒：原来的机身只有 0.1×0.07 米，鼠标几乎点不中，
    // 场景里就一直选不中机位（只能从左侧列表点）
    const hitBox = new THREE.Mesh(
      new THREE.BoxGeometry(0.34, 0.34, 0.34),
      new THREE.MeshBasicMaterial({ transparent: true, opacity: 0, depthWrite: false })
    )
    hitBox.userData.shotId = shot.id
    marker.add(hitBox)
    marker.userData.shotId = shot.id
    const lens = new THREE.Mesh(
      new THREE.ConeGeometry(0.03, 0.06, 8),
      new THREE.MeshBasicMaterial({ color: 0xffb020 })
    )
    lens.rotation.x = Math.PI / 2
    lens.position.set(0, 0, -0.07)
    marker.add(lens)
    group.add(marker)
  }
  scene.add(group)
  shotMarkers = group
}

watch(shots, () => rebuildShotMarkers(), { deep: true })

function refreshSkeletonHelper() {
  clearBoneVisuals()
  const object = selected.value
  if (!showBones.value || !object || !scene) {
    return
  }
  if (object.userData.stage3d?.kind !== 'person') {
    return
  }
  object.updateMatrixWorld(true)
  const bones: THREE.Bone[] = []
  object.traverse((child) => {
    if ((child as THREE.Bone).isBone) {
      bones.push(child as THREE.Bone)
    }
  })
  if (!bones.length) {
    return
  }
  const group = new THREE.Group()
  const lineMaterial = new THREE.MeshBasicMaterial({
    color: 0x00e5a0,
    depthTest: false,
    depthWrite: false,
    transparent: true,
    opacity: 0.95
  })
  const jointMaterial = new THREE.MeshBasicMaterial({
    color: 0x7dfad2,
    depthTest: false,
    depthWrite: false,
    transparent: true,
    opacity: 0.95
  })
  for (const bone of bones) {
    const parent = bone.parent as THREE.Bone | null
    if (parent && (parent as THREE.Bone).isBone) {
      const mesh = new THREE.Mesh(new THREE.CylinderGeometry(0.011, 0.011, 1, 8), lineMaterial)
      mesh.renderOrder = 999
      group.add(mesh)
      bonePairs.push({ bone, parent, mesh })
    }
    const joint = new THREE.Mesh(new THREE.SphereGeometry(0.016, 10, 8), jointMaterial)
    joint.renderOrder = 1000
    group.add(joint)
    boneJoints.push({ bone, mesh: joint })
  }
  scene.add(group)
  boneVisuals = group
  updateBoneVisuals()
}

function select(object: THREE.Object3D | null) {
  selected.value = object
  if (object) {
    selectedShot.value = null
  }
  if (selectionRing) {
    if (object) {
      const kind = String(object.userData.stage3d?.kind ?? 'box')
      const color = kind === 'person' ? 0x3ddc97 : kind === 'group' ? 0x8b5cf6 : kind === 'model' ? 0xff9f45 : 0x5b8fd6
      ;(selectionRing.material as THREE.MeshBasicMaterial).color.setHex(color)
      selectionRing.position.set(object.position.x, 0.02, object.position.z)
      selectionRing.visible = true
    } else {
      selectionRing.visible = false
    }
  }
  if (!transform) {
    return
  }
  if (object) {
    ;(transform as unknown as { visible: boolean }).visible = true
    transform.attach(object)
    const color = findColor(object)
    selectedColor.value = color ? `#${color.getHexString()}` : '#8b8f98'
  } else {
    transform.detach()
  }
  refreshSkeletonHelper()
}

function findColor(object: THREE.Object3D): THREE.Color | null {
  let color: THREE.Color | null = null
  object.traverse((child) => {
    const mesh = child as THREE.Mesh
    if (!color && mesh.material instanceof THREE.MeshStandardMaterial) {
      color = mesh.material.color
    }
  })
  return color
}

function material(color = 0x8b8f98) {
  return new THREE.MeshStandardMaterial({ color, roughness: 0.85, metalness: 0.05 })
}

export type PersonPose =
  | 'stand' | 'tpose' | 'walk' | 'run' | 'sit' | 'crouch' | 'kneel' | 'kneel2'
  | 'hips' | 'lean' | 'bow' | 'think' | 'fight' | 'kick' | 'throw' | 'push'
  | 'wave' | 'reach' | 'arms' | 'phone' | 'lie'

/** 人物相对调节（度）：身体=整体，躯干、头=局部。 */
export interface PersonRot {
  body: { x: number; y: number; z: number }
  torso: { x: number; y: number; z: number }
  head: { x: number; y: number; z: number }
}

const DEG = Math.PI / 180

function defaultRot(): PersonRot {
  return {
    body: { x: 0, y: 0, z: 0 },
    torso: { x: 0, y: 0, z: 0 },
    head: { x: 0, y: 0, z: 0 }
  }
}

export type PersonBuild = 'standard' | 'strong' | 'slim' | 'teen' | 'child' | 'broad' | 'chibi'

/* ---------- 骨骼素模（CesiumMan，CC-BY 4.0） ---------- */
/** 模板骨架与各骨骼的 rest 四元数：姿势在 rest 之上叠加旋转。 */
let personTemplate: THREE.Object3D | null = null
let personTemplateLoading = false
const BONE_REST = new Map<string, THREE.Quaternion>()
/** 各骨骼相对骨架根的 rest 世界旋转：姿势/滑块按世界轴计算，避免猜局部轴 */
const BONE_REST_WORLD = new Map<string, THREE.Quaternion>()

let personTemplatePromise: Promise<void> | null = null

function ensurePersonTemplate(): Promise<void> {
  if (personTemplate) {
    return Promise.resolve()
  }
  if (personTemplatePromise) {
    return personTemplatePromise
  }
  personTemplatePromise = (async () => {
  try {
    let gltf
    try {
      gltf = await modelLoader.loadAsync('/models/user.glb')
    } catch {
      gltf = await modelLoader.loadAsync('/models/CesiumMan.glb')
    }
    const root = gltf.scene
    // 模型 rest 是侧身（面朝 +X，左右沿 Z）：转 90° 让它面朝 +Z，和姿势表 / 机位默认朝向对齐。
    // 这步只改整体朝向；姿势用的是骨架根空间，所以姿势轴要另行按下面的注释修正。
    root.rotateY(-Math.PI / 2)
    root.updateMatrixWorld(true)
    const rootInverse = new THREE.Quaternion()
    root.getWorldQuaternion(rootInverse).invert()
    root.traverse((child) => {
      if ((child as THREE.Bone).isBone) {
        BONE_REST.set(child.name, child.quaternion.clone())
        const world = new THREE.Quaternion()
        child.getWorldQuaternion(world)
        BONE_REST_WORLD.set(child.name, rootInverse.clone().multiply(world))
      }
    })
    personTemplate = root
  } catch {
    // 加载失败继续用几何素模
    personTemplate = null
  } finally {
    personTemplateLoading = false
    personTemplatePromise = null
  }
  })()
  return personTemplatePromise
}

const BONE = {
  hips: 'Hip',
  spine: 'Spine01',
  chest: 'Spine02',
  neck: 'NeckTwist01',
  head: 'Head',
  legR: 'R_Thigh',
  kneeR: 'R_Calf',
  legL: 'L_Thigh',
  kneeL: 'L_Calf',
  armR: 'R_Upperarm',
  elbowR: 'R_Forearm',
  armL: 'L_Upperarm',
  elbowL: 'L_Forearm'
}

const WORLD_AXES = {
  x: new THREE.Vector3(1, 0, 0),
  y: new THREE.Vector3(0, 1, 0),
  z: new THREE.Vector3(0, 0, 1)
}

/** 绕「世界轴」旋转骨骼：用 rest 世界旋转把世界轴增量换到骨骼局部轴。 */
function poseBoneWorld(root: THREE.Object3D, name: string, axis: 'x' | 'y' | 'z', angle: number) {
  const bone = root.getObjectByName(name)
  if (!bone) {
    return
  }
  const worldDelta = new THREE.Quaternion().setFromAxisAngle(WORLD_AXES[axis], angle)
  const restWorld = BONE_REST_WORLD.get(name)
  const localDelta = restWorld
    ? restWorld.clone().invert().multiply(worldDelta).multiply(restWorld)
    : worldDelta
  // 累积：同一骨骼可以先后叠加多个世界轴旋转
  bone.quaternion.multiply(localDelta)
}

/** 直接用世界四元数旋转骨骼（用于手臂/腿的多轴复合，避免多次单轴累积穿插）。 */
function poseBoneWorldQuat(root: THREE.Object3D, name: string, worldQuat: THREE.Quaternion) {
  const bone = root.getObjectByName(name)
  if (!bone) {
    return
  }
  const restWorld = BONE_REST_WORLD.get(name)
  const restLocal = BONE_REST.get(name)
  const localDelta = restWorld
    ? restWorld.clone().invert().multiply(worldQuat).multiply(restWorld)
    : worldQuat.clone()
  bone.quaternion.copy(restLocal ?? bone.quaternion).multiply(localDelta)
}

/** 绕骨骼自身局部轴旋转（前臂等沿 X 的骨骼用世界轴会变成自转）。 */
function poseBoneLocal(root: THREE.Object3D, name: string, axis: 'x' | 'y' | 'z', angle: number) {
  const bone = root.getObjectByName(name)
  if (!bone) {
    return
  }
  const restLocal = BONE_REST.get(name)
  const delta = new THREE.Quaternion().setFromAxisAngle(WORLD_AXES[axis], angle)
  bone.quaternion.copy(restLocal ?? bone.quaternion).multiply(delta)
}

function poseBone(root: THREE.Object3D, name: string, x = 0, y = 0, z = 0) {
  const bone = root.getObjectByName(name)
  if (!bone) {
    return
  }
  const rest = BONE_REST.get(name)
  const offset = new THREE.Quaternion().setFromEuler(new THREE.Euler(x, y, z))
  if (rest) {
    bone.quaternion.copy(rest).multiply(offset)
  } else {
    bone.quaternion.multiply(offset)
  }
}

/** 骨骼姿势表（CesiumMan 骨架）：角度为弧度，在 rest 上叠加。 */
/** LibTV 导演台的姿势角度表（度）：body/torso=[bend,turn,tilt] head=[nod,turn,tilt]
 *  arm=[raise,straddle,turn] elbow/knee=[bend] leg=[raise,straddle,turn] */
const LIBTV_POSES: Record<string, Record<string, number[]>> = {
  stand: { head: [-10, 0, 0], l_arm: [0, -4, 0], r_arm: [0, -4, 0], l_elbow: [24], r_elbow: [24] },
  walk: { torso: [3, 5, 0], l_arm: [26, -4, 0], r_arm: [-6, -2, -2], l_elbow: [20], r_elbow: [15], l_leg: [-10, 0, 0], r_leg: [36, -2, 0], l_knee: [22], r_knee: [41] },
  run: { body: [-2, 0, 0], l_arm: [-18, -2, 8], r_arm: [16, -2, 10], l_elbow: [40], r_elbow: [50], l_leg: [50, 0, 0], r_leg: [-20, 0, 0], l_knee: [18], r_knee: [36] },
  sit: { body: [-5, 0, 0], torso: [5, 0, 0], l_elbow: [80], r_elbow: [80], l_leg: [90, 5, 0], r_leg: [90, 5, 0], l_knee: [90], r_knee: [90] },
  crouch: { torso: [45, 0, 0], head: [-15, 0, 0], l_arm: [39, -2, 26], r_arm: [20, 2, 30], l_elbow: [87], r_elbow: [100], l_leg: [120, 12, 14], r_leg: [115, 12, 14], l_knee: [130], r_knee: [125] },
  kneel: { torso: [21, 0, 0], l_leg: [90, 0, 4], r_leg: [27, 0, 0], l_knee: [74], r_knee: [89] },
  kneel2: { torso: [0, 0, 0], l_leg: [0, 0, 0], r_leg: [0, 0, 0], l_knee: [95], r_knee: [95] },
  hips: { l_arm: [-15, 20, 0], r_arm: [-15, 20, 0], l_elbow: [55], r_elbow: [55] },
  // 抱臂：两条前臂横抱在胸前（肘弯 110° + 绕上下轴 90° 把前臂转成横向）
  arms: { l_arm: [10, 0, 0], r_arm: [10, 0, 0], l_elbow: [130, -90], r_elbow: [130, -90] },
  wave: { head: [-5, 15, 5], r_arm: [160, -20, 0], r_elbow: [40] },
  reach: { r_arm: [90, 0, 0], r_elbow: [0] },
  phone: { head: [17, 0, 0], l_arm: [40, -40, 0], r_arm: [30, -40, 0], l_elbow: [110], r_elbow: [120] },
  push: { torso: [19, 0, 0], l_arm: [100, 6, 5], r_arm: [101, 11, 0], l_elbow: [14], r_elbow: [0] },
  bow: { torso: [45, 0, 0], head: [20, 0, 0] },
  think: { head: [10, -10, 5], r_arm: [50, -30, 0], r_elbow: [100] },
  // T 型是「侧平举」：手臂本来就垂着，要用 straddle 外展 90°，不是 raise 前抬
  tpose: { l_arm: [0, 90, 0], r_arm: [0, 90, 0] },
  lean: { torso: [0, 0, 15], l_arm: [20, 0, 0], r_arm: [10, 0, 0] },
  fight: { torso: [10, 0, 0], l_arm: [70, -25, 0], r_arm: [70, -25, 0], l_elbow: [120], r_elbow: [120] },
  kick: { l_leg: [80, 0, 0], r_knee: [20], l_arm: [20, 0, 0], r_arm: [20, 0, 0] },
  throw: { r_arm: [150, 10, 0], r_elbow: [30], torso: [0, 10, 0] },
  // 躺必须进这张表：漏在上面会让它落到给 T-pose 模型写的旧分支，
  // 那个分支会把手臂重新抬平（左右手高度差 0.6 米）。
  lie: { body: [-90, 0, 0], l_arm: [0, 18, 0], r_arm: [0, 18, 0] }
}

const LIBTV_DEG = Math.PI / 180

/** 按 LibTV 的角度表应用姿势（模型 T-pose：先放下手臂再叠加 raise/straddle）。 */
function applyLibTvPose(root: THREE.Object3D, body: THREE.Group, pose: PersonPose, phase = 0): boolean {
  const table = LIBTV_POSES[pose]
  if (!table) {
    return false
  }
  const swing = pose === 'run' ? 15 : pose === 'walk' ? 8 : 0
  /**
   * 骨架根空间里的人体轴。模型 rest 面朝 +X（左右沿 Z、前后沿 X），
   * 所以「左右轴」是 Z、「前后轴」是 X —— 姿势表按解剖轴写，必须映射到这两个轴，
   * 否则前抬会变成侧抬（曾经整套姿势差 90° 就是这个原因）。
   */
  const AX_LATERAL = new THREE.Vector3(0, 0, 1) // 左右轴：前抬 / 前倾 / 屈膝绕它
  const AX_FRONTAL = new THREE.Vector3(1, 0, 0) // 前后轴：外展 / 侧倾绕它
  const AX_VERTICAL = new THREE.Vector3(0, 1, 0) // 上下轴：转身绕它
  // 躯干：bend 前倾（绕左右轴，负角）、turn 转身（Y）、tilt 侧倾（绕前后轴）
  const apply = (bone: string, values: number[] | undefined, signs: [number, number, number] = [1, 1, 1]) => {
    if (!values) {
      return
    }
    poseBoneWorldQuat(
      root,
      bone,
      new THREE.Quaternion()
        .setFromAxisAngle(AX_LATERAL, -values[0] * LIBTV_DEG * signs[0])
        .multiply(
          new THREE.Quaternion().setFromAxisAngle(
            AX_FRONTAL,
            (values.length > 2 ? values[2] : 0) * LIBTV_DEG * signs[2]
          )
        )
        .multiply(
          new THREE.Quaternion().setFromAxisAngle(AX_VERTICAL, (values.length > 1 ? values[1] : 0) * LIBTV_DEG * signs[1])
        )
    )
  }
  if (table.body) {
    body.rotation.x = table.body[0] * LIBTV_DEG
    body.rotation.y = table.body[1] * LIBTV_DEG
    body.rotation.z = table.body[2] * LIBTV_DEG
  }
  apply(BONE.spine, table.torso)
  // 头：nod 低头正（绕左右轴负角）、turn 转头（Y）、tilt 歪头（绕前后轴）
  if (table.head) {
    poseBoneWorldQuat(
      root,
      BONE.head,
      new THREE.Quaternion()
        .setFromAxisAngle(AX_LATERAL, -table.head[0] * LIBTV_DEG)
        .multiply(new THREE.Quaternion().setFromAxisAngle(AX_FRONTAL, (table.head[2] ?? 0) * LIBTV_DEG))
        .multiply(new THREE.Quaternion().setFromAxisAngle(AX_VERTICAL, table.head[1] * LIBTV_DEG))
    )
  }
  // 手臂：raise 前抬（绕左右轴）、straddle 外展（绕前后轴，左正右负）、turn 绕上下轴
  const arm = (side: 'L' | 'R', values: number[] | undefined, elbow: number[] | undefined) => {
    const armBone = side === 'L' ? BONE.armL : BONE.armR
    const elbowBone = side === 'L' ? BONE.elbowL : BONE.elbowR
    const armSwing = swing ? (side === 'L' ? -Math.sin(phase) : Math.sin(phase)) * swing * 0.8 : 0
    // 没写手臂角度的姿势：默认不额外外展（模型 rest 的手臂本来就离身体几厘米，
    // 再叠 8~10° 就会变成向外撑开——站立时手比肩还宽，是「手臂往外撇」的根因）
    const v = values ?? [0, 0, 0]
    const raise = ((v[0] ?? 0) + armSwing) * LIBTV_DEG
    const straddle = (v[1] ?? 0) * LIBTV_DEG
    // 基础 4° 内收：让上臂贴向躯干。模型 rest 的手臂本身已离身体几厘米，
    // 再往外加就会变成「胳膊肘外撇」，站立时手比肩还宽。
    const spread = (side === 'L' ? -4 : 4) * LIBTV_DEG
    const xAngle = side === 'L' ? spread + straddle : spread - straddle
    const worldQuat = new THREE.Quaternion()
      .setFromAxisAngle(AX_LATERAL, raise)
      .multiply(new THREE.Quaternion().setFromAxisAngle(AX_FRONTAL, xAngle))
    if (v.length > 2 && v[2]) {
      worldQuat.multiply(new THREE.Quaternion().setFromAxisAngle(AX_VERTICAL, v[2] * LIBTV_DEG))
    }
    poseBoneWorldQuat(root, armBone, worldQuat)
    const bend = Math.max(elbow?.[0] ?? 0, pose === 'tpose' ? 0 : 12)
    // elbow[1]：前臂绕上下轴转，把前臂从「朝前伸」转到「横向」。抱臂这种
    // 需要两条前臂横抱在胸前的姿势光靠弯肘做不出来（弯肘只能让前臂前后摆）。
    const twist = (elbow?.[1] ?? 0) * (side === 'L' ? 1 : -1) * LIBTV_DEG
    if (bend || twist) {
      // 肘部必须绕「世界左右轴」弯，不能用局部轴：局部 Z 在手肘骨骼上是斜向外
      // 上方的，弯 80° 会把前臂往外推开 0.18 米、抬高 0.23 米（「胳膊肘外撇」的根因）。
      // 顺序是「先弯再绕上下轴转」——反过来转完再弯，横向效果会被弯肘抵消。
      const q = new THREE.Quaternion()
        .setFromAxisAngle(AX_VERTICAL, twist)
        .multiply(new THREE.Quaternion().setFromAxisAngle(AX_LATERAL, bend * LIBTV_DEG))
      poseBoneWorldQuat(root, elbowBone, q)
    }
  }
  arm('L', table.l_arm, table.l_elbow)
  arm('R', table.r_arm, table.r_elbow)
  // 腿：raise 前抬（绕左右轴）、straddle 外展（绕前后轴，左正右负）、knee 向后弯（绕左右轴负角）
  const leg = (side: 'L' | 'R', values: number[] | undefined, knee: number[] | undefined) => {
    const legBone = side === 'L' ? BONE.legL : BONE.legR
    const kneeBone = side === 'L' ? BONE.kneeL : BONE.kneeR
    if (values) {
      const raise = values[0] + (swing ? (side === 'L' ? Math.sin(phase) : -Math.sin(phase)) * swing : 0)
      poseBoneWorld(root, legBone, 'z', raise * LIBTV_DEG)
      if (values.length > 1) {
        poseBoneWorld(root, legBone, 'x', (side === 'L' ? 1 : -1) * values[1] * LIBTV_DEG)
      }
      if (values.length > 2) {
        poseBoneWorld(root, legBone, 'y', values[2] * LIBTV_DEG)
      }
    }
    if (knee) {
      poseBoneWorld(root, kneeBone, 'z', -knee[0] * LIBTV_DEG)
    }
  }
  leg('L', table.l_leg, table.l_knee)
  leg('R', table.r_leg, table.r_knee)
  // 躺：整体绕左右轴倒下，并抬到地面高度（不走自动贴地）
  if (pose === 'lie') {
    body.position.y = 0.15
  }
  return true
}

function applyModelPose(root: THREE.Object3D, body: THREE.Group, pose: PersonPose, phase = 0) {
  // 世界轴约定：模型面向 +Z，腿/臂自然向下。
  // 腿臂前摆 = 绕 X 负角度；前倾 = 绕 X 正角度；外展/举高 = 绕 Z（右正左负）。
  root.traverse((child) => {
    if ((child as THREE.Bone).isBone) {
      const rest = BONE_REST.get(child.name)
      if (rest) {
        child.quaternion.copy(rest)
      }
    }
  })
  if (applyLibTvPose(root, body, pose, phase)) {
    return
  }
  // 模型是 T-pose：除 T 型外，先把双臂绕 Z 放下，再叠加姿势角度
  const dropArms = () => {
    // 实测模型手臂沿 -X/+X 的方向与坐标轴相反：用 +1.5 / -1.5 才会向下垂
    poseBoneWorld(root, BONE.armR, 'z', 1.5)
    poseBoneWorld(root, BONE.armL, 'z', -1.5)
  }
  if (pose !== 'tpose') {
    dropArms()
  }
  const leg = (side: 'R' | 'L', angleX: number, angleZ = 0) => {
    const name = side === 'R' ? BONE.legR : BONE.legL
    poseBoneWorld(root, name, 'x', angleX)
    if (angleZ) {
      poseBoneWorld(root, name, 'z', angleZ)
    }
  }
  const knee = (side: 'R' | 'L', angleX: number) => {
    poseBoneWorld(root, side === 'R' ? BONE.kneeR : BONE.kneeL, 'x', angleX)
  }
  const arm = (side: 'R' | 'L', angleX: number, angleZ = 0) => {
    const name = side === 'R' ? BONE.armR : BONE.armL
    poseBoneWorld(root, name, 'x', angleX)
    if (angleZ) {
      poseBoneWorld(root, name, 'z', angleZ)
    }
  }
  const elbow = (side: 'R' | 'L', angleX: number) => {
    poseBoneWorld(root, side === 'R' ? BONE.elbowR : BONE.elbowL, 'x', angleX)
  }
  switch (pose) {
    case 'tpose':
      arm('R', 0, 1.5)
      arm('L', 0, -1.5)
      break
    case 'walk':
      leg('R', -0.45)
      leg('L', 0.45)
      arm('R', 0.35)
      arm('L', -0.35)
      break
    case 'run':
      leg('R', -0.6)
      leg('L', 0.6)
      knee('R', 0.45)
      knee('L', 0.95)
      arm('R', 0.55)
      arm('L', -0.55)
      elbow('R', -0.5)
      elbow('L', -0.5)
      poseBoneWorld(root, BONE.spine, 'x', 0.18)
      break
    case 'sit':
      leg('R', -1.5)
      leg('L', -1.5)
      knee('R', 1.4)
      knee('L', 1.4)
      arm('R', -0.55)
      arm('L', -0.55)
      elbow('R', -0.7)
      elbow('L', -0.7)
      break
    case 'crouch':
      leg('R', -1.0)
      leg('L', -1.0)
      knee('R', 1.45)
      knee('L', 1.45)
      poseBoneWorld(root, BONE.spine, 'x', 0.2)
      arm('R', -0.55)
      arm('L', -0.55)
      elbow('R', -1.1)
      elbow('L', -1.1)
      break
    case 'kneel':
      leg('R', -1.4)
      knee('R', 1.4)
      leg('L', 0)
      knee('L', 1.6)
      arm('R', -0.5)
      elbow('R', -0.9)
      break
    case 'kneel2':
      knee('R', 1.55)
      knee('L', 1.55)
      arm('R', -0.35)
      arm('L', -0.35)
      elbow('R', -0.9)
      elbow('L', -0.9)
      break
    case 'hips':
      arm('R', 0, 0.85)
      arm('L', 0, -0.85)
      elbow('R', -0.9)
      elbow('L', -0.9)
      break
    case 'lean':
      poseBoneWorld(root, BONE.spine, 'z', 0.2)
      poseBoneWorld(root, BONE.chest, 'z', 0.1)
      arm('L', -0.8, -1.1)
      elbow('L', -0.1)
      break
    case 'bow':
      poseBoneWorld(root, BONE.spine, 'x', 1.1)
      poseBoneWorld(root, BONE.neck, 'x', 0.25)
      break
    case 'think':
      arm('R', -1.3, 0.5)
      elbow('R', -1.6)
      poseBoneWorld(root, BONE.neck, 'x', 0.2)
      break
    case 'fight':
      arm('R', -1.0, 0.2)
      arm('L', -1.0, -0.2)
      elbow('R', -1.1)
      elbow('L', -1.1)
      leg('R', 0, 0.18)
      leg('L', 0, -0.18)
      poseBoneWorld(root, BONE.spine, 'x', 0.1)
      break
    case 'kick':
      leg('R', -1.15)
      knee('R', 0.35)
      arm('R', 0, 0.9)
      arm('L', 0, -0.9)
      break
    case 'throw':
      arm('R', 1.3)
      arm('L', -0.6)
      poseBoneWorld(root, BONE.spine, 'x', -0.1)
      break
    case 'push':
      arm('R', -1.4)
      arm('L', -1.4)
      elbow('R', 0.25)
      elbow('L', 0.25)
      poseBoneWorld(root, BONE.spine, 'x', 0.25)
      break
    case 'wave':
      arm('R', 0, 2.6)
      elbow('R', -0.7)
      break
    case 'reach':
      arm('R', -1.45)
      elbow('R', -0.2)
      break
    case 'arms':
      arm('R', 0, 0.5)
      arm('L', 0, -0.5)
      elbow('R', -1.5)
      elbow('L', -1.5)
      break
    case 'phone':
      arm('R', -1.0, 0.2)
      arm('L', -1.0, -0.2)
      elbow('R', -1.3)
      elbow('L', -1.3)
      poseBoneWorld(root, BONE.neck, 'x', 0.3)
      break
    case 'lie':
      body.rotation.x = -Math.PI / 2
      body.position.y = 0.15
      break
    default:
      break
  }
}

/** 骨骼素模：克隆模板 → 白模材质 → 姿势骨骼 → 返回外层组（位置/朝向由调用方设置）。 */
function createPersonModel(gender: 'male' | 'female', color: number, pose: PersonPose, rot: PersonRot | undefined,
                           build: PersonBuild) {
  const cfg = BUILDS[build] ?? BUILDS.standard
  const group = new THREE.Group()
  const bodyGroup = new THREE.Group()
  group.add(bodyGroup)
  const clone = SkeletonUtils.clone(personTemplate!)
  // 导演台灯光偏暗：纯 color 会压成黑灰，加一点同色自发光让角色可辨认
  const baseColor = new THREE.Color(color)
  const mat = new THREE.MeshStandardMaterial({
    color,
    roughness: 0.8,
    metalness: 0.05,
    emissive: baseColor.clone().multiplyScalar(0.28)
  })
  clone.traverse((child) => {
    const mesh = child as THREE.Mesh
    if (mesh.isMesh) {
      mesh.material = mat
      mesh.frustumCulled = false
    }
  })
  bodyGroup.add(clone)
  group.scale.setScalar(cfg.scale)
  applyModelPose(clone, bodyGroup, pose)
  // 自动贴地：按脚踝（跪姿含膝盖）最低点把整个人放到地面，避免悬空/穿地
  if (pose !== 'lie') {
    clone.updateMatrixWorld(true)
    const lowestOf = (names: string[]) => {
      let lowest = Infinity
      for (const name of names) {
        const bone = clone.getObjectByName(name)
        if (bone) {
          lowest = Math.min(lowest, bone.getWorldPosition(new THREE.Vector3()).y)
        }
      }
      return lowest
    }
    const feet = lowestOf(['L_Foot', 'R_Foot'])
    const knees = lowestOf(['L_Calf', 'R_Calf'])
    const lowest = Math.min(feet, knees)
    if (Number.isFinite(lowest)) {
      // 骨骼在关节内部，留 5cm 让脚/膝贴地
      bodyGroup.position.y += 0.05 - lowest
    }
  }
  const spine = clone.getObjectByName(BONE.spine)
  const neck = clone.getObjectByName(BONE.neck)
  group.userData.baseRot = {
    body: bodyGroup.rotation.clone(),
    torso: spine ? spine.rotation.clone() : new THREE.Euler(),
    head: neck ? neck.rotation.clone() : new THREE.Euler()
  }
  group.userData.parts = {
    body: bodyGroup,
    torso: spine ?? bodyGroup,
    head: neck ?? bodyGroup
  }
  group.userData.stage3d = {
    kind: 'person',
    gender,
    color: `#${new THREE.Color(color).getHexString()}`,
    pose,
    build,
    rot: rot ?? defaultRot()
  }
  group.userData.baseBodyY = bodyGroup.position.y
  applyPersonRot(group, group.userData.stage3d.rot)
  return group
}

/** 有骨骼模板就用模型，否则回退几何素模。 */
function createPersonV2(gender: 'male' | 'female', color: number, pose: PersonPose = 'stand',
                        rot?: PersonRot, build: PersonBuild = 'standard') {
  if (personTemplate) {
    return createPersonModel(gender, color, pose, rot, build)
  }
  return createPerson(gender, color, pose, rot, build)
}

/** 体型参数：头/躯干/手臂粗细与整体高度缩放，在标准骨架上近似。 */
const BUILDS: Record<PersonBuild, { label: string; scale: number; headR: number; torsoR: [number, number]; armR: number }> = {
  standard: { label: '标准', scale: 1, headR: 0.13, torsoR: [0.16, 0.2], armR: 0.055 },
  strong: { label: '健硕', scale: 1.02, headR: 0.135, torsoR: [0.22, 0.26], armR: 0.07 },
  slim: { label: '纤细', scale: 1, headR: 0.12, torsoR: [0.12, 0.15], armR: 0.045 },
  teen: { label: '少年', scale: 0.9, headR: 0.135, torsoR: [0.13, 0.16], armR: 0.05 },
  child: { label: '儿童', scale: 0.62, headR: 0.15, torsoR: [0.12, 0.14], armR: 0.045 },
  broad: { label: '宽厚', scale: 1, headR: 0.14, torsoR: [0.24, 0.28], armR: 0.065 },
  chibi: { label: '二头身', scale: 0.55, headR: 0.24, torsoR: [0.18, 0.2], armR: 0.06 }
}

/** 人体素模：外层承担位置/朝向，内层 bodyGroup 承担身体姿势与调节，正面朝 +Z。 */
function createPerson(gender: 'male' | 'female', color: number, pose: PersonPose = 'stand', rot?: PersonRot,
                      build: PersonBuild = 'standard') {
  const cfg = BUILDS[build] ?? BUILDS.standard
  const scale = cfg.scale
  const group = new THREE.Group()
  const bodyGroup = new THREE.Group()
  group.add(bodyGroup)
  const body = material(color)
  const skin = material(0xc9a98f)
  const torsoHeight = gender === 'female' ? 0.58 : 0.62
  const headR = cfg.headR
  const headY = 1.42 + headR
  const head = new THREE.Mesh(new THREE.SphereGeometry(headR, 20, 16), skin)
  head.position.y = headY
  const torso = new THREE.Mesh(new THREE.CylinderGeometry(cfg.torsoR[0], cfg.torsoR[1], torsoHeight, 16), body)
  torso.position.y = headY - headR - torsoHeight / 2
  bodyGroup.add(head, torso)

  const legTop = headY - headR - torsoHeight
  const legRadius = Math.max(0.05, cfg.armR * 1.1)
  const legs: THREE.Mesh[] = []
  for (const x of [-0.09, 0.09]) {
    const leg = new THREE.Mesh(new THREE.CylinderGeometry(legRadius, legRadius * 0.9, legTop - 0.05, 12), body)
    leg.position.set(x, (legTop - 0.05) / 2 + 0.02, 0)
    bodyGroup.add(leg)
    legs.push(leg)
  }
  const shoulderY = headY - headR - 0.08
  const arms: THREE.Mesh[] = []
  for (const x of [-0.24, 0.24]) {
    const arm = new THREE.Mesh(new THREE.CylinderGeometry(cfg.armR, cfg.armR * 0.9, 0.56, 12), body)
    arm.position.set(x, shoulderY - 0.18, 0)
    arm.rotation.z = x > 0 ? -0.12 : 0.12
    bodyGroup.add(arm)
    arms.push(arm)
  }
  // 朝向标记：脸前的小锥体（正面 +Z）
  const nose = new THREE.Mesh(new THREE.ConeGeometry(headR * 0.38, headR * 0.9, 8), body)
  nose.rotation.x = Math.PI / 2
  nose.position.set(0, headY, headR + 0.01)
  bodyGroup.add(nose)
  group.scale.setScalar(scale)

  applyPose(pose, bodyGroup, torso, head, legs, arms)
  const base = {
    body: bodyGroup.rotation.clone(),
    torso: torso.rotation.clone(),
    head: head.rotation.clone()
  }
  group.userData.baseRot = base
  group.userData.parts = { body: bodyGroup, torso, head }
  group.userData.stage3d = {
    kind: 'person',
    gender,
    color: `#${new THREE.Color(color).getHexString()}`,
    pose,
    build,
    rot: rot ?? defaultRot()
  }
  applyPersonRot(group, group.userData.stage3d.rot)
  return group
}

/** 姿势：调整部件角度与整体高度；每个姿势从默认站姿出发设置。 */
function applyPose(pose: PersonPose, bodyGroup: THREE.Group, torso: THREE.Mesh, head: THREE.Mesh,
                   legs: THREE.Mesh[], arms: THREE.Mesh[]) {
  const [leftLeg, rightLeg] = legs
  const [leftArm, rightArm] = arms
  switch (pose) {
    case 'tpose':
      leftArm.rotation.z = 1.55
      rightArm.rotation.z = -1.55
      break
    case 'walk':
      leftLeg.rotation.x = -0.55
      rightLeg.rotation.x = 0.55
      leftArm.rotation.x = 0.5
      rightArm.rotation.x = -0.5
      break
    case 'run':
      leftLeg.rotation.x = -0.9
      rightLeg.rotation.x = 0.9
      leftArm.rotation.x = 0.9
      rightArm.rotation.x = -0.9
      torso.rotation.x = 0.2
      head.position.z = 0.06
      break
    case 'sit':
      leftLeg.rotation.x = Math.PI / 2
      rightLeg.rotation.x = Math.PI / 2
      leftLeg.position.y = 0.42
      rightLeg.position.y = 0.42
      torso.position.y -= 0.34
      head.position.y -= 0.34
      for (const arm of arms) {
        arm.position.y -= 0.34
        arm.rotation.x = -0.5
      }
      break
    case 'crouch':
      leftLeg.rotation.x = 1.1
      rightLeg.rotation.x = 1.1
      leftLeg.position.y = 0.3
      rightLeg.position.y = 0.3
      torso.position.y -= 0.5
      head.position.y -= 0.5
      for (const arm of arms) {
        arm.position.y -= 0.5
      }
      break
    case 'kneel':
      leftLeg.rotation.x = -1.3
      rightLeg.rotation.x = 1.4
      rightLeg.position.y = 0.24
      torso.position.y -= 0.42
      head.position.y -= 0.42
      for (const arm of arms) {
        arm.position.y -= 0.42
        arm.rotation.x = -0.45
      }
      break
    case 'kneel2':
      leftLeg.rotation.x = 1.35
      rightLeg.rotation.x = 1.35
      leftLeg.position.y = 0.2
      rightLeg.position.y = 0.2
      torso.position.y -= 0.55
      head.position.y -= 0.55
      for (const arm of arms) {
        arm.position.y -= 0.55
        arm.rotation.x = -0.4
      }
      break
    case 'hips':
      leftArm.rotation.z = 0.85
      rightArm.rotation.z = -0.85
      leftArm.rotation.x = -0.35
      rightArm.rotation.x = -0.35
      break
    case 'lean':
      torso.rotation.x = 0.22
      head.position.z = 0.08
      leftArm.rotation.x = -1.1
      leftArm.position.z = 0.16
      break
    case 'bow':
      torso.rotation.x = 0.85
      head.rotation.x = 0.25
      for (const arm of arms) {
        arm.rotation.x = 0.2
      }
      break
    case 'think':
      rightArm.rotation.x = -1.2
      rightArm.rotation.z = -0.5
      head.rotation.x = 0.18
      break
    case 'fight':
      leftArm.rotation.x = -1.2
      rightArm.rotation.x = -1.2
      leftLeg.rotation.z = 0.18
      rightLeg.rotation.z = -0.18
      torso.rotation.x = 0.12
      break
    case 'kick':
      rightLeg.rotation.x = -1.25
      leftArm.rotation.z = 1.1
      rightArm.rotation.z = -1.1
      torso.rotation.x = -0.1
      break
    case 'throw':
      rightArm.rotation.x = 1.4
      leftArm.rotation.x = -0.9
      torso.rotation.x = -0.12
      break
    case 'push':
      leftArm.rotation.x = -1.45
      rightArm.rotation.x = -1.45
      torso.rotation.x = 0.3
      break
    case 'wave':
      rightArm.rotation.z = -2.65
      head.rotation.z = 0.12
      break
    case 'reach':
      rightArm.rotation.x = -1.5
      break
    case 'arms':
      leftArm.rotation.z = 1.45
      rightArm.rotation.z = -1.45
      leftArm.position.y = 1.06
      rightArm.position.y = 1.06
      break
    case 'phone':
      leftArm.rotation.x = -1.05
      rightArm.rotation.x = -1.05
      head.rotation.x = 0.32
      break
    case 'lie':
      bodyGroup.rotation.x = -Math.PI / 2
      bodyGroup.position.y = 0.16
      break
    default:
      break
  }
}

/** 滑块调节：在姿势基础上叠加身体/躯干/头的角度。 */
function applyPersonRot(object: THREE.Object3D, rot: PersonRot) {
  const base = object.userData.baseRot as
    | { body: THREE.Euler; torso: THREE.Euler; head: THREE.Euler }
    | undefined
  const parts = object.userData.parts as
    | { body: THREE.Group; torso: THREE.Mesh; head: THREE.Mesh }
    | undefined
  if (!base || !parts) {
    return
  }
  parts.body.rotation.set(
    base.body.x + rot.body.x * DEG,
    base.body.y + rot.body.y * DEG,
    base.body.z + rot.body.z * DEG
  )
  parts.torso.rotation.set(
    base.torso.x + rot.torso.x * DEG,
    base.torso.y + rot.torso.y * DEG,
    base.torso.z + rot.torso.z * DEG
  )
  parts.head.rotation.set(
    base.head.x + rot.head.x * DEG,
    base.head.y + rot.head.y * DEG,
    base.head.z + rot.head.z * DEG
  )
}

function addPerson(gender: 'male' | 'female', position?: [number, number, number], rotationY = 0,
                     pose: PersonPose = 'stand', build: PersonBuild = 'standard') {
  pushHistory()
  // 默认蓝色（LibTV 风格），第二个红、之后交替（可在右侧属性里改）
  const count = objects.filter((item) => item.userData.stage3d?.kind === 'person').length
  const color = count % 2 === 0 ? 0x4b7bec : 0xd94f4a
  const person = createPersonV2(gender, color, pose, undefined, build)
  person.position.set(...(position ?? nextSpawnPosition()))
  person.rotation.y = rotationY
  person.userData.stage3d = {
    kind: 'person',
    gender,
    color: `#${new THREE.Color(color).getHexString()}`,
    pose,
    build
  }
  addObject(person)
  return person
}

function addCrowd() {
  pushHistory()
  for (let row = 0; row < 3; row += 1) {
    for (let col = 0; col < 3; col += 1) {
      const gender = row % 2 === 0 ? 'male' : 'female'
      const person = createPerson(gender, 0x6a7080)
      person.position.set((col - 1) * 0.9, 0, -2.4 + row * 0.9)
      person.userData.stage3d = { kind: 'person', gender, color: '#6a7080' }
      addObject(person)
    }
  }
}

function createShape(kind: 'box' | 'cylinder' | 'sphere', color: number) {
  const geometry = kind === 'box'
    ? new THREE.BoxGeometry(1, 1, 1)
    : kind === 'cylinder'
      ? new THREE.CylinderGeometry(0.5, 0.5, 1, 20)
      : new THREE.SphereGeometry(0.5, 24, 18)
  const mesh = new THREE.Mesh(geometry, material(color))
  mesh.position.y = 0.5
  return mesh
}

function addShape(kind: 'box' | 'cylinder' | 'sphere') {
  pushHistory()
  const mesh = createShape(kind, 0x6f7682)
  mesh.userData.stage3d = { kind, color: '#6f7682' }
  const [x, , z] = nextSpawnPosition()
  mesh.position.set(x, mesh.position.y, z)
  addObject(mesh)
}

/** 场景体块：墙 / 门 / 窗 / 桌 / 床 / 车，用盒子组合，够撑空间轮廓。 */
function createProp(prop: string) {
  const group = new THREE.Group()
  const mat = new THREE.MeshStandardMaterial({ color: 0x6f7682, roughness: 0.9, metalness: 0.05 })
  const box = (w: number, h: number, d: number, x: number, y: number, z: number) => {
    const mesh = new THREE.Mesh(new THREE.BoxGeometry(w, h, d), mat)
    mesh.position.set(x, y, z)
    group.add(mesh)
  }
  switch (prop) {
    case 'wall':
      box(4, 2.6, 0.16, 0, 1.3, 0)
      break
    case 'door':
      box(0.9, 2.1, 0.08, 0, 1.05, 0)
      box(0.08, 2.2, 0.22, -0.5, 1.1, 0)
      box(0.08, 2.2, 0.22, 0.5, 1.1, 0)
      box(1.12, 0.08, 0.22, 0, 2.2, 0)
      break
    case 'window':
      box(1.4, 0.08, 0.14, 0, 1.75, 0)
      box(1.4, 0.08, 0.14, 0, 0.95, 0)
      box(0.08, 0.85, 0.14, -0.66, 1.35, 0)
      box(0.08, 0.85, 0.14, 0.66, 1.35, 0)
      box(0.04, 0.8, 0.1, 0, 1.35, 0)
      break
    case 'desk':
      box(1.4, 0.06, 0.7, 0, 0.74, 0)
      box(0.06, 0.72, 0.06, -0.62, 0.37, -0.28)
      box(0.06, 0.72, 0.06, 0.62, 0.37, -0.28)
      box(0.06, 0.72, 0.06, -0.62, 0.37, 0.28)
      box(0.06, 0.72, 0.06, 0.62, 0.37, 0.28)
      break
    case 'bed':
      box(2, 0.4, 1.5, 0, 0.4, 0)
      box(2.1, 0.12, 0.5, 0, 0.62, -0.55)
      break
    case 'car':
      box(4, 1, 1.8, 0, 0.6, 0)
      box(2.2, 0.7, 1.6, 0, 1.45, 0)
      break
    case 'chair':
      box(0.5, 0.06, 0.5, 0, 0.45, 0)
      box(0.5, 0.5, 0.05, 0, 0.7, -0.22)
      box(0.05, 0.45, 0.05, -0.2, 0.22, -0.2)
      box(0.05, 0.45, 0.05, 0.2, 0.22, -0.2)
      box(0.05, 0.45, 0.05, -0.2, 0.22, 0.2)
      box(0.05, 0.45, 0.05, 0.2, 0.22, 0.2)
      break
    case 'sofa':
      box(2.2, 0.35, 0.9, 0, 0.22, 0)
      box(2.2, 0.55, 0.22, 0, 0.6, -0.34)
      box(0.2, 0.5, 0.9, -1, 0.35, 0)
      box(0.2, 0.5, 0.9, 1, 0.35, 0)
      break
    case 'table':
      box(1.1, 0.06, 1.1, 0, 0.72, 0)
      box(0.06, 0.7, 0.06, -0.48, 0.35, -0.48)
      box(0.06, 0.7, 0.06, 0.48, 0.35, -0.48)
      box(0.06, 0.7, 0.06, -0.48, 0.35, 0.48)
      box(0.06, 0.7, 0.06, 0.48, 0.35, 0.48)
      break
    case 'streetlamp':
      box(0.08, 4, 0.08, 0, 2, 0)
      box(0.9, 0.08, 0.08, 0.45, 3.95, 0)
      box(0.3, 0.12, 0.24, 0.85, 3.88, 0)
      break
    case 'trash':
      box(0.4, 0.7, 0.4, 0, 0.35, 0)
      break
    case 'tree':
      box(0.16, 1.6, 0.16, 0, 0.8, 0)
      box(1.1, 1.2, 1.1, 0, 2.1, 0)
      break
    case 'bush':
      box(0.9, 0.6, 0.9, 0, 0.3, 0)
      break
    case 'rock':
      box(0.8, 0.5, 0.7, 0, 0.25, 0)
      break
    case 'column':
      box(0.4, 3, 0.4, 0, 1.5, 0)
      break
    case 'stairs':
      for (let i = 0; i < 5; i += 1) {
        box(1.2, 0.16, 0.3, 0, 0.08 + i * 0.16, i * 0.3)
      }
      break
    case 'bench':
      box(1.6, 0.08, 0.45, 0, 0.45, 0)
      box(0.08, 0.45, 0.45, -0.7, 0.22, 0)
      box(0.08, 0.45, 0.45, 0.7, 0.22, 0)
      break
    case 'bicycle':
      box(0.06, 0.9, 0.06, -0.4, 0.55, 0)
      box(0.06, 0.9, 0.06, 0.4, 0.55, 0)
      box(1.0, 0.06, 0.06, 0, 0.75, 0)
      break
    default:
      box(1, 1, 1, 0, 0.5, 0)
  }
  return group
}

function addProp(prop: string, position?: [number, number, number], rotationY = 0) {
  pushHistory()
  const group = createProp(prop)
  group.position.set(...(position ?? nextSpawnPosition()))
  group.rotation.y = rotationY
  group.userData.stage3d = { kind: 'prop', prop, color: '#6f7682' }
  addObject(group)
  return group
}

/** 上传 glb/gltf：先入库（存 URL），再加载进场景；场景里只保存 URL。 */
const modelLoader = new GLTFLoader()

async function onModelPicked(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) {
    return
  }
  modelUploading.value = true
  try {
    const asset = await assetApi.upload(file, props.projectId)
    await addModel(asset.url, file.name)
    bumpObjects()
    ElMessage.success('模型已加入场景')
  } catch (e) {
    ElMessage.error(`模型加载失败：${(e as Error).message}`)
  } finally {
    modelUploading.value = false
  }
}

async function addModel(url: string, name: string, restore?: { position: [number, number, number]; rotation: [number, number, number]; scale: [number, number, number]; hidden?: boolean }) {
  if (!scene) {
    return
  }
  let model: THREE.Object3D
  if (/\.fbx(\?|$)/i.test(url)) {
    model = await new FBXLoader().loadAsync(url)
  } else {
    model = (await modelLoader.loadAsync(url)).scene
  }
  // 按包围盒缩放到 1.8m 高，放到地面
  const box = new THREE.Box3().setFromObject(model)
  const size = new THREE.Vector3()
  box.getSize(size)
  const scale = size.y > 0 ? 1.8 / size.y : 1
  model.scale.setScalar(scale)
  const box2 = new THREE.Box3().setFromObject(model)
  model.position.y -= box2.min.y
  if (restore) {
    model.position.set(...restore.position)
    model.rotation.set(...restore.rotation)
    model.scale.set(...restore.scale)
  }
  model.userData.stage3d = { kind: 'model', url, name, color: '#8b8f98', hidden: restore?.hidden ?? false }
  if (restore?.hidden) {
    model.visible = false
  }
  addObject(model)
}

function addObject(object: THREE.Object3D) {
  if (!scene) {
    return
  }
  if (!object.userData.stage3d?.name) {
    object.userData.stage3d = {
      ...(object.userData.stage3d ?? {}),
      name: nextObjectName(object.userData.stage3d?.kind ?? 'box')
    }
  }
  objects.push(object)
  scene.add(object)
  // 头顶名称浮标（取消选中后也能看到角色名字）
  const label = makeLabelSprite(String(object.userData.stage3d?.name ?? ''), '#ffffff', null)
  label.scale.set(1.2, 0.3, 1)
  label.userData.isNameLabel = true
  scene.add(label)
  object.userData.nameLabel = label
  bumpObjects()
  select(object)
}

/** 对象清单里的显示名：按类型编号。 */
function nextObjectName(kind: string) {
  const label = kind === 'person' ? '人物' : kind === 'prop' ? '道具' : kind === 'model' ? '模型' : '体块'
  let index = 1
  const used = new Set(objects.map((item) => String(item.userData.stage3d?.name ?? '')))
  while (used.has(`${label} ${index}`)) {
    index += 1
  }
  return `${label} ${index}`
}

function removeSelected() {
  pushHistory()
  if (selectedShot.value) {
    return
  }
  const object = selected.value
  if (!object || !scene) {
    return
  }
  select(null)
  scene.remove(object)
  const index = objects.indexOf(object)
  if (index >= 0) {
    objects.splice(index, 1)
  }
  object.traverse((child) => {
    const mesh = child as THREE.Mesh
    mesh.geometry?.dispose?.()
    if (Array.isArray(mesh.material)) {
      mesh.material.forEach((item) => item.dispose())
    } else {
      mesh.material?.dispose?.()
    }
  })
}

function clearObjects() {
  pushHistory()
  select(null)
  for (const object of [...objects]) {
    removeSelectedByObject(object)
  }
}

function removeSelectedByObject(object: THREE.Object3D) {
  scene?.remove(object)
  disposeNameLabel(object)
  const index = objects.indexOf(object)
  if (index >= 0) {
    objects.splice(index, 1)
  }
}

function setColor(event: Event) {
  const value = (event.target as HTMLInputElement).value
  selectedColor.value = value
  const object = selected.value
  if (!object) {
    return
  }
  const color = new THREE.Color(value)
  object.traverse((child) => {
    const mesh = child as THREE.Mesh
    if (mesh.material instanceof THREE.MeshStandardMaterial) {
      mesh.material.color.copy(color)
    }
  })
}

function applyCameraRig() {
  if (!shotCamera) {
    return
  }
  shotCamera.fov = cameraFov.value
  shotCamera.position.copy(cameraRig.position)
  shotCamera.lookAt(cameraRig.target)
  // 荷兰角等倾斜：lookAt 之后再绕视线方向转一点
  shotCamera.rotateZ(cameraRoll.value)
  shotCamera.updateProjectionMatrix()
  // 视锥辅助线已移除（不再显示青/黄色三角形与矩形线框）
}

/** 场景模板：一键铺好体块、人物和机位，省掉从空白摆起。 */
const SCENE_TEMPLATES: Array<{ id: string; label: string }> = [
  { id: 'office', label: '办公室' },
  { id: 'living', label: '客厅' },
  { id: 'bedroom', label: '卧室' },
  { id: 'street', label: '街道' },
  { id: 'factory', label: '厂区门口' },
  { id: 'court', label: '法庭' }
]

function applyTemplate(id: string) {
  pushHistory()
  clearObjects()
  const place = (): void => undefined
  switch (id) {
    case 'office':
      addProp('wall', [0, 0, -3])
      addProp('window', [-1.6, 0, -2.9])
      addProp('window', [1.6, 0, -2.9])
      addProp('desk', [0, 0, -0.6])
      addPerson('male', [-0.6, 0, 1.2], Math.PI)
      addPerson('female', [0.6, 0, 1.2], Math.PI)
      break
    case 'living':
      addProp('wall', [0, 0, -3])
      addProp('window', [0, 0, -2.9])
      addProp('desk', [0, 0, -0.8])
      addPerson('female', [-0.8, 0, 1.1], Math.PI)
      addPerson('male', [0.8, 0, 1.1], Math.PI)
      break
    case 'bedroom':
      addProp('wall', [0, 0, -3])
      addProp('bed', [-0.8, 0, -1.6])
      addProp('window', [1.6, 0, -2.9])
      addPerson('female', [0.8, 0, 1.2], Math.PI)
      break
    case 'street':
      addProp('wall', [-3, 0, 0], Math.PI / 2)
      addProp('wall', [3, 0, 0], -Math.PI / 2)
      addProp('car', [0, 0, -2])
      addPerson('male', [-1.2, 0, 1], Math.PI)
      addPerson('female', [1.2, 0, 1], Math.PI)
      break
    case 'factory':
      addProp('wall', [0, 0, -3])
      addProp('door', [0, 0, -2.9])
      addProp('wall', [-2.2, 0, -0.5], Math.PI / 2)
      addPerson('male', [-1, 0, 1.2], Math.PI)
      addPerson('female', [0.8, 0, 1.2], Math.PI)
      break
    case 'court':
      addProp('wall', [0, 0, -3])
      addProp('desk', [0, 0, -1.4])
      addPerson('male', [-0.9, 0, 0.2], Math.PI)
      addPerson('female', [0.9, 0, 0.2], Math.PI)
      addPerson('male', [0, 0, 1.8], 0)
      break
    default:
      place()
  }
  cameraRig.position.set(0, 1.7, 4.8)
  cameraRig.target.set(0, 1.2, 0)
  cameraFov.value = 40
  applyCameraRig()
  viewFromCamera()
  bumpObjects()
  ElMessage.success('已套用场景模板')
}

/** 一句话搭场景：按关键词选模板 + 人数 + 景别，作为 3D-BOX 的本地简化版。 */
const scenePrompt = ref('')

function removeObjectByRef(object: THREE.Object3D) {
  const index = objects.indexOf(object)
  if (index >= 0) {
    removeAt(index)
  }
}

function adjustPeople(count: number) {
  const people = objects.filter((item) => item.userData.stage3d?.kind === 'person')
  while (people.length > count) {
    const extra = people.pop()
    if (extra) {
      removeObjectByRef(extra)
    }
  }
  while (people.length < count) {
    const index = people.length
    const positions = count === 1 ? [0] : count === 2 ? [-0.7, 0.7] : [-1.1, 0, 1.1]
    addPerson(index % 2 === 0 ? 'male' : 'female', [positions[index] ?? 0, 0, 1.2], Math.PI)
    people.push(objects[objects.length - 1])
  }
}

function buildFromPrompt() {
  const text = scenePrompt.value.trim()
  if (!text) {
    ElMessage.warning('先写一句场景描述')
    return
  }
  let scene = 'office'
  if (/客厅|沙发|家里|家中/.test(text)) scene = 'living'
  else if (/卧室|床|睡/.test(text)) scene = 'bedroom'
  else if (/街|路|马路|巷/.test(text)) scene = 'street'
  else if (/厂区|工厂|厂房|大门/.test(text)) scene = 'factory'
  else if (/法庭|法院|庭审/.test(text)) scene = 'court'
  const count = /三个人|三人|3 人/.test(text) ? 3 : /一个人|一人|独自/.test(text) ? 1 : 2
  const close = /特写/.test(text)
  const near = !close && /近景/.test(text)
  const wide = !close && !near && /全景|远景/.test(text)
  const distance = close ? 1.6 : near ? 2.4 : wide ? 6.5 : 4.8
  applyTemplate(scene)
  adjustPeople(count)
  cameraRig.position.set(0, 1.6, distance)
  cameraRig.target.set(0, 1.2, 0)
  cameraFov.value = close ? 30 : near ? 34 : wide ? 46 : 40
  applyCameraRig()
  viewFromCamera()
  ElMessage.success(`已按描述搭好场景（${count} 人 · ${close ? '特写' : near ? '近景' : wide ? '全景' : '中景'}）`)
}

/** AI 搭场景：让文本模型按固定 JSON 结构输出场景、体块、人物与机位。 */
const aiLoading = ref(false)
const AI_SYSTEM = `你是 3D 场景导演助手。根据用户描述输出严格的 JSON（不要 markdown 代码块、不要解释、不要多余文字）。
JSON 结构：
{"scene":"office|living|bedroom|street|factory|court","props":[{"prop":"wall|door|window|desk|bed|car","x":0,"z":0,"rotY":0}],"actors":[{"gender":"male|female","x":0,"z":0,"facing":3.14}],"camera":{"x":0,"y":1.6,"z":4.8,"targetX":0,"targetY":1.2,"targetZ":0,"fov":40}}
规则：坐标单位米，x/z 在 -4..4；人物站在地面；facing 用弧度，面向镜头约 3.14；机位看向 target；props 可以为空（空时按 scene 用内置模板）。`

function parseJsonObject(text: string): Record<string, unknown> | null {
  const clean = text.replace(/```json/gi, '').replace(/```/g, '').trim()
  const start = clean.indexOf('{')
  const end = clean.lastIndexOf('}')
  if (start < 0 || end <= start) {
    return null
  }
  try {
    const parsed = JSON.parse(clean.slice(start, end + 1))
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, unknown>) : null
  } catch {
    return null
  }
}

function num(value: unknown, fallback = 0) {
  const parsed = Number(value)
  return Number.isFinite(parsed) ? parsed : fallback
}

function applyAIStage(data: Record<string, unknown>) {
  clearObjects()
  const props = Array.isArray(data.props) ? data.props : []
  if (props.length) {
    for (const raw of props) {
      const item = (raw ?? {}) as Record<string, unknown>
      addProp(String(item.prop ?? 'wall'), [num(item.x), 0, num(item.z)], num(item.rotY))
    }
  } else {
    applyTemplate(String(data.scene ?? 'office'))
  }
  const actors = Array.isArray(data.actors) ? data.actors : []
  for (const raw of actors) {
    const item = (raw ?? {}) as Record<string, unknown>
    addPerson(item.gender === 'female' ? 'female' : 'male', [num(item.x), 0, num(item.z)], num(item.facing, Math.PI))
  }
  const camera = (data.camera ?? {}) as Record<string, unknown>
  cameraRig.position.set(num(camera.x, 0), num(camera.y, 1.6), num(camera.z, 4.8))
  cameraRig.target.set(num(camera.targetX, 0), num(camera.targetY, 1.2), num(camera.targetZ, 0))
  cameraFov.value = Math.max(20, Math.min(80, num(camera.fov, 40)))
  applyCameraRig()
  viewFromCamera()
  bumpObjects()
}

async function aiBuild() {
  const text = scenePrompt.value.trim()
  if (!text) {
    ElMessage.warning('先写一句场景描述')
    return
  }
  if (aiLoading.value) {
    return
  }
  aiLoading.value = true
  try {
    const result = await agentApi.complete({ system: AI_SYSTEM, message: text })
    const data = parseJsonObject(result.reply)
    if (!data) {
      ElMessage.warning('模型没有返回可用的 JSON，已改用规则搭建')
      buildFromPrompt()
      return
    }
    applyAIStage(data)
    ElMessage.success('AI 已搭好场景，可继续手动微调')
  } catch (e) {
    ElMessage.error(`AI 搭建失败：${(e as Error).message}`)
  } finally {
    aiLoading.value = false
  }
}

/** 按分镜文字摆机位：解析景别（距离/FOV）、角度（高度）、左右方位。 */
function serializeObject(object: THREE.Object3D): Stage3DData['objects'][number] {
  const meta = (object.userData.stage3d ?? {}) as {
    kind?: Stage3DData['objects'][number]['kind']
    gender?: 'male' | 'female'
    prop?: string
    url?: string
    name?: string
    pose?: string
    build?: string
    rot?: Stage3DData['objects'][number]['rot']
    hidden?: boolean
    color?: string
  }
  const item: Stage3DData['objects'][number] = {
    kind: meta.kind ?? 'box',
    gender: meta.gender,
    prop: meta.prop,
    url: meta.url,
    name: meta.name,
    pose: meta.pose,
    build: meta.build,
    rot: meta.rot,
    hidden: meta.hidden ?? !object.visible,
    color: meta.color ?? '#8b8f98',
    position: [object.position.x, object.position.y, object.position.z] as [number, number, number],
    rotation: [object.rotation.x, object.rotation.y, object.rotation.z] as [number, number, number],
    scale: [object.scale.x, object.scale.y, object.scale.z] as [number, number, number]
  }
  if (meta.kind === 'group') {
    item.children = object.children.map((child) => serializeObject(child))
  }
  return item
}

function serializeStage(): Stage3DData {
  return {
    objects: objects.map((object) => serializeObject(object)),
    shots: shots.value.map((shot) => ({ ...shot })),
    // 走位状态池由分镜模型产出、导演台只负责按它出图：保存时原样带回，不能被编辑动作抹掉
    ...(props.initial?.states?.length ? { states: JSON.parse(JSON.stringify(props.initial.states)) } : {}),
    camera: {
      position: [cameraRig.position.x, cameraRig.position.y, cameraRig.position.z] as [number, number, number],
      target: [cameraRig.target.x, cameraRig.target.y, cameraRig.target.z] as [number, number, number],
      fov: cameraFov.value
    }
  }
}

/** 从节点保存的场景恢复：人物/几何形体/场景体块/上传模型、机位库、当前机位。 */
/** 按保存数据建对象（不含 model，model 走异步加载）。 */
/** 人物默认色：模型常写 #6a7080 这种灰，和场景底色糊在一起；按名字分一组可区分色。 */
const PERSON_PALETTE = ['#a78bfa', '#60a5fa', '#34d399', '#fbbf24', '#f472b6', '#22d3ee']

function personColor(name = ''): string {
  let hash = 0
  for (const ch of name) {
    hash = (hash * 31 + ch.charCodeAt(0)) % 9973
  }
  return PERSON_PALETTE[hash % PERSON_PALETTE.length]
}

function buildObject(item: Stage3DData['objects'][number]): THREE.Object3D | null {
  // 人物不采用模型给的灰：一律按角色名分配可区分色
  const color = item.kind === 'person' ? personColor(item.name ?? '') : item.color || '#8b8f98'
  const hex = new THREE.Color(color).getHex()
  let object: THREE.Object3D | null = null
  if (item.kind === 'person') {
    object = createPersonV2(item.gender ?? 'male', hex, (item.pose ?? 'stand') as PersonPose,
      item.rot ? (JSON.parse(JSON.stringify(item.rot)) as PersonRot) : undefined,
      (item.build ?? 'standard') as PersonBuild)
  } else if (item.kind === 'box' || item.kind === 'cylinder' || item.kind === 'sphere') {
    object = createShape(item.kind, hex)
  } else if (item.kind === 'prop' && item.prop) {
    object = createProp(item.prop)
  } else if (item.kind === 'group') {
    object = new THREE.Group()
    for (const child of item.children ?? []) {
      const childObject = buildObject(child)
      if (childObject) {
        object.add(childObject)
      }
    }
  }
  if (!object) {
    return null
  }
  object.position.set(...item.position)
  object.rotation.set(...item.rotation)
  // 人模自带固定体型：模型给的 scale 是体块尺寸思维，套上去会把角色压成纸片
  if (item.kind !== 'person') {
    object.scale.set(...item.scale)
  }
  object.userData.stage3d = {
    kind: item.kind,
    gender: item.gender,
    prop: item.prop,
    url: item.url,
    name: item.name,
    pose: item.pose,
    build: item.build,
    rot: item.rot,
    hidden: item.hidden,
    color: item.color
  }
  // 从节点恢复的角色也要有头顶名字浮标（原来只有手动新建的才有）
  if (item.kind === 'person') {
    const label = makeLabelSprite(String(item.name ?? '角色'), '#ffffff', null)
    label.scale.set(1.2, 0.3, 1)
    label.userData.isNameLabel = true
    scene?.add(label)
    object.userData.nameLabel = label
  }
  return object
}

async function restoreStage(data: Stage3DData) {
  if (!scene) {
    return
  }
  // 旧场景恢复时先等骨骼模板加载完，否则人物会回退成几何素模
  await ensurePersonTemplate()
  clearObjects()
  for (const item of data.objects ?? []) {
    if (item.kind === 'model' && item.url) {
      // 模型是异步加载的：加载完自己进场景，位置/缩放按保存值还原
      addModel(item.url, item.name ?? '模型', {
        position: item.position,
        rotation: item.rotation,
        scale: item.scale,
        hidden: item.hidden
      }).then(() => bumpObjects()).catch(() => undefined)
      continue
    }
    const object = buildObject(item)
    if (!object) {
      continue
    }
    // 导演台只显示角色站位：场景体块恢复时默认隐藏，数据保留，列表点「显」可恢复
    if (item.kind !== 'person') {
      object.visible = false
    }
    objects.push(object)
    scene.add(object)
  }
  shots.value = (data.shots ?? []).map((shot) => ({ ...shot }))
  if (data.camera) {
    cameraRig.position.set(...data.camera.position)
    cameraRig.target.set(...data.camera.target)
    cameraFov.value = data.camera.fov
    applyCameraRig()
  }
  select(null)
  // 列表来自 objectRows：恢复后必须刷新，否则左侧「角色 / 物体」是空的
  bumpObjects()
}

/* ---------- 撤销 / 复制粘贴 / 锁定 / 网格吸附 ---------- */
/** 撤销栈：存整场快照（角色带姿势、机位都在里面）。场景不大，比逐操作反向补丁稳。 */
const history = ref<Stage3DData[]>([])
const HISTORY_MAX = 30
/** 撤销/恢复期间不再记快照，否则撤销本身会被记成一步。 */
let restoring = false

function pushHistory() {
  if (restoring || !scene) {
    return
  }
  try {
    history.value.push(JSON.parse(JSON.stringify(serializeStage())) as Stage3DData)
    if (history.value.length > HISTORY_MAX) {
      history.value.shift()
    }
  } catch {
    // 序列化失败不阻塞操作
  }
}

async function undo() {
  if (!history.value.length) {
    ElMessage.info('没有可撤销的操作')
    return
  }
  const prev = history.value.pop()
  if (!prev) {
    return
  }
  restoring = true
  try {
    await restoreStage(prev)
  } finally {
    restoring = false
  }
}

/** 剪贴板：只存序列化结果，粘贴时重建（骨骼/几何不能直接 clone）。 */
const clipboard = ref<Stage3DData['objects'][number] | null>(null)

function copySelected() {
  if (!selected.value) {
    ElMessage.info('先选中一个对象')
    return
  }
  clipboard.value = JSON.parse(JSON.stringify(serializeObject(selected.value))) as Stage3DData['objects'][number]
  ElMessage.success('已复制')
}

function pasteClipboard() {
  const item = clipboard.value
  if (!item || !scene) {
    ElMessage.info('剪贴板是空的')
    return
  }
  pushHistory()
  const cloned = JSON.parse(JSON.stringify(item)) as Stage3DData['objects'][number]
  // 错开一点，避免和原件完全重合看不出来
  cloned.position = [cloned.position[0] + 0.6, cloned.position[1], cloned.position[2] + 0.6]
  cloned.name = `${cloned.name ?? '对象'} 副本`
  if (cloned.kind === 'model' && cloned.url) {
    void addModel(cloned.url, cloned.name ?? '模型', {
      position: cloned.position,
      rotation: cloned.rotation,
      scale: cloned.scale
    })
    return
  }
  const object = buildObject(cloned)
  if (!object) {
    return
  }
  objects.push(object)
  scene.add(object)
  select(object)
  bumpObjects()
  ElMessage.success('已粘贴')
}

/** 锁定：锁定后点不中、拖不动，防止误碰（摆好机位/站位后用）。 */
function toggleLock() {
  const object = selected.value
  if (!object) {
    return
  }
  const locked = !object.userData.stage3d?.locked
  if (locked && transform) {
    transform.detach()
  }
  object.userData.stage3d = { ...(object.userData.stage3d ?? {}), locked }
  ElMessage.success(locked ? '已锁定' : '已解锁')
}

/** 网格吸附：拖动后把水平位置对齐到 0.25 米，摆位不再歪。 */
const snapToGrid = ref(false)
/** 机位视角的构图三分线开关 */
const showGuides = ref(true)

function applySnap(object: THREE.Object3D) {
  if (!snapToGrid.value) {
    return
  }
  const step = 0.25
  object.position.x = Math.round(object.position.x / step) * step
  object.position.z = Math.round(object.position.z / step) * step
}

function saveStage() {
  emit('save', serializeStage())
}

function saveAndClose() {
  saveStage()
  emit('close')
}

function applyStoryboard() {
  const text = `${props.storyboard?.shotSize ?? ''} ${props.storyboard?.camera ?? ''} ${props.storyboard?.description ?? ''}`
  if (!text.trim()) {
    ElMessage.warning('没有可解析的分镜：先选中一个分镜节点')
    return
  }
  const close = /大特写|特写/.test(text)
  const near = !close && /近景/.test(text)
  const wide = !close && !near && /全景|远景|大全景/.test(text)
  const distance = close ? 1.2 : near ? 2.2 : wide ? 6.5 : 3.6
  const high = /俯拍|俯视|高处/.test(text)
  const low = !high && /仰拍|仰视|低处/.test(text)
  const height = high ? 2.8 : low ? 0.7 : 1.5
  const left = /偏左|左侧|机位在.*左/.test(text)
  const right = !left && /偏右|右侧|机位在.*右/.test(text)
  const x = left ? -distance * 0.5 : right ? distance * 0.5 : 0
  const behind = /后方|背后|机位在.*后/.test(text)
  const z = behind ? -distance : distance
  cameraRig.position.set(x, height, z)
  cameraRig.target.set(0, 1, 0)
  cameraFov.value = close ? 30 : near ? 34 : wide ? 46 : 40
  applyCameraRig()
  viewFromCamera()
  const label = close ? '特写' : near ? '近景' : wide ? '全景/远景' : '中景'
  const angle = high ? '俯拍' : low ? '仰拍' : '平视'
  ElMessage.success(`已按分镜摆机位：${label} · ${angle}${left ? ' · 偏左' : right ? ' · 偏右' : ''}`)
}

function useOrbitAsCamera() {
  if (!orbitCamera || !orbit) {
    return
  }
  cameraRig.position.copy(orbitCamera.position)
  cameraRig.target.copy(orbit.target)
  applyCameraRig()
  ElMessage.success('已把当前视角设为机位')
}

function viewFromCamera() {
  if (!orbitCamera || !orbit) {
    return
  }
  orbitCamera.position.copy(cameraRig.position)
  orbit.target.copy(cameraRig.target)
  orbit.update()
  // 机位视角下滚轮改 FOV，而不是拉远相机
  if (orbit) {
    orbit.enableZoom = false
  }
  // 机位视角是"拍摄画面"：锁定相机（不能旋转/平移/缩放）
  if (orbit) {
    orbit.enabled = false
  }
  // 机位视角只锁相机；选中高亮环和变换手柄保留，便于在机位视角里调整对象
  const cameraGizmo = transform as unknown as { visible: boolean } | null
  if (cameraGizmo) {
    cameraGizmo.visible = true
  }
  if (selectionRing) {
    selectionRing.visible = !!selected.value
  }
}

/** 导演视角：从高处俯视整个场景，看人物/体块的整体布局与走位。 */
function viewDirector() {
  if (!orbitCamera || !orbit) {
    return
  }
  if (orbit) {
    orbit.enableZoom = true
  }
  if (orbit) {
    orbit.enabled = true
  }
  const directorGizmo = transform as unknown as { visible: boolean } | null
  if (directorGizmo) {
    directorGizmo.visible = true
  }
  if (selectionRing) {
    selectionRing.visible = !!selected.value
  }
  // 稍微偏一点，避免正俯视时方向感丢失（纯正俯视看不出人物朝向）
  orbitCamera.position.set(0, 10.5, 6.5)
  orbit.target.set(0, 0.8, 0)
  orbit.update()
}

function fmtVec(vector: { x: number; y: number; z: number }, degrees = false) {
  const factor = degrees ? 180 / Math.PI : 1
  const digits = degrees ? 0 : 2
  return `${(vector.x * factor).toFixed(digits)}, ${(vector.y * factor).toFixed(digits)}, ${(vector.z * factor).toFixed(digits)}`
}

function lerp(a: number, b: number, t: number) {
  return a + (b - a) * t
}

/**
 * 机位关键帧预演：按机位库顺序在两个机位之间插值（位置/注视点/FOV），
 * 用 canvas.captureStream + MediaRecorder 录成 WebM，发回画布作为视频节点。
 */
async function recordPreview() {
  if (shots.value.length < 2) {
    ElMessage.warning('至少保存两个机位')
    return
  }
  if (!renderer || !scene || !shotCamera || !host.value || recording.value) {
    return
  }
  const canvasEl = renderer.domElement
  if (typeof MediaRecorder === 'undefined' || typeof canvasEl.captureStream !== 'function') {
    ElMessage.warning('当前环境不支持录制视频')
    return
  }
  recording.value = true
  const mime = MediaRecorder.isTypeSupported('video/webm;codecs=vp9')
    ? 'video/webm;codecs=vp9'
    : MediaRecorder.isTypeSupported('video/webm;codecs=vp8')
      ? 'video/webm;codecs=vp8'
      : 'video/webm'
  const stream = canvasEl.captureStream(30)
  const recorder = new MediaRecorder(stream, { mimeType: mime })
  const chunks: Blob[] = []
  recorder.ondataavailable = (event) => {
    if (event.data.size > 0) {
      chunks.push(event.data)
    }
  }
  const finished = new Promise<Blob>((resolve) => {
    recorder.onstop = () => resolve(new Blob(chunks, { type: mime }))
  })

  const gizmo = transform as unknown as { visible: boolean } | null
  const prevGizmo = gizmo?.visible ?? false
  const prevHelper = cameraHelper?.visible ?? false
  if (gizmo) gizmo.visible = false
  if (cameraHelper) cameraHelper.visible = false

  const segmentMillis = 1600
  const total = (shots.value.length - 1) * segmentMillis
  recorder.start()
  const start = performance.now()
  const frame = (now: number) => {
    const t = Math.min(1, (now - start) / total)
    const segments = shots.value.length - 1
    const index = Math.min(segments - 1, Math.floor(t * segments))
    const local = Math.min(1, t * segments - index)
    // 缓入缓出，镜头过渡不生硬
    const eased = local < 0.5 ? 2 * local * local : 1 - Math.pow(-2 * local + 2, 2) / 2
    const a = shots.value[index]
    const b = shots.value[index + 1]
    cameraRig.position.set(
      lerp(a.position[0], b.position[0], eased),
      lerp(a.position[1], b.position[1], eased),
      lerp(a.position[2], b.position[2], eased)
    )
    cameraRig.target.set(
      lerp(a.target[0], b.target[0], eased),
      lerp(a.target[1], b.target[1], eased),
      lerp(a.target[2], b.target[2], eased)
    )
    cameraFov.value = Math.round(lerp(a.fov, b.fov, eased))
    applyCameraRig()
    renderer!.render(scene!, shotCamera!)
    if (t < 1) {
      requestAnimationFrame(frame)
    } else {
      recorder.stop()
    }
  }
  requestAnimationFrame(frame)

  const blob = await finished
  stream.getTracks().forEach((track) => track.stop())
  if (gizmo) gizmo.visible = prevGizmo
  if (cameraHelper) cameraHelper.visible = prevHelper
  recording.value = false
  const stamp = new Date().toISOString().slice(0, 19).replace(/[:T]/g, '-')
  emit('capture-video', { blob, name: `3D 预演 ${stamp}.webm` })
}

/** 把相机摆到脚本机位并应用（白膜录制用）。 */
function placeCamera(cam: RenderCamera) {
  cameraRig.position.set(cam.position[0], cam.position[1], cam.position[2])
  cameraRig.target.set(cam.target[0], cam.target[1], cam.target[2])
  cameraFov.value = Math.round(cam.fov)
  applyCameraRig()
}

/** 缓入缓出：镜头过渡不生硬。 */
function easeInOut(t: number) {
  return t < 0.5 ? 2 * t * t : 1 - Math.pow(-2 * t + 2, 2) / 2
}

function recorderMime() {
  return MediaRecorder.isTypeSupported('video/webm;codecs=vp9')
    ? 'video/webm;codecs=vp9'
    : MediaRecorder.isTypeSupported('video/webm;codecs=vp8')
      ? 'video/webm;codecs=vp8'
      : 'video/webm'
}

/**
 * 白膜：按分镜脚本逐镜录制（from → to 插值，holdMs 为该镜时长），并给每镜截一张首帧。
 *
 * <p>两处刻意的设计：
 * <ul>
 *   <li>录制驱动用 setInterval 而不是 requestAnimationFrame——页面切后台时 rAF 会被节流，
 *       录出来的时间轴会断；</li>
 *   <li>首帧在录制前逐镜摆机位截图，不带 gizmo / 机位辅助线，入库后直接当视频节点的首帧参考。</li>
 * </ul>
 */
async function recordScript(script = props.script) {
  const list = script?.shots ?? []
  // tracks 为空（没有人物轨迹）不允许录：只会得到一段人不动、只有机位移动的视频
  if (list.length && !list.some((item) => (item.people?.length ?? 0) > 0)) {
    ElMessage.warning('白膜缺少人物轨迹（tracks 为空）：先点「白膜脚本」生成 tracks，再录白膜')
    return
  }
  if (!list.length) {
    ElMessage.warning('没有白膜脚本：先让分镜模型产出 render 字段，或手动摆机位后点「录制」')
    return
  }
  if (!renderer || !scene || !shotCamera || !host.value || recording.value) {
    return
  }
  const canvasEl = renderer.domElement
  if (typeof MediaRecorder === 'undefined' || typeof canvasEl.captureStream !== 'function') {
    ElMessage.warning('当前环境不支持录制视频')
    return
  }
  recording.value = true
  const gizmo = transform as unknown as { visible: boolean } | null
  const prevGizmo = gizmo?.visible ?? false
  const prevHelper = cameraHelper?.visible ?? false
  const stream = canvasEl.captureStream(script?.fps || 30)
  const recorder = new MediaRecorder(stream, { mimeType: recorderMime() })
  const chunks: Blob[] = []
  recorder.ondataavailable = (event) => {
    if (event.data.size > 0) {
      chunks.push(event.data)
    }
  }
  const finished = new Promise<Blob>((resolve) => {
    recorder.onstop = () => resolve(new Blob(chunks, { type: recorder.mimeType }))
  })
  try {
    // 1. 每镜首帧：先按该镜的走位状态摆人、摆机位，再截图（画面里不带手柄与辅助线）
    for (const item of list) {
      applyShotState(item.stateId)
      for (const person of item.people ?? []) {
        applyTrackPerson(person, 0)
      }
      placeCamera(item.from)
      const blob = renderShotBlob(`镜头${String(item.no).padStart(2, '0')}`, currentRatio())
      if (blob) {
        emit('capture', {
          blob,
          name: `镜头${String(item.no).padStart(2, '0')} 首帧.png`,
          shotNo: item.no,
          shotLabel: item.label,
          purpose: 'white-model'
        })
      }
    }
    // 2. 整场白膜：按脚本时间轴插值录制（定时器驱动，切后台也不断）
    if (gizmo) gizmo.visible = false
    if (cameraHelper) cameraHelper.visible = false
    const durations = list.map((item) => Math.max(200, item.holdMs))
    const total = durations.reduce((sum, item) => sum + item, 0)
    const start = performance.now()
    let currentStateId = ''
    recorder.start()
    await new Promise<void>((resolve) => {
      const timer = setInterval(() => {
        const elapsed = performance.now() - start
        let acc = 0
        let index = durations.length - 1
        let local = 1
        for (let i = 0; i < durations.length; i += 1) {
          if (elapsed < acc + durations[i]) {
            index = i
            local = (elapsed - acc) / durations[i]
            break
          }
          acc += durations[i]
        }
        // 切镜时把人物摆到该镜的走位状态（白膜按镜分段，人物瞬移是预期内的）
        const stateId = list[index].stateId ?? ''
        if (stateId && stateId !== currentStateId) {
          currentStateId = stateId
          applyShotState(stateId)
        }
        const t = easeInOut(Math.min(1, Math.max(0, local)))
        // 白膜轨迹：本镜人物从 fromPosition 走到 toPosition，并按 pose 驱动骨骼
        for (const person of list[index].people ?? []) {
          applyTrackPerson(person, t)
        }
        const from = list[index].from
        const to = list[index].to
        cameraRig.position.set(
          lerp(from.position[0], to.position[0], t),
          lerp(from.position[1], to.position[1], t),
          lerp(from.position[2], to.position[2], t)
        )
        cameraRig.target.set(
          lerp(from.target[0], to.target[0], t),
          lerp(from.target[1], to.target[1], t),
          lerp(from.target[2], to.target[2], t)
        )
        cameraFov.value = Math.round(lerp(from.fov, to.fov, t))
        applyCameraRig()
        renderer!.render(scene!, shotCamera!)
        if (elapsed >= total) {
          clearInterval(timer)
          recorder.stop()
          resolve()
        }
      }, 16)
    })
    const blob = await finished
    const stamp = new Date().toISOString().slice(0, 19).replace(/[:T]/g, '-')
    emit('capture-video', { blob, name: `白膜 ${stamp}.webm`, purpose: 'white-model' })
    ElMessage.success(`白膜录完：${list.length} 镜 / ${(total / 1000).toFixed(1)} 秒`)
  } catch (e) {
    ElMessage.error(`白膜录制失败：${(e as Error)?.message || '未知错误'}`)
  } finally {
    stream.getTracks().forEach((track) => track.stop())
    if (gizmo) gizmo.visible = prevGizmo
    if (cameraHelper) cameraHelper.visible = prevHelper
    recording.value = false
  }
}

/** 工作流打开时自动开跑：先出站位图（导演台派生），再录白膜。等场景恢复与首帧渲染完成，避免录到空场景。 */
async function maybeAutoFlow() {
  if (!props.autoStates && !props.autoRecord) {
    return
  }
  await new Promise((resolve) => setTimeout(resolve, 800))
  if (props.autoStates) {
    captureStates()
  }
  if (props.autoRecord && props.script?.shots?.length) {
    // 不再 resetToBase：会把用户调好的位置冲掉；白膜按 tracks 自己摆位
    await recordScript()
  }
}

/** 用机位相机渲染一帧，返回 PNG Blob。 */
function renderShotBlob(label: string, ratio = 0): Blob | null {
  if (!renderer || !scene || !shotCamera || !host.value) {
    return null
  }
  const gizmo = transform as unknown as { visible: boolean } | null
  const helper = cameraHelper
  const visible = { gizmo: gizmo?.visible ?? false, helper: helper?.visible ?? false }
  if (gizmo) gizmo.visible = false
  if (helper) helper.visible = false

  const before = new THREE.Vector2()
  renderer.getSize(before)
  // 按所选画幅临时改渲染尺寸：9:16 输出 1080x1920，16:9 输出 1920x1080
  let width = before.x
  let height = before.y
  if (ratio > 0) {
    width = 1080
    height = Math.round(1080 / ratio)
  }
  renderer.setSize(width, height, false)
  shotCamera.aspect = width / height
  shotCamera.updateProjectionMatrix()
  renderer.render(scene, shotCamera)
  const dataUrl = renderer.domElement.toDataURL('image/png')

  renderer.setSize(before.x, before.y, false)
  shotCamera.aspect = before.x / before.y
  shotCamera.updateProjectionMatrix()
  if (gizmo) gizmo.visible = visible.gizmo
  if (helper) helper.visible = visible.helper
  renderer.render(scene, orbitCamera!)

  const base64 = dataUrl.split(',')[1] ?? ''
  const binary = atob(base64)
  const bytes = new Uint8Array(binary.length)
  for (let i = 0; i < binary.length; i += 1) {
    bytes[i] = binary.charCodeAt(i)
  }
  return new Blob([bytes], { type: 'image/png' })
}

function capture() {
  const stamp = new Date().toISOString().slice(0, 19).replace(/[:T]/g, '-')
  const blob = renderShotBlob('capture', currentRatio())
  if (!blob) {
    return
  }
  emit('capture', { blob, name: `3D 导演台 ${stamp}.png` })
}

/**
 * 12 大视角截图：以场景中心为圆心、绕一圈每 30° 渲一张。
 * 找不到角色/道具时退回原点，保证总有东西可拍。
 */
function capture12Views() {
  if (!cameraRig) {
    return
  }
  const center = new THREE.Vector3()
  let count = 0
  for (const object of objects) {
    if (object.userData.stage3d?.kind === 'model' || object.userData.stage3d?.kind === 'person') {
      center.add(object.position)
      count += 1
    }
  }
  if (count === 0 && objects.length) {
    for (const object of objects) {
      center.add(object.position)
      count += 1
    }
  }
  if (count > 0) {
    center.divideScalar(count)
  }
  const radius = 6
  const height = 1.8
  const saved = cameraRig.position.clone()
  const savedTarget = cameraRig.target.clone()
  for (let i = 0; i < 12; i += 1) {
    const angle = (i / 12) * Math.PI * 2
    cameraRig.position.set(
      center.x + Math.cos(angle) * radius,
      height,
      center.z + Math.sin(angle) * radius
    )
    cameraRig.target.set(center.x, 1, center.z)
    applyCameraRig()
    const blob = renderShotBlob(`视角${i + 1}`, currentRatio())
    if (blob) {
      emit('capture', { blob, name: `3D 视角${i + 1}.png` })
    }
  }
  cameraRig.position.copy(saved)
  cameraRig.target.copy(savedTarget)
  applyCameraRig()
  ElMessage.success('已生成 12 个视角')
}

/** 机位库批量截图：每个机位渲一张，父组件逐个插入画布。 */
function captureAll() {
  if (!shots.value.length) {
    ElMessage.warning('先保存几个机位')
    return
  }
  for (const shot of shots.value) {
    applyShot(shot)
    const blob = renderShotBlob(shot.name, currentRatio())
    if (blob) {
      emit('capture', { blob, name: `3D ${shot.name}.png` })
    }
  }
}

/** 把一个人物摆到状态坐标；姿势变了就重建骨骼（保留朝向/缩放/颜色）。 */
function placePerson(object: THREE.Object3D, item: Stage3DStatePerson) {
  const meta = (object.userData.stage3d ?? {}) as Record<string, unknown>
  object.position.set(...item.position)
  object.rotation.set(...item.rotation)
  const pose = String(item.pose ?? meta.pose ?? 'stand')
  if (pose === String(meta.pose ?? 'stand')) {
    return
  }
  const replacement = createPersonV2(
    meta.gender === 'female' ? 'female' : 'male',
    new THREE.Color(String(meta.color ?? '#8b8f98')).getHex(),
    pose as PersonPose,
    meta.rot ? (JSON.parse(JSON.stringify(meta.rot)) as PersonRot) : undefined,
    (meta.build ?? 'standard') as PersonBuild
  )
  replacement.position.copy(object.position)
  replacement.rotation.copy(object.rotation)
  replacement.scale.copy(object.scale)
  replacement.userData.stage3d = { ...meta, pose }
  const index = objects.indexOf(object)
  scene?.remove(object)
  if (index >= 0) {
    objects.splice(index, 1, replacement)
  } else {
    objects.push(replacement)
  }
  scene?.add(replacement)
  // 选中的正是这个人物：把选中与手柄一起换到新对象，别让旧引用悬空
  if (selected.value === object) {
    select(replacement)
  }
}

/** 白膜轨迹：按 t 插值人物位置；有位移且没指定动作时自动 walk，pose 变化时重建人模。 */
function applyTrackPerson(
  person: { name: string; fromPosition: [number, number, number]; toPosition: [number, number, number]; pose?: string },
  t: number
) {
  const object = objects.find(
    (item) =>
      item.userData.stage3d?.kind === 'person' &&
      String(item.userData.stage3d?.name ?? '') === person.name
  )
  if (!object) {
    return
  }
  const a = person.fromPosition
  const b = person.toPosition
  object.position.set(lerp(a[0], b[0], t), lerp(a[1], b[1], t), lerp(a[2], b[2], t))
  const distance = Math.hypot(b[0] - a[0], b[2] - a[2])
  const current = String(object.userData.stage3d?.pose ?? 'stand')
  const wanted =
    person.pose && person.pose !== 'stand' ? person.pose : distance > 0.08 ? 'walk' : 'stand'
  if (wanted !== current) {
    placePerson(object, {
      name: person.name,
      position: [object.position.x, object.position.y, object.position.z],
      rotation: [object.rotation.x, object.rotation.y, object.rotation.z],
      pose: wanted
    })
  }
}

/**
 * 应用一个走位状态：state 点名的人摆到坐标/朝向/姿势，没点名的人回基准位。
 * 基准位来自导演台节点里的 objects（整场开场摆位），保证状态之间不残留。
 */
function applyState(state: Stage3DState) {
  const byName = new Map(state.people.map((item) => [item.name, item]))
  const base = props.initial?.objects ?? []
  for (const object of [...objects]) {
    if (object.userData.stage3d?.kind !== 'person') {
      continue
    }
    const name = String(object.userData.stage3d?.name ?? '')
    const next = byName.get(name)
    if (next) {
      placePerson(object, next)
      continue
    }
    const item = base.find((row) => row.kind === 'person' && String(row.name ?? '') === name)
    if (item) {
      placePerson(object, { name, position: item.position, rotation: item.rotation, pose: item.pose })
    }
  }
}

/**
 * 站位图：按 stateId + cameraId 逐张出图（人摆进状态，机位换成指定机位）。
 * 只出分镜组引用到的组合；没传 stateShots 时出全部状态 × 全部机位。
 */
function captureStates() {
  if (!states.value.length || !shots.value.length) {
    ElMessage.warning('没有站位池或机位：先让分镜模型产出 stage3d.states / shots')
    return
  }
  const wanted = props.stateShots?.length
    ? props.stateShots
    : states.value.flatMap((state) => shots.value.map((shot) => ({ stateId: state.id, cameraId: shot.id })))
  const stateById = new Map(states.value.map((item) => [item.id, item]))
  // 出站位图会临时改相机：先记下当前机位，出完还原
  const savedPosition = cameraRig.position.clone()
  const savedTarget = cameraRig.target.clone()
  const savedFov = cameraFov.value
  // 人物也会被逐个状态摆位：记下当前位置，出完还原，避免覆盖用户拖动
  const savedPeople = objects
    .filter((item) => item.userData.stage3d?.kind === 'person')
    .map((item) => ({
      object: item,
      position: item.position.clone(),
      rotation: item.rotation.clone()
    }))
  let count = 0
  for (const combo of wanted) {
    const state = stateById.get(combo.stateId)
    const camera = shots.value.find((item) => item.id === combo.cameraId)
    if (!state || !camera) {
      continue
    }
    applyState(state)
    applyShot(camera)
    const blob = renderShotBlob(`站位 ${state.id} · ${camera.name}`, currentRatio())
    if (blob) {
      emit('capture', {
        blob,
        name: `站位 ${state.id} · ${camera.name}.png`,
        purpose: 'stage-state',
        stateId: state.id,
        cameraId: camera.id
      })
      count += 1
    }
  }
  cameraRig.position.copy(savedPosition)
  cameraRig.target.copy(savedTarget)
  cameraFov.value = savedFov
  applyCameraRig()
  // 出完还原人物到出图前的位置，不覆盖用户拖动
  for (const item of savedPeople) {
    item.object.position.copy(item.position)
    item.object.rotation.copy(item.rotation)
  }
  ElMessage.success(`站位图已出 ${count} 张`)
}

/** 按镜头带的状态编号摆人；没有状态或找不到就保持现状。 */
function applyShotState(stateId?: string) {
  if (!stateId) {
    return
  }
  const state = states.value.find((item) => item.id === stateId)
  if (state) {
    applyState(state)
  }
}

/** 回到整场基准摆位（导演台 objects 的初始站位）。 */
function resetToBase() {
  const base = props.initial?.objects ?? []
  for (const object of [...objects]) {
    if (object.userData.stage3d?.kind !== 'person') {
      continue
    }
    const name = String(object.userData.stage3d?.name ?? '')
    const item = base.find((row) => row.kind === 'person' && String(row.name ?? '') === name)
    if (item) {
      placePerson(object, { name, position: item.position, rotation: item.rotation, pose: item.pose })
    }
  }
}

/** 快捷键（LibTV 同款）：1 正面 / 7 俯视 / 0 重置视角 / Del 删除 / Ctrl+Z 撤销 / Ctrl+D 复制。 */
function onKeyDown(event: KeyboardEvent) {
  const tag = (event.target as HTMLElement | null)?.tagName?.toLowerCase()
  if (tag === 'input' || tag === 'textarea') {
    return
  }
  const mod = event.metaKey || event.ctrlKey
  if (mod && event.key.toLowerCase() === 'z') {
    event.preventDefault()
    void undo()
    return
  }
  if (mod && event.key.toLowerCase() === 'd') {
    event.preventDefault()
    copySelected()
    pasteClipboard()
    return
  }
  if (event.key === 'Delete' || event.key === 'Backspace') {
    if (selected.value || selectedShot.value) {
      event.preventDefault()
      if (selectedShot.value) {
        deleteShot(selectedShot.value.id)
      } else {
        removeSelected()
      }
    }
    return
  }
  if (event.key === '1') {
    frontView()
  } else if (event.key === '7') {
    topView()
  } else if (event.key === '0') {
    resetView()
  }
}

/** 正面视角 / 俯视视角（快捷键用，和 LibTV 一致）。 */
function frontView() {
  if (!orbit || !orbitCamera) {
    return
  }
  orbitCamera.position.set(0, 1.6, 7)
  orbit.target.set(0, 1, 0)
  orbit.update()
  viewMode.value = 'director'
}

function topView() {
  if (!orbit || !orbitCamera) {
    return
  }
  orbitCamera.position.set(0, 9, 0.01)
  orbit.target.set(0, 0.5, 0)
  orbit.update()
  viewMode.value = 'director'
}

onMounted(() => {
  init()
  window.addEventListener('keydown', onKeyDown)
  void ensurePersonTemplate()
  // 新建导演台：等骨骼模型加载完再放默认角色（否则会回退成几何素模）
  void (async () => {
    await ensurePersonTemplate()
    if (!props.initial || (!props.initial.objects?.length && !props.initial.shots?.length)) {
      if (!objects.length) {
        addPerson('male', [0, 0, 0], 0, 'stand')
      }
      if (!shots.value.length) {
        // 机位退远一点，把角色完整放在画面中间
        cameraRig.position.set(0, 1.6, 6.5)
        cameraRig.target.set(0, 0.95, 0)
        cameraFov.value = 40
        applyCameraRig()
        saveCurrentShot()
      }
    }
  })()
  if (props.initial) {
    void restoreStage(props.initial).then(() => maybeAutoFlow())
  } else {
    loadShots()
    void maybeAutoFlow()
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeyDown)
  cancelAnimationFrame(animation)
  observer?.disconnect()
  renderer?.domElement.removeEventListener('wheel', onWheel)
  renderer?.domElement.removeEventListener('pointerdown', onPointerDown)
  renderer?.domElement.removeEventListener('pointermove', onPointerMove)
  renderer?.domElement.removeEventListener('pointerup', onPointerUp)
  clearBoneVisuals()
  transform?.dispose()
  orbit?.dispose()
  scene?.traverse((child) => {
    const mesh = child as THREE.Mesh
    mesh.geometry?.dispose?.()
    if (Array.isArray(mesh.material)) {
      mesh.material.forEach((item) => item.dispose())
    } else {
      mesh.material?.dispose?.()
    }
  })
  renderer?.dispose()
  if (renderer?.domElement.parentElement) {
    renderer.domElement.parentElement.removeChild(renderer.domElement)
  }
  scene = null
  renderer = null
})
/* ---------- 新版布局：标签页、机位预设、画幅、属性编辑 ---------- */

type TabId = 'scene' | 'role' | 'camera' | 'ratio' | 'geom' | 'ops'

const TABS: Array<{ id: TabId; label: string; icon: object }> = [
  { id: 'scene', label: '场景', icon: markRaw(Collection) },
  { id: 'role', label: '添加角色', icon: markRaw(User) },
  { id: 'camera', label: '添加机位', icon: markRaw(VideoCamera) },
  { id: 'ratio', label: '画幅比例', icon: markRaw(Picture) },
  { id: 'geom', label: '场景与道具', icon: markRaw(Grid) },
  { id: 'ops', label: '操作', icon: markRaw(Setting) }
]

const activeTab = ref<TabId>('scene')
const propTab = ref<'attr' | 'pose'>('attr')
const viewMode = ref<'director' | 'camera'>('director')
const sceneSearch = ref('')
const aspect = ref('auto')

const filteredShots = computed(() => {
  const query = sceneSearch.value.trim().toLowerCase()
  if (!query) {
    return shots.value
  }
  return shots.value.filter((shot) => shot.name.toLowerCase().includes(query))
})

const filteredObjects = computed(() => {
  const query = sceneSearch.value.trim().toLowerCase()
  return objectRows.value.filter((row) => !query || row.name.toLowerCase().includes(query))
})

const ASPECTS: Array<{ id: string; label: string; ratio: number }> = [
  { id: 'auto', label: '自适应', ratio: 0 },
  { id: '21:9', label: '21:9', ratio: 21 / 9 },
  { id: '16:9', label: '16:9', ratio: 16 / 9 },
  { id: '4:3', label: '4:3', ratio: 4 / 3 },
  { id: '1:1', label: '1:1', ratio: 1 },
  { id: '3:4', label: '3:4', ratio: 3 / 4 },
  { id: '9:16', label: '9:16', ratio: 9 / 16 }
]

function ratioBoxStyle(id: string) {
  const item = ASPECTS.find((entry) => entry.id === id)
  const ratio = item?.ratio && item.ratio > 0 ? item.ratio : 16 / 9
  const max = 26
  if (ratio >= 1) {
    return { width: `${max}px`, height: `${Math.max(8, Math.round(max / ratio))}px` }
  }
  return { width: `${Math.max(8, Math.round(max * ratio))}px`, height: `${max}px` }
}

const stageSize = ref({ w: 0, h: 0 })

const frameRect = computed(() => {
  const ratio = currentRatio()
  if (!ratio || !stageSize.value.w || !stageSize.value.h) {
    return null
  }
  const maxH = stageSize.value.h * 0.82
  const maxW = stageSize.value.w * 0.92
  const h = Math.min(maxH, maxW / ratio)
  const w = h * ratio
  return {
    left: (stageSize.value.w - w) / 2,
    top: (stageSize.value.h - h) / 2,
    w,
    h
  }
})

function currentRatio(): number {
  return ASPECTS.find((item) => item.id === aspect.value)?.ratio ?? 0
}

const CAMERA_PRESETS = [
  { id: 'current', label: '当前视角' },
  { id: 'front-medium', label: '正面中景', x: 0, y: 1.5, z: 5, fov: 40 },
  { id: 'front-close', label: '正面特写', x: 0, y: 1.5, z: 2, fov: 32 },
  { id: 'front-wide', label: '正面全景', x: 0, y: 1.6, z: 8, fov: 46 },
  { id: 'side-follow', label: '侧面跟拍', x: 5, y: 1.5, z: 0, fov: 40 },
  { id: 'side-close', label: '侧面近景', x: 2.5, y: 1.4, z: 0, fov: 34 },
  { id: 'back-medium', label: '背面中景', x: 0, y: 1.5, z: -5, fov: 40 },
  { id: 'top-wide', label: '俯拍全景', x: 0, y: 8, z: 4, fov: 50 },
  { id: 'high-45', label: '45°俯拍', x: 3, y: 5, z: 4, fov: 45 },
  { id: 'low-up', label: '低角度仰拍', x: 0, y: 0.6, z: 3.5, fov: 40 },
  { id: 'low-wide', label: '低角度广角', x: 0, y: 0.5, z: 4, fov: 60 },
  { id: 'ots-left', label: '过肩镜头', x: 1.2, y: 1.6, z: 2.4, fov: 40 },
  { id: 'ots-right', label: '过肩镜头（右）', x: -1.2, y: 1.6, z: 2.4, fov: 40 },
  { id: 'bird', label: '鸟瞰', x: 0, y: 10, z: 0.01, fov: 50 },
  { id: 'dutch', label: '荷兰角', x: 0, y: 1.5, z: 4, fov: 40, roll: 0.16 }
] as Array<{ id: string; label: string; x?: number; y?: number; z?: number; fov?: number; roll?: number }>

const ROLE_PRESETS: Array<{ id: string; label: string; gender: 'male' | 'female'; build: PersonBuild }> = [
  { id: 'male', label: '标准男性', gender: 'male', build: 'standard' },
  { id: 'female', label: '标准女性', gender: 'female', build: 'standard' },
  { id: 'strong', label: '健硕', gender: 'male', build: 'strong' },
  { id: 'slim', label: '纤细', gender: 'female', build: 'slim' },
  { id: 'teen', label: '少年', gender: 'male', build: 'teen' },
  { id: 'child', label: '儿童', gender: 'male', build: 'child' },
  { id: 'broad', label: '宽厚', gender: 'male', build: 'broad' },
  { id: 'chibi', label: '二头身', gender: 'male', build: 'chibi' }
]

const PROPS: Array<{ id: string; label: string }> = [
  { id: 'wall', label: '墙' },
  { id: 'door', label: '门' },
  { id: 'window', label: '窗' },
  { id: 'desk', label: '书桌' },
  { id: 'table', label: '圆桌' },
  { id: 'chair', label: '椅子' },
  { id: 'sofa', label: '沙发' },
  { id: 'bench', label: '长椅' },
  { id: 'bed', label: '床' },
  { id: 'car', label: '轿车' },
  { id: 'bicycle', label: '自行车' },
  { id: 'tree', label: '大树' },
  { id: 'bush', label: '灌木' },
  { id: 'rock', label: '石头' },
  { id: 'column', label: '柱子' },
  { id: 'streetlamp', label: '路灯' },
  { id: 'trash', label: '垃圾桶' },
  { id: 'stairs', label: '楼梯' }
]

function applyPreset(preset: { id: string; label?: string; x?: number; y?: number; z?: number; fov?: number; roll?: number }) {
  if (preset.id === 'current') {
    useOrbitAsCamera()
  } else {
    cameraRig.position.set(preset.x ?? 0, preset.y ?? 1.5, preset.z ?? 5)
    cameraRig.target.set(0, 1.2, 0)
    cameraFov.value = preset.fov ?? 40
    cameraRoll.value = preset.roll ?? 0
    applyCameraRig()
    viewFromCamera()
  }
  // 点预设即添加机位：直接存进机位库，左侧「场景」列表立刻能看到
  const name = preset.id === 'current' ? `机位 ${shots.value.length + 1}` : (preset.label ?? `机位 ${shots.value.length + 1}`)
  shots.value.push({
    id: `${Date.now()}-${Math.random().toString(16).slice(2, 6)}`,
    name,
    position: [cameraRig.position.x, cameraRig.position.y, cameraRig.position.z],
    target: [cameraRig.target.x, cameraRig.target.y, cameraRig.target.z],
    fov: cameraFov.value
  })
  saveShots()
  viewMode.value = 'camera'
  activeTab.value = 'scene'
  ElMessage.success(`已添加机位：${name}`)
}

/** 切到导演视角：只解锁操作，保持当前相机位置/朝向不变。 */
function enterDirectorView() {
  viewMode.value = 'director'
  if (orbit) {
    orbit.enabled = true
    orbit.enableZoom = true
  }
  const gizmo = transform as unknown as { visible: boolean } | null
  if (gizmo) {
    gizmo.visible = true
  }
  if (selectionRing) {
    selectionRing.visible = !!selected.value
  }
}

function resetView() {
  if (!orbitCamera || !orbit) {
    return
  }
  orbitCamera.position.set(6, 5, 8)
  orbit.target.set(0, 1, 0)
  orbit.update()
  viewMode.value = 'director'
}


function deg(value: number) {
  return Math.round((value * 180) / Math.PI)
}

const selectedName = computed(() => String(selected.value?.userData?.stage3d?.name ?? ''))

function renameSelected(event: Event) {
  const object = selected.value
  if (!object) {
    return
  }
  const name = (event.target as HTMLInputElement).value.trim()
  object.userData.stage3d = {
    ...(object.userData.stage3d ?? {}),
    name: name || nextObjectName(object.userData.stage3d?.kind ?? 'box')
  }
  bumpObjects()
}

function setAxis(kind: 'position' | 'rotation' | 'scale', axis: 'x' | 'y' | 'z', event: Event) {
  pushHistory()
  const object = selected.value
  if (!object) {
    return
  }
  const value = Number((event.target as HTMLInputElement).value)
  if (!Number.isFinite(value)) {
    return
  }
  if (kind === 'rotation') {
    object.rotation[axis] = (value * Math.PI) / 180
  } else {
    object[kind][axis] = value
  }
  bumpObjects()
}

function setUniformScale(event: Event) {
  pushHistory()
  const object = selected.value
  if (!object) {
    return
  }
  const value = Number((event.target as HTMLInputElement).value)
  if (!Number.isFinite(value) || value <= 0) {
    return
  }
  object.scale.setScalar(value)
  bumpObjects()
}

</script>
<style scoped>
.d3-panel {
  position: fixed;
  inset: 24px;
  z-index: 70;
  display: flex;
  flex-direction: column;
  height: calc(100vh - 48px);
  overflow: hidden;
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 12px;
  background: #131418;
  color: #e8eaf0;
  box-shadow: 0 30px 80px rgba(0, 0, 0, 0.6);
}

.d3-titlebar {
  display: flex;
  align-items: center;
  gap: 12px;
  height: 46px;
  padding: 0 12px;
  border-bottom: 1px solid rgba(255, 255, 255, 0.07);
  background: #17181d;
}

.d3-titlebar strong {
  font-size: 14px;
  font-weight: 600;
}

.d3-iconbtn {
  width: 26px;
  height: 26px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: #9aa0ac;
  font-size: 16px;
  cursor: pointer;
}

.d3-iconbtn:hover {
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
}

.d3-spacer {
  flex: 1;
}

.d3-viewtoggle {
  display: flex;
  padding: 3px;
  border-radius: 8px;
  background: #0e0f12;
}

.d3-viewtoggle button {
  padding: 5px 16px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: #9aa0ac;
  font-size: 12.5px;
  cursor: pointer;
}

.d3-viewtoggle button.on {
  background: #2a2b33;
  color: #fff;
}

.d3-body {
  display: flex;
  flex: 1;
  min-height: 0;
}

.d3-rail {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  width: 54px;
  padding: 10px 0;
  border-right: 1px solid rgba(255, 255, 255, 0.07);
  background: #16171b;
}

.d3-rail button {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: #8d93a1;
  cursor: pointer;
}

.d3-rail button:hover {
  background: rgba(255, 255, 255, 0.06);
  color: #fff;
}

.d3-rail button.on {
  background: rgba(139, 92, 246, 0.18);
  color: #c9b8ff;
}

.d3-side {
  display: flex;
  flex-direction: column;
  gap: 6px;
  width: 250px;
  min-height: 0;
  padding: 12px;
  overflow-y: auto;
  overflow-x: hidden;
  border-right: 1px solid rgba(255, 255, 255, 0.07);
  background: #141519;
}

/* 侧栏里的控件不被压缩：输入框/按钮保持自己的高度，超出就滚动 */
.d3-side > * {
  flex: 0 0 auto;
}

.d3-side textarea {
  min-height: 56px;
}

.d3-side h4 {
  margin: 2px 0 6px;
  font-size: 13px;
  font-weight: 600;
}

.d3-wm-prompt {
  width: 100%;
  min-height: 90px;
  max-height: 160px;
  margin: 0 0 10px;
  padding: 8px;
  border: 1px solid var(--cv-node-border);
  border-radius: 7px;
  background: var(--cv-surface-2);
  color: var(--cv-text);
  font-size: 11px;
  line-height: 1.5;
  resize: vertical;
}

.d3-search {
  width: 100%;
  margin-bottom: 4px;
  padding: 7px 10px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 8px;
  background: #0f1013;
  color: #dfe2ea;
  font-size: 12px;
}

.d3-label {
  margin: 10px 0 3px;
  color: #7c8290;
  font-size: 11px;
}

.d3-list {
  display: flex;
  flex-direction: column;
  gap: 3px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.d3-list li {
  display: flex;
  gap: 3px;
}

.d3-row {
  display: flex;
  flex: 1;
  align-items: center;
  gap: 7px;
  overflow: hidden;
  padding: 6px 8px;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: #c9cdd6;
  font-size: 12.5px;
  text-align: left;
  cursor: pointer;
}

.d3-row span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.d3-row:hover {
  background: rgba(255, 255, 255, 0.05);
}

.d3-row.on {
  background: rgba(139, 92, 246, 0.16);
  color: #ddd3ff;
}

.d3-row.off {
  opacity: 0.45;
}

.d3-rowicon {
  flex: 0 0 24px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: #6f7582;
  font-size: 11px;
  cursor: pointer;
}

.d3-rowicon:hover {
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
}

.d3-tip {
  margin: 6px 0;
  color: #6f7582;
  font-size: 11.5px;
  line-height: 1.55;
}

.d3-guide {
  position: absolute;
  background: rgba(255, 255, 255, 0.22);
  pointer-events: none;
}

.d3-guide.v {
  top: 0;
  width: 1px;
  height: 100%;
}

.d3-guide.h {
  left: 0;
  height: 1px;
  width: 100%;
}

.d3-badge {
  margin-left: 4px;
  padding: 0 4px;
  border-radius: 6px;
  background: rgba(255, 255, 255, 0.16);
  font-size: 10px;
}

.d3-credit {
  margin: 14px 0 0;
  color: #565b66;
  font-size: 10.5px;
}

.d3-btn {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid rgba(255, 255, 255, 0.09);
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.03);
  color: #dfe2ea;
  font-size: 12.5px;
  text-align: left;
  cursor: pointer;
}

.d3-btn:hover {
  border-color: rgba(139, 92, 246, 0.6);
}

.d3-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.d3-grid2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
}

.d3-preset {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 62px;
  padding: 8px 4px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.02);
  color: #cfd3dc;
  font-size: 11.5px;
  cursor: pointer;
}

.d3-preset:hover {
  border-color: rgba(139, 92, 246, 0.6);
}

.d3-preset.on {
  border-color: #8b5cf6;
  background: rgba(139, 92, 246, 0.14);
  color: #fff;
}

.d3-ratio-box {
  display: block;
  border: 1.5px solid #9aa0ac;
  border-radius: 2px;
}

.d3-prompt {
  width: 100%;
  padding: 6px 8px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.03);
  color: #e6e9f0;
  font-size: 12px;
  resize: vertical;
}

.d3-stage {
  position: relative;
  flex: 1;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  background: #0f1013;
}

.d3-host {
  position: absolute;
  inset: 0;
}

.d3-host :deep(canvas) {
  display: block;
  width: 100% !important;
  height: 100% !important;
}

.d3-reset {
  position: absolute;
  top: 14px;
  right: 14px;
  width: 32px;
  height: 32px;
  border: 1px solid rgba(255, 255, 255, 0.14);
  border-radius: 50%;
  background: rgba(20, 22, 28, 0.8);
  color: #cfd3dc;
  font-size: 15px;
  cursor: pointer;
}

.d3-reset:hover {
  border-color: rgba(139, 92, 246, 0.7);
}

.d3-blur {
  position: absolute;
  pointer-events: none;
  z-index: 2;
  background: rgba(8, 9, 12, 0.6);
  backdrop-filter: blur(10px);
  -webkit-backdrop-filter: blur(10px);
}

.d3-frame {
  position: absolute;
  z-index: 3;
  border: 2px solid rgba(255, 255, 255, 0.65);
  border-radius: 4px;
  pointer-events: none;
}

.d3-viewlabel {
  position: absolute;
  top: 14px;
  left: 14px;
  padding: 4px 10px;
  border-radius: 6px;
  background: rgba(20, 22, 28, 0.7);
  color: #8d93a1;
  font-size: 11px;
  pointer-events: none;
}

.d3-props {
  display: flex;
  flex-direction: column;
  gap: 4px;
  width: 240px;
  min-height: 0;
  padding: 10px 12px;
  overflow-y: auto;
  border-left: 1px solid rgba(255, 255, 255, 0.07);
  background: #141519;
}

.d3-proptabs {
  display: flex;
  gap: 4px;
  padding: 3px;
  margin-bottom: 4px;
  border-radius: 8px;
  background: #0e0f12;
}

.d3-proptabs button {
  flex: 1;
  padding: 5px 0;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: #8d93a1;
  font-size: 12px;
  cursor: pointer;
}

.d3-modes {
  display: flex;
  gap: 4px;
  margin: 2px 0 6px;
}

.d3-modes button {
  flex: 1;
  padding: 5px 0;
  border: 1px solid rgba(255, 255, 255, 0.12);
  border-radius: 6px;
  background: transparent;
  color: #9aa0ac;
  font-size: 11.5px;
  cursor: pointer;
}

.d3-modes button.on {
  border-color: rgba(139, 92, 246, 0.8);
  background: rgba(139, 92, 246, 0.2);
  color: #fff;
}

.d3-proptabs button.on {
  background: #2a2b33;
  color: #fff;
}

.d3-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin: 4px 0;
  color: #9aa0ac;
  font-size: 11.5px;
}

.d3-field input[type='range'] {
  width: 100%;
}

.d3-field input[type='text'],
.d3-field input:not([type]),
.d3-field input[type='color'] {
  padding: 6px 8px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 7px;
  background: #0f1013;
  color: #e6e9f0;
  font-size: 12px;
}

.d3-xyz {
  display: grid;
  grid-template-columns: 1fr 1fr 1fr;
  gap: 4px;
}

.d3-xyz label {
  display: flex;
  flex-direction: column;
  gap: 3px;
  color: #7c8290;
  font-size: 10.5px;
}

.d3-xyz input {
  width: 100%;
  padding: 5px 6px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 6px;
  background: #0f1013;
  color: #e6e9f0;
  font-size: 11.5px;
}

.d3-grid3 {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 4px;
}

.d3-pose {
  padding: 6px 2px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 6px;
  background: rgba(255, 255, 255, 0.02);
  color: #cfd3dc;
  font-size: 11px;
  cursor: pointer;
}

.d3-pose.on {
  border-color: #8b5cf6;
  background: rgba(139, 92, 246, 0.18);
  color: #fff;
}

.d3-check {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 4px 0;
  color: #9aa0ac;
  font-size: 11.5px;
  cursor: pointer;
}

.d3-slider {
  display: grid;
  grid-template-columns: 34px 1fr 28px;
  align-items: center;
  gap: 6px;
  margin: 3px 0;
  color: #9aa0ac;
  font-size: 11px;
}

.d3-slider input {
  width: 100%;
}

.d3-slider em {
  color: #e6e9f0;
  font-style: normal;
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.d3-footer {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 14px;
  border-top: 1px solid rgba(255, 255, 255, 0.07);
  background: #17181d;
}

.d3-footbtn {
  padding: 7px 14px;
  border: 1px solid rgba(255, 255, 255, 0.12);
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.04);
  color: #dfe2ea;
  font-size: 12px;
  cursor: pointer;
}

.d3-footbtn:hover {
  border-color: rgba(139, 92, 246, 0.6);
}

.d3-footbtn.primary {
  border-color: rgba(139, 92, 246, 0.7);
  background: rgba(139, 92, 246, 0.2);
}

.d3-footbtn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.d3-ai {
  flex: 1;
  padding: 7px 12px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 8px;
  background: #0f1013;
  color: #e6e9f0;
  font-size: 12px;
}
</style>
