<template>
  <div class="d3-mask" @click.self="emit('close')">
    <div class="d3-panel">
      <header>
        <strong>3D 导演台</strong>
        <span class="hint">左键旋转视角 · 滚轮缩放 · 点选对象后拖坐标轴移动/旋转/缩放</span>
        <div class="d3-actions">
          <button type="button" class="btn-ghost" @click="saveStage">保存场景</button>
          <button type="button" class="btn-ghost" @click="capture">截图到画布</button>
          <button type="button" class="btn-ghost" @click="saveAndClose">关闭</button>
        </div>
      </header>
      <div class="d3-body">
        <aside class="d3-left">
          <p class="d3-group">场景模板</p>
          <div class="d3-grid">
            <button v-for="item in SCENE_TEMPLATES" :key="item.id" type="button" @click="applyTemplate(item.id)">
              {{ item.label }}
            </button>
          </div>

          <p class="d3-group">一句话搭场景</p>
          <textarea
            v-model="scenePrompt"
            class="d3-prompt"
            rows="2"
            placeholder="例如：两个人在办公室吵架，中景"
            @keydown.enter.exact.prevent="buildFromPrompt"
          />
          <button type="button" @click="buildFromPrompt">按描述搭建（规则）</button>
          <button type="button" :disabled="aiLoading" @click="aiBuild">
            {{ aiLoading ? 'AI 搭建中…' : 'AI 搭场景' }}
          </button>

          <p class="d3-group">角色</p>
          <div class="d3-grid">
            <button type="button" @click="addPerson('male', [0, 0, 0], 0, 'stand', 'standard')">男</button>
            <button type="button" @click="addPerson('female', [0, 0, 0], 0, 'stand', 'standard')">女</button>
            <button type="button" @click="addPerson('male', [0, 0, 0], 0, 'stand', 'strong')">健硕</button>
            <button type="button" @click="addPerson('female', [0, 0, 0], 0, 'stand', 'slim')">纤细</button>
            <button type="button" @click="addPerson('male', [0, 0, 0], 0, 'stand', 'teen')">少年</button>
            <button type="button" @click="addPerson('male', [0, 0, 0], 0, 'stand', 'child')">儿童</button>
            <button type="button" @click="addPerson('male', [0, 0, 0], 0, 'stand', 'broad')">宽厚</button>
            <button type="button" @click="addPerson('male', [0, 0, 0], 0, 'stand', 'chibi')">二头身</button>
            <button type="button" @click="addCrowd">群众 3×3</button>
          </div>

          <p class="d3-group">几何</p>
          <div class="d3-grid">
            <button type="button" @click="addShape('box')">方块</button>
            <button type="button" @click="addShape('cylinder')">圆柱</button>
            <button type="button" @click="addShape('sphere')">球体</button>
          </div>

          <p class="d3-group">场景</p>
          <div class="d3-grid">
            <button type="button" @click="addProp('wall')">墙</button>
            <button type="button" @click="addProp('door')">门</button>
            <button type="button" @click="addProp('window')">窗</button>
            <button type="button" @click="addProp('desk')">桌</button>
            <button type="button" @click="addProp('bed')">床</button>
            <button type="button" @click="addProp('car')">车</button>
          </div>
          <p class="d3-group">模型</p>
          <button type="button" :disabled="modelUploading" @click="modelInput?.click()">
            {{ modelUploading ? '上传中…' : '上传 glb / gltf' }}
          </button>
          <input ref="modelInput" type="file" accept=".glb,.gltf" hidden @change="onModelPicked" />

          <p class="d3-group">操作</p>
          <button type="button" :disabled="!selected" @click="removeSelected">删除选中</button>
          <button type="button" @click="clearObjects">清空场景</button>

          <p class="d3-group">对象</p>
          <ul v-if="objectRows.length" class="d3-objects">
            <li v-for="row in objectRows" :key="row.id">
              <input
                type="checkbox"
                class="d3-obj-check"
                :checked="row.checked"
                title="勾选后可用于打组"
                @change="toggleChecked(row.id)"
              />
              <button
                type="button"
                class="d3-obj-main"
                :class="{ on: row.selected, off: row.hidden }"
                @click="selectAt(row.index)"
              >
                {{ row.name }}
              </button>
              <button
                type="button"
                class="d3-obj-eye"
                :title="row.hidden ? '显示' : '隐藏'"
                @click="toggleHidden(row.index)"
              >
                {{ row.hidden ? '显' : '隐' }}
              </button>
              <button type="button" class="d3-obj-del" title="删除" @click="removeAt(row.index)">×</button>
            </li>
          </ul>
          <p v-else class="d3-tip">还没有对象。</p>
          <button type="button" :disabled="checkedObjects.size < 2" @click="groupChecked">
            打组（{{ checkedObjects.size }} 个）
          </button>

          <p class="d3-group">机位</p>
          <label class="d3-range">
            FOV <em>{{ cameraFov }}°</em>
            <input v-model.number="cameraFov" type="range" min="20" max="80" @input="applyCameraRig" />
          </label>
          <button type="button" @click="useOrbitAsCamera">以当前视角设为机位</button>
          <button type="button" @click="viewFromCamera">切到机位视角</button>
          <button type="button" @click="viewDirector">导演视角（俯视全局）</button>

          <button type="button" @click="applyStoryboard">按分镜摆机位</button>

          <p class="d3-group">机位库</p>
          <button type="button" @click="saveCurrentShot">保存当前机位</button>
          <button type="button" :disabled="!shots.length" @click="captureAll">全部机位截图</button>
          <button type="button" :disabled="recording || shots.length < 2" @click="recordPreview">
            {{ recording ? '录制中…' : '录制预演视频' }}
          </button>
          <ul v-if="shots.length" class="d3-shots">
            <li v-for="shot in shots" :key="shot.id">
              <button type="button" class="d3-shot-main" @click="applyShot(shot)">{{ shot.name }}</button>
              <button type="button" class="d3-shot-del" title="删除机位" @click="deleteShot(shot.id)">×</button>
            </li>
          </ul>
          <p v-else class="d3-tip">还没有保存的机位。</p>

          <p class="d3-group">提示</p>
          <p class="d3-tip">截图使用「机位」视角渲染；先摆好人物，再用机位确定构图。</p>
          <p class="d3-credit">人物素模：Cesium Man © Cesium，CC-BY 4.0</p>
        </aside>
        <div ref="host" class="d3-canvas" />
        <aside class="d3-right">
          <template v-if="selected">
            <p class="d3-group">选中：{{ selectedKindLabel }}</p>
            <label class="d3-color">
              颜色
              <input type="color" :value="selectedColor" @input="setColor" />
            </label>
            <template v-if="selectedPose">
              <p class="d3-group">姿势</p>
              <div class="d3-grid">
                <button
                  v-for="item in POSES"
                  :key="item.id"
                  type="button"
                  :class="{ on: selectedPose === item.id }"
                  @click="setPose(item.id)"
                >
                  {{ item.label }}
                </button>
              </div>

              <p class="d3-group">身体</p>
              <label v-for="item in ROT_AXES.body" :key="`body-${item.key}`" class="d3-slider">
                <span>{{ item.label }}</span>
                <input
                  type="range" min="-90" max="90" step="1"
                  :value="currentRot.body[item.key]"
                  @input="setRot('body', item.key, $event)"
                />
                <em>{{ Math.round(currentRot.body[item.key]) }}</em>
              </label>
              <p class="d3-group">躯干</p>
              <label v-for="item in ROT_AXES.torso" :key="`torso-${item.key}`" class="d3-slider">
                <span>{{ item.label }}</span>
                <input
                  type="range" min="-90" max="90" step="1"
                  :value="currentRot.torso[item.key]"
                  @input="setRot('torso', item.key, $event)"
                />
                <em>{{ Math.round(currentRot.torso[item.key]) }}</em>
              </label>
              <p class="d3-group">头部</p>
              <label v-for="item in ROT_AXES.head" :key="`head-${item.key}`" class="d3-slider">
                <span>{{ item.label }}</span>
                <input
                  type="range" min="-90" max="90" step="1"
                  :value="currentRot.head[item.key]"
                  @input="setRot('head', item.key, $event)"
                />
                <em>{{ Math.round(currentRot.head[item.key]) }}</em>
              </label>
            </template>
            <p class="d3-row">位置 <span>{{ fmtVec(selected.position) }}</span></p>
            <p class="d3-row">旋转 <span>{{ fmtVec(selected.rotation, true) }}</span></p>
            <p class="d3-row">缩放 <span>{{ fmtVec(selected.scale) }}</span></p>
            <button type="button" :disabled="!selected" @click="removeSelected">删除</button>
          </template>
          <p v-else class="d3-tip">点选场景里的角色/物体查看/调整；选中后按住可直接拖动。</p>
        </aside>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import * as THREE from 'three'
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js'
import { TransformControls } from 'three/examples/jsm/controls/TransformControls.js'
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js'
import * as SkeletonUtils from 'three/examples/jsm/utils/SkeletonUtils.js'
import { agentApi, assetApi } from '@/api'
import { ElMessage } from 'element-plus'
import type { Stage3DData } from './actions'

