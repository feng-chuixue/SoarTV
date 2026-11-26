<template>
  <div class="login-page">
    <div class="brand-side">
      <div class="brand-mark">
        <svg viewBox="0 0 64 64" width="46" height="46">
          <path d="M14 44 L32 16 L50 44 Z" fill="none" stroke="#8b5cf6" stroke-width="4" stroke-linejoin="round" />
          <circle cx="32" cy="48" r="4" fill="#d6ff3f" />
        </svg>
        <span>SoarTV</span>
      </div>
      <h1>在画布上，<br />把创意连成片子。</h1>
      <p>
        节点连线的无限画布，文本、图片、视频、音频统一编排。<br />
        模型渠道自由配置，素材与任务留在自己的工作区。
      </p>
      <ul>
        <li><i></i>无限画布 · 节点与连线表达创作关系</li>
        <li><i></i>多模型渠道 · OpenAI 兼容协议直连</li>
        <li><i></i>任务队列 · 生成结果自动入库</li>
      </ul>
    </div>

    <div class="form-side">
      <div class="form-card">
        <div class="tabs">
          <button :class="{ active: mode === 'login' }" @click="mode = 'login'">登录</button>
          <button :class="{ active: mode === 'register' }" @click="mode = 'register'">注册</button>
        </div>

        <el-form :model="form" label-position="top" @submit.prevent="submit">
          <el-form-item label="用户名">
            <el-input v-model="form.username" placeholder="3-32 位字母、数字或下划线" size="large" />
          </el-form-item>
          <el-form-item v-if="mode === 'register'" label="昵称（可选）">
            <el-input v-model="form.nickname" placeholder="展示名称" size="large" />
          </el-form-item>
          <el-form-item label="密码">
            <el-input
              v-model="form.password"
              type="password"
              show-password
              placeholder="至少 8 位"
              size="large"
              @keyup.enter="submit"
            />
          </el-form-item>

          <p v-if="error" class="error">{{ error }}</p>

          <button class="btn-primary submit" type="button" :disabled="loading" @click="submit">
            {{ loading ? '处理中…' : mode === 'login' ? '登录' : '创建账号' }}
          </button>
        </el-form>

        <p class="hint">
          初始管理员：<code>admin</code> / <code>Admin@123456</code>（首次启动自动创建）
        </p>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { apiErrorMessage } from '@/api/http'

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

const mode = ref<'login' | 'register'>('login')
const loading = ref(false)
const error = ref('')
const form = reactive({ username: '', password: '', nickname: '' })

async function submit() {
  error.value = ''
  if (!form.username || !form.password) {
    error.value = '请填写用户名与密码'
    return
  }
  loading.value = true
  try {
    if (mode.value === 'login') {
      await auth.login(form.username.trim(), form.password)
    } else {
      await auth.register(form.username.trim(), form.password, form.nickname.trim() || undefined)
    }
    const redirect = (route.query.redirect as string) || '/'
    await router.replace(redirect)
  } catch (e) {
    error.value = apiErrorMessage(e)
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login-page {
  display: grid;
  grid-template-columns: 1.05fr 0.95fr;
  height: 100%;
  background: radial-gradient(circle at 15% 15%, rgba(139, 92, 246, 0.16), transparent 55%),
    radial-gradient(circle at 85% 85%, rgba(214, 255, 63, 0.06), transparent 50%), var(--bg);
}

.brand-side {
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 26px;
  padding: 0 8vw;
}

.brand-mark {
  display: flex;
  align-items: center;
  gap: 12px;
  font-size: 20px;
  font-weight: 700;
  letter-spacing: 0.04em;
}

.brand-side h1 {
  font-size: 40px;
  line-height: 1.25;
  letter-spacing: -0.02em;
}

.brand-side p {
  color: var(--muted);
  line-height: 1.9;
}

.brand-side ul {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 0;
  margin: 6px 0 0;
  list-style: none;
  color: #b9bfca;
  font-size: 13.5px;
}

.brand-side li {
  display: flex;
  align-items: center;
  gap: 10px;
}

.brand-side li i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--lime);
  box-shadow: 0 0 10px rgba(214, 255, 63, 0.6);
}

.form-side {
  display: flex;
  align-items: center;
  justify-content: center;
  border-left: 1px solid rgba(39, 43, 52, 0.6);
}

.form-card {
  width: 380px;
  padding: 34px;
  border-radius: 20px;
  border: 1px solid var(--border);
  background: rgba(20, 22, 27, 0.82);
  backdrop-filter: blur(18px);
  box-shadow: 0 30px 80px rgba(0, 0, 0, 0.45);
}

.tabs {
  display: flex;
  gap: 6px;
  margin-bottom: 22px;
  padding: 4px;
  border-radius: 11px;
  background: var(--surface-2);
}

.tabs button {
  flex: 1;
  height: 34px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--muted);
  font-size: 14px;
  cursor: pointer;
}

.tabs button.active {
  background: var(--surface-3);
  color: var(--text);
  font-weight: 600;
}

.submit {
  width: 100%;
  height: 44px;
  margin-top: 4px;
  justify-content: center;
}

.error {
  margin-bottom: 12px;
  color: var(--danger);
  font-size: 13px;
}

.hint {
  margin-top: 18px;
  color: var(--muted);
  font-size: 12px;
  line-height: 1.7;
}

.hint code {
  padding: 2px 5px;
  border-radius: 4px;
  background: var(--surface-3);
}

@media (max-width: 900px) {
  .login-page {
    grid-template-columns: 1fr;
  }
  .brand-side {
    display: none;
  }
  .form-side {
    border-left: none;
  }
}
</style>
