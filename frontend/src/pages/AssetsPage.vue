<template>
  <div class="page">
    <header class="page-head">
      <div>
        <h1>资产</h1>
        <p class="muted">公用资产库：上传的素材、生成/截取出来的产物都会自动登记在这里，任何项目都能直接使用；画布节点引用的是同一条素材（不是副本），节点上点「存素材」也会把当前产物登记进来。</p>
      </div>
      <div class="head-actions">
        <el-radio-group v-model="type" size="default" @change="onTypeChange">
          <el-radio-button value="">全部</el-radio-button>
          <el-radio-button value="IMAGE">图片</el-radio-button>
          <el-radio-button value="AUDIO">音频</el-radio-button>
          <el-radio-button value="VIDEO">视频</el-radio-button>
        </el-radio-group>
        <button class="btn-ghost danger" :disabled="clearing || assets.length === 0" @click="clearAll">
          <el-icon><Delete /></el-icon>
          {{ clearing ? '清空中…' : '清空资产库' }}
        </button>
        <label class="btn-primary upload">
          <el-icon><Upload /></el-icon>
          {{ uploading ? '上传中…' : '上传资产' }}
          <input type="file" hidden multiple accept="image/*,video/*,audio/*" @change="onUpload" />
        </label>
      </div>
    </header>

    <div v-loading="loading" class="grid">
      <article v-for="asset in assets" :key="asset.id" class="asset">
        <div class="thumb">
          <img v-if="asset.type === 'IMAGE'" :src="asset.url" alt="" loading="lazy" />
          <video v-else-if="asset.type === 'VIDEO'" :src="asset.url" preload="metadata" />
          <div v-else class="ph">
            <el-icon :size="26"><Headset /></el-icon>
          </div>
          <span class="source">{{ sourceLabel(asset.source) }}</span>
          <button class="del" @click="remove(asset)">
            <el-icon><Delete /></el-icon>
          </button>
        </div>
        <div class="meta">
          <strong>{{ asset.name }}</strong>
          <span>{{ asset.type }} · {{ formatSize(asset.sizeBytes) }} · {{ formatTime(asset.createdAt) }}</span>
        </div>
      </article>

      <div v-if="!loading && assets.length === 0" class="empty-state surface full">
        <el-icon :size="32"><Picture /></el-icon>
        <p>资产库还是空的，上传第一份素材，或在画布里把生成的画面收进来。</p>
      </div>
    </div>

    <div v-if="total > size" class="pager">
      <el-pagination
        layout="prev, pager, next"
        :total="total"
        :page-size="size"
        :current-page="page"
        background
        @current-change="(p: number) => { page = p; reload() }"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Headset, Picture, Upload } from '@element-plus/icons-vue'
import dayjs from 'dayjs'
import { assetApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import type { AssetView } from '@/api/types'

const assets = ref<AssetView[]>([])
const loading = ref(true)
const uploading = ref(false)
const clearing = ref(false)
const type = ref('')
const page = ref(1)
const size = ref(24)
const total = ref(0)

onMounted(reload)

function onTypeChange() {
  page.value = 1
  reload()
}

function sourceLabel(source: string) {
  if (source === 'GENERATED') return 'AI 生成'
  if (source === 'CANVAS') return '画布收录'
  return '上传'
}

async function reload() {
  loading.value = true
  try {
    const result = await assetApi.list({ type: type.value || undefined, page: page.value, size: size.value })
    assets.value = result.records
    total.value = result.total
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    loading.value = false
  }
}

async function clearAll() {
  try {
    await ElMessageBox.confirm(
      '清空公用资产库里的全部素材记录？画布里的节点和素材文件不会删除，只是资产库列表和「已入库」关联会清空。',
      '清空资产库',
      { confirmButtonText: '清空', cancelButtonText: '取消', type: 'warning' }
    )
  } catch {
    return
  }
  clearing.value = true
  try {
    const r = await assetApi.clearAll()
    ElMessage.success(`已清空资产库（${r.removed} 条记录），画布素材未受影响`)
    await reload()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    clearing.value = false
  }
}

async function onUpload(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  input.value = ''
  if (files.length === 0) {
    return
  }
  uploading.value = true
  let ok = 0
  for (const file of files) {
    try {
      await assetApi.upload(file)
      ok++
    } catch (e) {
      ElMessage.error(`${file.name}：${apiErrorMessage(e)}`)
    }
  }
  uploading.value = false
  if (ok > 0) {
    ElMessage.success(`已上传 ${ok} 个文件`)
    reload()
  }
}

async function remove(asset: AssetView) {
  try {
    await ElMessageBox.confirm(`删除资产「${asset.name}」？删除后画布上已引用的素材不受影响。`, '确认删除', {
      type: 'warning'
    })
  } catch {
    return
  }
  try {
    await assetApi.remove(asset.id)
    ElMessage.success('已删除')
    reload()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

function formatSize(bytes: number) {
  if (!bytes) {
    return '0 B'
  }
  const units = ['B', 'KB', 'MB', 'GB']
  let value = bytes
  let index = 0
  while (value >= 1024 && index < units.length - 1) {
    value /= 1024
    index++
  }
  return `${value.toFixed(value >= 10 || index === 0 ? 0 : 1)} ${units[index]}`
}

function formatTime(value: string) {
  return dayjs(value).format('YYYY-MM-DD HH:mm')
}
</script>

<style scoped>
.page {
  padding: 30px 34px 40px;
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
  margin-bottom: 24px;
}

.page-head h1 {
  font-size: 24px;
}

.page-head p {
  margin-top: 6px;
  font-size: 13px;
}

.head-actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.upload {
  cursor: pointer;
}

.grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(210px, 1fr));
  gap: 16px;
}

.asset {
  overflow: hidden;
  border: 1px solid var(--border);
  border-radius: 13px;
  background: var(--surface);
}

.thumb {
  position: relative;
  height: 138px;
  background: #0f1115;
}

.thumb img,
.thumb video {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.ph {
  display: grid;
  height: 100%;
  place-items: center;
  color: #5c626e;
}

.source {
  position: absolute;
  left: 8px;
  bottom: 8px;
  padding: 2px 7px;
  border-radius: 5px;
  background: rgba(8, 9, 11, 0.72);
  color: #cfd4dd;
  font-size: 10.5px;
}

.del {
  position: absolute;
  top: 8px;
  right: 8px;
  display: grid;
  width: 26px;
  height: 26px;
  place-items: center;
  border: none;
  border-radius: 7px;
  background: rgba(8, 9, 11, 0.7);
  color: #c3c8d2;
  cursor: pointer;
  opacity: 0;
  transition: opacity 0.15s ease;
}

.asset:hover .del {
  opacity: 1;
}

.del:hover {
  background: rgba(255, 107, 107, 0.85);
  color: #fff;
}

.meta {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 11px 12px 13px;
}

.meta strong {
  overflow: hidden;
  font-size: 13px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.meta span {
  color: #6d7380;
  font-size: 11.5px;
}

.full {
  grid-column: 1 / -1;
}

.pager {
  display: flex;
  justify-content: center;
  margin-top: 26px;
}
</style>