const props = defineProps<{
  canvasId?: number
  /** 当前分镜（可选）：用来按景别/角度/方位自动摆机位 */
  storyboard?: { shotSize?: string; camera?: string; description?: string } | null
  /** 导演台节点里已保存的场景（打开时恢复） */
  initial?: Stage3DData | null
  /** 上传 3D 模型时挂到哪个项目下 */
  projectId?: number
}>()

const emit = defineEmits<{
  (event: 'close'): void
  (event: 'capture', payload: { blob: Blob; name: string }): void
  (event: 'capture-video', payload: { blob: Blob; name: string }): void
  (event: 'save', payload: Stage3DData): void
}>()

const host = ref<HTMLDivElement | null>(null)
const cameraFov = ref(40)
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

/** 对象清单（依赖 objectVersion 才会跟着增删/隐藏刷新）。 */
const objectRows = computed(() => {
  objectVersion.value
  return objects.map((object, index) => {
    const meta = (object.userData.stage3d ?? {}) as { name?: string; hidden?: boolean }
    return {
      id: object.uuid,
      index,
      name: meta.name ?? `对象 ${index + 1}`,
      hidden: !object.visible || !!meta.hidden,
      selected: selected.value === object,
      checked: checkedObjects.value.has(object.uuid)
    }
  })
})

