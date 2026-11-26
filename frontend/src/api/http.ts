import axios, { AxiosError, type InternalAxiosRequestConfig } from 'axios'
import type { ApiEnvelope, SessionView } from './types'

const http = axios.create({
  baseURL: '/api',
  withCredentials: true,
  timeout: 60000
})

let accessToken: string | null = null
let refreshPromise: Promise<string | null> | null = null
let unauthorizedHandler: (() => void) | null = null

export function setAccessToken(token: string | null) {
  accessToken = token
}

export function getAccessToken() {
  return accessToken
}

export function onUnauthorized(handler: () => void) {
  unauthorizedHandler = handler
}

http.interceptors.request.use((config) => {
  if (accessToken) {
    config.headers.Authorization = `Bearer ${accessToken}`
  }
  return config
})

http.interceptors.response.use(
  (response) => response,
  async (error: AxiosError) => {
    const config = error.config as (InternalAxiosRequestConfig & { _retry?: boolean }) | undefined
    const status = error.response?.status
    const url = config?.url ?? ''
    const shouldRefresh =
      status === 401 &&
      config &&
      !config._retry &&
      !url.includes('/auth/refresh') &&
      !url.includes('/auth/login') &&
      !url.includes('/auth/register')

    if (shouldRefresh) {
      config._retry = true
      const token = await refreshSession()
      if (token) {
        config.headers.Authorization = `Bearer ${token}`
        return http(config)
      }
      unauthorizedHandler?.()
    }
    return Promise.reject(error)
  }
)

async function refreshSession(): Promise<string | null> {
  if (!refreshPromise) {
    refreshPromise = axios
      .post<ApiEnvelope<SessionView>>('/api/auth/refresh', null, { withCredentials: true })
      .then((res) => {
        const token = res.data.data.accessToken
        setAccessToken(token)
        return token
      })
      .catch(() => {
        setAccessToken(null)
        return null
      })
      .finally(() => {
        refreshPromise = null
      })
  }
  return refreshPromise
}

export function apiErrorMessage(error: unknown): string {
  if (axios.isAxiosError(error)) {
    const payload = error.response?.data as ApiEnvelope<unknown> | undefined
    if (payload?.message) {
      return payload.message
    }
    if (error.code === 'ERR_NETWORK') {
      return '网络连接失败，请确认后端服务是否已启动'
    }
    return error.message
  }
  return error instanceof Error ? error.message : '未知错误'
}

/** HTTP 状态码（401/403/409 这类需要分支处理的场景用）。 */
export function apiErrorStatus(error: unknown): number | undefined {
  return axios.isAxiosError(error) ? error.response?.status : undefined
}

export default http
