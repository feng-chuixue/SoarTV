<template>
  <div class="page">
    <header class="page-head">
      <div>
        <h1>管理后台</h1>
        <p class="muted">平台总览、用户状态与全站任务监控。</p>
      </div>
      <button class="btn-ghost" @click="reloadAll">
        <el-icon><Refresh /></el-icon> 刷新
      </button>
    </header>

    <div class="stats">
      <article class="stat surface">
        <span>用户</span>
        <strong>{{ stats?.users ?? 0 }}</strong>
      </article>
      <article class="stat surface">
        <span>项目</span>
        <strong>{{ stats?.projects ?? 0 }}</strong>
      </article>
      <article class="stat surface">
        <span>素材</span>
        <strong>{{ stats?.assets ?? 0 }}</strong>
      </article>
      <article class="stat surface">
        <span>任务总数</span>
        <strong>{{ stats?.jobs ?? 0 }}</strong>
      </article>
      <article class="stat surface">
        <span>进行中</span>
        <strong class="accent">{{ stats?.jobsRunning ?? 0 }}</strong>
      </article>
      <article class="stat surface">
        <span>失败</span>
        <strong class="danger">{{ stats?.jobsFailed ?? 0 }}</strong>
      </article>
      <article class="stat surface">
        <span>存储占用</span>
        <strong>{{ formatSize(stats?.storageBytes ?? 0) }}</strong>
      </article>
    </div>

    <el-tabs v-model="tab" class="tabs">
      <el-tab-pane label="用户" name="users">
        <div class="toolbar">
          <el-input
            v-model="keyword"
            placeholder="搜索用户名"
            style="width: 220px"
            clearable
            @keyup.enter="loadUsers"
            @clear="loadUsers"
          />
          <button class="btn-ghost" @click="loadUsers">查询</button>
        </div>
        <div class="surface table-wrap">
          <el-table :data="users" v-loading="usersLoading" style="width: 100%">
            <el-table-column prop="id" label="ID" width="70" />
            <el-table-column prop="username" label="用户名" min-width="130" />
            <el-table-column prop="nickname" label="昵称" min-width="130" />
            <el-table-column prop="project_count" label="项目数" width="90" />
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="row.status === 1 ? 'success' : 'danger'" effect="dark" size="small">
                  {{ row.status === 1 ? '正常' : '禁用' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="注册时间" width="170">
              <template #default="{ row }">{{ formatTime(row.created_at) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="110" fixed="right">
              <template #default="{ row }">
                <button class="btn-ghost small" @click="toggleUser(row)">
                  {{ row.status === 1 ? '禁用' : '启用' }}
                </button>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </el-tab-pane>

      <el-tab-pane label="全站任务" name="jobs">
        <div class="toolbar">
          <el-radio-group v-model="jobStatus" @change="loadJobs">
            <el-radio-button value="">全部</el-radio-button>
            <el-radio-button value="RUNNING">进行中</el-radio-button>
            <el-radio-button value="SUCCEEDED">已完成</el-radio-button>
            <el-radio-button value="FAILED">失败</el-radio-button>
          </el-radio-group>
        </div>
        <div class="surface table-wrap">
          <el-table :data="jobs" v-loading="jobsLoading" style="width: 100%">
            <el-table-column prop="id" label="#" width="72" />
            <el-table-column prop="username" label="用户" width="130" />
            <el-table-column prop="capability" label="类型" width="90" />
            <el-table-column prop="model_key" label="模型" min-width="150" show-overflow-tooltip />
            <el-table-column prop="status" label="状态" width="110" />
            <el-table-column label="时间" width="170">
              <template #default="{ row }">{{ formatTime(row.created_at) }}</template>
            </el-table-column>
            <el-table-column prop="error_message" label="错误" min-width="200" show-overflow-tooltip />
          </el-table>
        </div>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
import dayjs from 'dayjs'
import { adminApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import type { AdminStats } from '@/api/types'

const stats = ref<AdminStats | null>(null)
const tab = ref('users')

const users = ref<Array<Record<string, any>>>([])
const usersLoading = ref(false)
const keyword = ref('')

const jobs = ref<Array<Record<string, any>>>([])
const jobsLoading = ref(false)
const jobStatus = ref('')

onMounted(reloadAll)

async function reloadAll() {
  try {
    stats.value = await adminApi.stats()
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
  await Promise.all([loadUsers(), loadJobs()])
}

async function loadUsers() {
  usersLoading.value = true
  try {
    const result = await adminApi.users({ keyword: keyword.value || undefined, page: 1, size: 50 })
    users.value = result.records
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    usersLoading.value = false
  }
}

async function loadJobs() {
  jobsLoading.value = true
  try {
    const result = await adminApi.jobs({ status: jobStatus.value || undefined, page: 1, size: 50 })
    jobs.value = result.records
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  } finally {
    jobsLoading.value = false
  }
}

async function toggleUser(row: Record<string, any>) {
  const next = row.status === 1 ? 0 : 1
  try {
    await adminApi.setUserStatus(row.id, next)
    row.status = next
    ElMessage.success(next === 1 ? '已启用' : '已禁用')
  } catch (e) {
    ElMessage.error(apiErrorMessage(e))
  }
}

function formatTime(value: string) {
  return value ? dayjs(value).format('YYYY-MM-DD HH:mm') : '—'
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
  return `${value.toFixed(index === 0 ? 0 : 1)} ${units[index]}`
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
  margin-bottom: 22px;
}

.page-head h1 {
  font-size: 24px;
}

.page-head p {
  margin-top: 6px;
  font-size: 13px;
}

.stats {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
  gap: 12px;
}

.stat {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 14px 16px;
}

.stat span {
  color: var(--muted);
  font-size: 12px;
}

.stat strong {
  font-size: 22px;
  font-weight: 700;
  letter-spacing: -0.01em;
}

.stat strong.accent {
  color: #b9a3fb;
}

.stat strong.danger {
  color: #ff9b9b;
}

.tabs {
  margin-top: 18px;
}

.toolbar {
  display: flex;
  gap: 10px;
  margin-bottom: 12px;
}

.table-wrap {
  overflow: hidden;
  padding: 4px 10px 10px;
}

.small {
  height: 26px;
  padding: 0 9px;
  font-size: 12px;
}
</style>