function selectAt(index: number) {
  const object = objects[index]
  if (object) {
    select(object)
  }
}

function toggleHidden(index: number) {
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

function removeAt(index: number) {
  const object = objects[index]
  if (!object) {
    return
  }
  select(null)
  scene?.remove(object)
  objects.splice(index, 1)
  object.traverse((child) => {
    const mesh = child as THREE.Mesh
    mesh.geometry?.dispose?.()
    if (Array.isArray(mesh.material)) {
      mesh.material.forEach((item) => item.dispose())
    } else {
      mesh.material?.dispose?.()
    }
  })
  bumpObjects()
}

function bumpObjects() {
  objectVersion.value += 1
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
  cameraHelper = new THREE.CameraHelper(shotCamera)
  scene.add(cameraHelper)
  applyCameraRig()

  transform = new TransformControls(orbitCamera, renderer.domElement)
  transform.addEventListener('dragging-changed', (event) => {
    if (orbit) {
      orbit.enabled = !(event as unknown as { value: boolean }).value
    }
  })
  scene.add(transform as unknown as THREE.Object3D)

  raycaster = new THREE.Raycaster()
  renderer.domElement.addEventListener('pointerdown', onPointerDown)
  renderer.domElement.addEventListener('pointermove', onPointerMove)
  renderer.domElement.addEventListener('pointerup', onPointerUp)

  observer = new ResizeObserver(() => resize())
  observer.observe(el)

  const tick = () => {
    animation = requestAnimationFrame(tick)
    orbit?.update()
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
  return hits.map((item) => rootOf(item.object)).find((item) => item && objects.includes(item)) ?? null
}

function onPointerDown(event: PointerEvent) {
  pointerStart.x = event.clientX
  pointerStart.y = event.clientY
  dragTarget = null
  if ((transform as unknown as { dragging?: boolean } | null)?.dragging) {
    return
  }
  const hit = pickObject(event)
  if (hit && hit === selected.value) {
    // 已选中的角色/物体：按住直接拖，沿地面移动
    dragTarget = hit
    if (orbit) {
      orbit.enabled = false
    }
  }
}

function onPointerMove(event: PointerEvent) {
  if (!dragTarget || !raycaster || !orbitCamera || !renderer) {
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
    dragTarget.position.x = dragPoint.x
    dragTarget.position.z = dragPoint.z
    if (selectionRing) {
      selectionRing.position.set(dragPoint.x, 0.02, dragPoint.z)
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

function select(object: THREE.Object3D | null) {
  selected.value = object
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
    transform.attach(object)
    const color = findColor(object)
    if (color) {
      selectedColor.value = `#${color.getHexString()}`
    }
  } else {
    transform.detach()
  }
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

async function ensurePersonTemplate() {
  if (personTemplate || personTemplateLoading) {
    return
  }
  personTemplateLoading = true
  try {
    const gltf = await modelLoader.loadAsync('/models/CesiumMan.glb')
    // 必须用整个 scene：CesiumMan 的根节点 Z_UP 带 -90° 旋转，只取 Armature 会丢这层，
    // 人物就会横躺在地上。
    const root = gltf.scene
    root.traverse((child) => {
      if ((child as THREE.Bone).isBone) {
        BONE_REST.set(child.name, child.quaternion.clone())
      }
    })
    personTemplate = root
  } catch {
    // 加载失败继续用几何素模
    personTemplate = null
  } finally {
    personTemplateLoading = false
  }
}

const BONE = {
  hips: 'torso_joint_1',
  spine: 'torso_joint_2',
  chest: 'torso_joint_3',
  neck: 'neck_joint_1',
  head: 'neck_joint_2',
  legR: 'leg_joint_R_1',
  kneeR: 'leg_joint_R_2',
  legL: 'leg_joint_L_1',
  kneeL: 'leg_joint_L_2',
  armR: 'arm_joint_R',
  elbowR: 'arm_joint_R__2_',
  armL: 'arm_joint_L__4_',
  elbowL: 'arm_joint_L__3_'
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
function applyModelPose(root: THREE.Object3D, body: THREE.Group, pose: PersonPose) {
  const legs = (x: number) => {
    poseBone(root, BONE.legR, x)
    poseBone(root, BONE.legL, -x)
  }
  const arms = (x: number) => {
    poseBone(root, BONE.armR, x)
    poseBone(root, BONE.armL, -x)
  }
  switch (pose) {
    case 'tpose':
      poseBone(root, BONE.armR, 0, 0, -1.45)
      poseBone(root, BONE.armL, 0, 0, 1.45)
      break
    case 'walk':
      legs(0.45)
      arms(0.35)
      break
    case 'run':
      legs(0.8)
      arms(0.7)
      poseBone(root, BONE.spine, 0.15)
      break
    case 'sit':
      poseBone(root, BONE.legR, 1.35)
      poseBone(root, BONE.legL, 1.35)
      poseBone(root, BONE.kneeR, 1.2)
      poseBone(root, BONE.kneeL, 1.2)
      body.position.y = -0.42
      break
    case 'crouch':
      poseBone(root, BONE.legR, 1.0)
      poseBone(root, BONE.legL, 1.0)
      poseBone(root, BONE.kneeR, 1.4)
      poseBone(root, BONE.kneeL, 1.4)
      body.position.y = -0.36
      break
    case 'kneel':
      poseBone(root, BONE.legR, 1.3)
      poseBone(root, BONE.kneeR, 1.3)
      poseBone(root, BONE.legL, -0.5)
      body.position.y = -0.34
      break
    case 'kneel2':
      poseBone(root, BONE.legR, 1.25)
      poseBone(root, BONE.legL, 1.25)
      poseBone(root, BONE.kneeR, 1.35)
      poseBone(root, BONE.kneeL, 1.35)
      body.position.y = -0.38
      break
    case 'hips':
      poseBone(root, BONE.armR, 0, 0, -0.9)
      poseBone(root, BONE.armL, 0, 0, 0.9)
      poseBone(root, BONE.elbowR, -0.6)
      poseBone(root, BONE.elbowL, -0.6)
      break
    case 'lean':
      poseBone(root, BONE.spine, 0.22)
      poseBone(root, BONE.armL, 0, 0, 1.0)
      break
    case 'bow':
      poseBone(root, BONE.spine, 0.7)
      poseBone(root, BONE.neck, 0.3)
      break
    case 'think':
      poseBone(root, BONE.armR, -1.1)
      poseBone(root, BONE.elbowR, -1.0)
      poseBone(root, BONE.neck, 0.18)
      break
    case 'fight':
      arms(-0.9)
      poseBone(root, BONE.elbowR, -1.1)
      poseBone(root, BONE.elbowL, -1.1)
      poseBone(root, BONE.spine, 0.12)
      break
    case 'kick':
      poseBone(root, BONE.legR, -1.1)
      poseBone(root, BONE.kneeR, 0.4)
      poseBone(root, BONE.armR, 0, 0, -0.9)
      poseBone(root, BONE.armL, 0, 0, 0.9)
      break
    case 'throw':
      poseBone(root, BONE.armR, 1.2)
      poseBone(root, BONE.armL, -0.6)
      poseBone(root, BONE.spine, -0.1)
      break
    case 'push':
      poseBone(root, BONE.armR, -1.35)
      poseBone(root, BONE.armL, 1.35)
      poseBone(root, BONE.elbowR, 0.2)
      poseBone(root, BONE.elbowL, 0.2)
      poseBone(root, BONE.spine, 0.25)
      break
    case 'wave':
      poseBone(root, BONE.armR, 0, 0, -2.4)
      poseBone(root, BONE.elbowR, -0.6)
      break
    case 'reach':
      poseBone(root, BONE.armR, -1.4)
      poseBone(root, BONE.elbowR, -0.2)
      break
    case 'arms':
      poseBone(root, BONE.armR, 0, 0, -0.55)
      poseBone(root, BONE.armL, 0, 0, 0.55)
      poseBone(root, BONE.elbowR, -1.4)
      poseBone(root, BONE.elbowL, -1.4)
      break
    case 'phone':
      poseBone(root, BONE.armR, -1.0)
      poseBone(root, BONE.armL, 1.0)
      poseBone(root, BONE.elbowR, -1.2)
      poseBone(root, BONE.elbowL, -1.2)
      poseBone(root, BONE.neck, 0.3)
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
  const mat = new THREE.MeshStandardMaterial({ color, roughness: 0.85, metalness: 0.05 })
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

function addPerson(gender: 'male' | 'female', position: [number, number, number] = [0, 0, 0], rotationY = 0,
                     pose: PersonPose = 'stand', build: PersonBuild = 'standard') {
  const color = gender === 'female' ? 0xb05a7a : 0x5a6a8a
  const person = createPersonV2(gender, color, pose, undefined, build)
  person.position.set(...position)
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
  const mesh = createShape(kind, 0x6f7682)
  mesh.userData.stage3d = { kind, color: '#6f7682' }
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
    default:
      box(1, 1, 1, 0, 0.5, 0)
  }
  return group
}

function addProp(prop: string, position: [number, number, number] = [0, 0, 0], rotationY = 0) {
  const group = createProp(prop)
  group.position.set(...position)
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
  const gltf = await modelLoader.loadAsync(url)
  const model = gltf.scene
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
  select(null)
  for (const object of [...objects]) {
    removeSelectedByObject(object)
  }
}

function removeSelectedByObject(object: THREE.Object3D) {
  scene?.remove(object)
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
  shotCamera.updateProjectionMatrix()
  cameraHelper?.update()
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
    camera: {
      position: [cameraRig.position.x, cameraRig.position.y, cameraRig.position.z] as [number, number, number],
      target: [cameraRig.target.x, cameraRig.target.y, cameraRig.target.z] as [number, number, number],
      fov: cameraFov.value
    }
  }
}

/** 从节点保存的场景恢复：人物/几何形体/场景体块/上传模型、机位库、当前机位。 */
/** 按保存数据建对象（不含 model，model 走异步加载）。 */
function buildObject(item: Stage3DData['objects'][number]): THREE.Object3D | null {
  const hex = new THREE.Color(item.color || '#8b8f98').getHex()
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
  object.scale.set(...item.scale)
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
  return object
}

async function restoreStage(data: Stage3DData) {
  if (!scene) {
    return
  }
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
}

/** 导演视角：从高处俯视整个场景，看人物/体块的整体布局与走位。 */
function viewDirector() {
  if (!orbitCamera || !orbit) {
    return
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

/** 用机位相机渲染一帧，返回 PNG Blob。 */
function renderShotBlob(label: string): Blob | null {
  if (!renderer || !scene || !shotCamera || !host.value) {
    return null
  }
  const gizmo = transform as unknown as { visible: boolean } | null
  const helper = cameraHelper
  const visible = { gizmo: gizmo?.visible ?? false, helper: helper?.visible ?? false }
  if (gizmo) gizmo.visible = false
  if (helper) helper.visible = false

  const el = host.value
  const width = el.clientWidth || 800
  const height = el.clientHeight || 560
  shotCamera.aspect = width / height
  shotCamera.updateProjectionMatrix()
  renderer.render(scene, shotCamera)
  const dataUrl = renderer.domElement.toDataURL('image/png')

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
  const blob = renderShotBlob('capture')
  if (!blob) {
    return
  }
  emit('capture', { blob, name: `3D 导演台 ${stamp}.png` })
}

/** 机位库批量截图：每个机位渲一张，父组件逐个插入画布。 */
function captureAll() {
  if (!shots.value.length) {
    ElMessage.warning('先保存几个机位')
    return
  }
  for (const shot of shots.value) {
    applyShot(shot)
    const blob = renderShotBlob(shot.name)
    if (blob) {
      emit('capture', { blob, name: `3D ${shot.name}.png` })
    }
  }
}

onMounted(() => {
  init()
  void ensurePersonTemplate()
  if (props.initial) {
    void restoreStage(props.initial)
  } else {
    loadShots()
  }
})

onBeforeUnmount(() => {
  cancelAnimationFrame(animation)
  observer?.disconnect()
  renderer?.domElement.removeEventListener('pointerdown', onPointerDown)
  renderer?.domElement.removeEventListener('pointermove', onPointerMove)
  renderer?.domElement.removeEventListener('pointerup', onPointerUp)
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
</script>

<style scoped>
.d3-mask {
  position: fixed;
  inset: 0;
  z-index: 70;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(0, 0, 0, 0.55);
  backdrop-filter: blur(6px);
}

.d3-panel {
  display: flex;
  flex-direction: column;
  width: min(1320px, 94vw);
  height: min(820px, 88vh);
  overflow: hidden;
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 16px;
  background: #121419;
  box-shadow: 0 30px 80px rgba(0, 0, 0, 0.55);
  color: #e8eaf0;
}

.d3-panel > header {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 14px 18px;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
}

.d3-panel > header strong {
  font-size: 15px;
}

.d3-panel > header .hint {
  flex: 1;
  font-size: 12px;
  color: #8d93a1;
}

.d3-actions {
  display: flex;
  gap: 8px;
}

.d3-actions button {
  padding: 6px 12px;
  border: 1px solid rgba(255, 255, 255, 0.14);
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.04);
  color: #dfe2ea;
  font-size: 12px;
  cursor: pointer;
}

.d3-actions button:hover {
  border-color: rgba(139, 92, 246, 0.7);
}

.d3-body {
  display: flex;
  flex: 1;
  min-height: 0;
}

.d3-left,
.d3-right {
  display: flex;
  flex-direction: column;
  gap: 6px;
  width: 190px;
  padding: 14px 12px;
  overflow: auto;
  background: #0e1014;
}

.d3-left {
  border-right: 1px solid rgba(255, 255, 255, 0.06);
}

.d3-right {
  border-left: 1px solid rgba(255, 255, 255, 0.06);
}

.d3-left button,
.d3-right button {
  padding: 7px 10px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.03);
  color: #dfe2ea;
  font-size: 12px;
  text-align: left;
  cursor: pointer;
}

.d3-left button:hover,
.d3-right button:hover {
  border-color: rgba(139, 92, 246, 0.65);
}

.d3-left button:disabled,
.d3-right button:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.d3-group {
  margin: 10px 0 2px;
  color: #7c8290;
  font-size: 11px;
  letter-spacing: 0.4px;
}

.d3-range {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
  color: #b9bec9;
}

.d3-range em {
  color: #d6ff3f;
  font-style: normal;
}

.d3-range input {
  width: 100%;
}

.d3-color {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: #b9bec9;
}

.d3-color input {
  width: 44px;
  height: 24px;
  padding: 0;
  border: 1px solid rgba(255, 255, 255, 0.16);
  border-radius: 6px;
  background: transparent;
}

.d3-row {
  display: flex;
  justify-content: space-between;
  margin: 2px 0;
  font-size: 11.5px;
  color: #b9bec9;
}

.d3-row span {
  color: #e6e9f0;
  font-variant-numeric: tabular-nums;
}

.d3-prompt {
  width: 100%;
  padding: 6px 8px;
  border: 1px solid rgba(255, 255, 255, 0.12);
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.03);
  color: #e6e9f0;
  font-size: 12px;
  resize: vertical;
}

.d3-prompt:focus {
  outline: none;
  border-color: rgba(139, 92, 246, 0.7);
}

.d3-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 4px;
}

.d3-grid button {
  padding: 6px 4px;
  text-align: center;
}

.d3-grid button.on {
  border-color: rgba(139, 92, 246, 0.85);
  background: rgba(139, 92, 246, 0.2);
  color: #fff;
}

.d3-objects {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin: 2px 0 0;
  padding: 0;
  max-height: 180px;
  overflow: auto;
  list-style: none;
}

.d3-objects li {
  display: flex;
  gap: 4px;
}

.d3-obj-main {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.d3-obj-main.on {
  border-color: rgba(139, 92, 246, 0.8);
  background: rgba(139, 92, 246, 0.16);
}

.d3-obj-main.off {
  opacity: 0.45;
}

.d3-slider {
  display: grid;
  grid-template-columns: 34px 1fr 28px;
  align-items: center;
  gap: 6px;
  margin: 3px 0;
  font-size: 11.5px;
  color: #b9bec9;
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

.d3-obj-check {
  flex: 0 0 14px;
  align-self: center;
  accent-color: #8b5cf6;
}

.d3-obj-eye,
.d3-obj-del {
  flex: 0 0 26px;
  padding: 0;
  text-align: center;
}

.d3-shots {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin: 2px 0 0;
  padding: 0;
  list-style: none;
}

.d3-shots li {
  display: flex;
  gap: 4px;
}

.d3-shot-main {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.d3-shot-del {
  flex: 0 0 26px;
  padding: 0;
  text-align: center;
}

.d3-credit {
  margin: 10px 0 0;
  color: #5f6470;
  font-size: 10.5px;
  line-height: 1.5;
}

.d3-tip {
  margin: 5px 0;
  font-size: 11.5px;
  line-height: 1.5;
  color: #7c8290;
}

.d3-canvas {
  flex: 1;
  min-width: 0;
  min-height: 0;
  background: #111317;
}

.d3-canvas :deep(canvas) {
  display: block;
  width: 100% !important;
  height: 100% !important;
}
</style>
