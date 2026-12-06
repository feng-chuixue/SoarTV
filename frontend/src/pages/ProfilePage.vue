<template>
  <div class="page">
    <header class="page-head">
      <div>
        <h1>个人中心</h1>
        <p class="muted">修改昵称与登录密码。昵称会显示在项目成员、协同成员和实时协作列表里。</p>
      </div>
    </header>

    <section class="card">
      <div class="card-head">
        <div class="avatar">{{ initials }}</div>
        <div>
          <strong>{{ auth.user?.nickname || auth.user?.username || '—' }}</strong>
          <p class="muted">@{{ auth.user?.username || '—' }} · {{ roleLabel }}</p>
        </div>
      </div>

      <label class="field">
        <span>用户名</span>
        <el-input :model-value="auth.user?.username || ''" disabled />
      </label>
      <label class="field">
        <span>昵称</span>
        <el-input
          v-model="nickname"
          maxlength="64"
          show-word-limit
          placeholder="留空则恢复为用户名"
          @keyup.enter="saveProfile"
        />
      </label>
      <p class="hint">昵称最多 64 个字符；协同画布里的成员列表会显示这个昵称。</p>
      <div class="actions">
        <el-button type="primary" :loading="savingProfile" :disabled="!profileDirty" @click="saveProfile">
          保存昵称
        </el-button>
      </div>
    </section>

    <section class="card">
      <h2>修改密码</h2>
      <p class="muted">修改后，其它设备上的登录会话会失效，需要用新密码重新登录。</p>

      <label class="field">
        <span>当前密码</span>
        <el-input v-model="form.oldPassword" type="password" show-password autocomplete="current-password" />
      </label>
      <label class="field">
        <span>新密码</span>
        <el-input
          v-model="form.newPassword"
          type="password"
          show-password
          autocomplete="new-password"
          placeholder="8-64 位"
        />
      </label>
      <label class="field">
        <span>确认新密码</span>
        <el-input v-model="form.confirmPassword" type="password" show-password autocomplete="new-password" />
      </label>
      <div class="actions">
        <el-button type="primary" :loading="savingPassword" @click="savePassword">更新密码</el-button>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { authApi, desktopApi } from '@/api'
import { apiErrorMessage } from '@/api/http'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()

const nickname = ref(auth.user?.nickname ?? '')
const savingProfile = ref(false)
const savingPassword = ref(false)
const form = reactive({ oldPassword: '', newPassword: '', confirmPassword: '' })

const initials = computed(() => {
  const name = auth.user?.nickname || auth.user?.username || '?'
  return name.slice(0, 1).toUpperCase()
})
const roleLabel = computed(() => (auth.isAdmin() ? '管理员' : '创作者'))
const profileDirty = computed(() => nickname.value.trim() !== (auth.user?.nickname ?? ''))

// 账号信息可能在别处被刷新（重新登录/切换账号）：跟着同步输入框
watch(
  () => auth.user?.nickname,
  (value) => {
    nickname.value = value ?? ''
  }
)

async function saveProfile() {
  if (savingProfile.value || !profileDirty.value) {
    return
  }
  savingProfile.value = true
  try {
    const profile = await authApi.updateProfile(nickname.value.trim())
    auth.applyProfile(profile)
    nickname.value = profile.nickname ?? ''
    ElMessage.success('昵称已更新')
  } catch (error) {
    ElMessage.error(apiErrorMessage(error))
  } finally {
    savingProfile.value = false
  }
}

async function savePassword() {
  if (savingPassword.value) {
    return
  }
  const { oldPassword, newPassword, confirmPassword } = form
  if (!oldPassword || !newPassword) {
    ElMessage.warning('请填写当前密码与新密码')
    return
  }
  if (newPassword.length < 8 || newPassword.length > 64) {
    ElMessage.warning('新密码长度需在 8-64 之间')
    return
  }
  if (newPassword !== confirmPassword) {
    ElMessage.warning('两次输入的新密码不一致')
    return
  }
  if (newPassword === oldPassword) {
    ElMessage.warning('新密码不能与当前密码相同')
    return
  }
  savingPassword.value = true
  try {
    await desktopApi.changePassword({ oldPassword, newPassword })
    form.oldPassword = ''
    form.newPassword = ''
    form.confirmPassword = ''
    ElMessage.success('密码已更新，其它设备需要重新登录')
  } catch (error) {
    ElMessage.error(apiErrorMessage(error))
  } finally {
    savingPassword.value = false
  }
}
</script>

<style scoped>
.page {
  padding: 30px 34px 44px;
  max-width: 820px;
}

.page-head {
  margin-bottom: 10px;
}

.page-head h1 {
  font-size: 24px;
  letter-spacing: -0.01em;
}

.page-head p {
  margin-top: 6px;
  font-size: 13px;
}

.card {
  margin-top: 18px;
  padding: 20px 22px;
  border: 1px solid var(--border, rgba(255, 255, 255, 0.08));
  border-radius: 14px;
  background: var(--surface-1, rgba(255, 255, 255, 0.02));
}

.card h2 {
  font-size: 16px;
  margin: 0 0 4px;
}

.card-head {
  display: flex;
  gap: 14px;
  align-items: center;
  margin-bottom: 18px;
}

.card-head strong {
  font-size: 15px;
}

.avatar {
  width: 46px;
  height: 46px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  background: linear-gradient(135deg, #8b5cf6, #d6ff3f);
  color: #14121a;
  font-weight: 700;
  font-size: 18px;
}

.field {
  display: grid;
  grid-template-columns: 88px 1fr;
  align-items: center;
  gap: 12px;
  margin-top: 12px;
}

.field > span {
  color: var(--muted, #9aa0aa);
  font-size: 13px;
}

.actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 18px;
}

.muted {
  color: var(--muted, #9aa0aa);
  margin: 4px 0 0;
  font-size: 13px;
}

.hint {
  margin: 8px 0 0;
  color: var(--muted, #9aa0aa);
  font-size: 12.5px;
}
</style>
