import { defineStore } from 'pinia'
import { ref } from 'vue'
import { authApi } from '@/api'
import { setAccessToken } from '@/api/http'
import type { UserView } from '@/api/types'

export const useAuthStore = defineStore('auth', () => {
  const user = ref<UserView | null>(null)
  const token = ref<string | null>(null)
  const ready = ref(false)

  function applySession(accessToken: string, profile: UserView) {
    token.value = accessToken
    user.value = profile
    setAccessToken(accessToken)
  }

  function applyProfile(profile: UserView) {
    user.value = profile
  }

  function clear() {
    token.value = null
    user.value = null
    setAccessToken(null)
  }

  async function bootstrap() {
    try {
      const session = await authApi.refresh()
      applySession(session.accessToken, session.user)
    } catch {
      clear()
    } finally {
      ready.value = true
    }
  }

  async function login(username: string, password: string) {
    const session = await authApi.login(username, password)
    applySession(session.accessToken, session.user)
    return session.user
  }

  async function register(username: string, password: string, nickname?: string) {
    const session = await authApi.register(username, password, nickname)
    applySession(session.accessToken, session.user)
    return session.user
  }

  async function logout() {
    try {
      await authApi.logout()
    } finally {
      clear()
    }
  }

  const isAdmin = () => user.value?.roles?.includes('ADMIN') ?? false

  return { user, token, ready, bootstrap, login, register, logout, clear, applyProfile, isAdmin }
})
