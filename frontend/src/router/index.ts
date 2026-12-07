import { createRouter, createWebHistory } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('@/pages/LoginPage.vue'),
      meta: { public: true }
    },
    {
      path: '/',
      component: () => import('@/layouts/MainLayout.vue'),
      children: [
        { path: '', name: 'home', component: () => import('@/pages/HomePage.vue') },
        { path: 'projects', name: 'projects', component: () => import('@/pages/ProjectsPage.vue') },
        { path: 'assets', name: 'assets', component: () => import('@/pages/AssetsPage.vue') },
        { path: 'skills', name: 'skills', component: () => import('@/pages/SkillsPage.vue') },
        { path: 'plugins', name: 'plugins', component: () => import('@/pages/PluginCenterPage.vue') },
        { path: 'settings', name: 'settings', component: () => import('@/pages/SettingsPage.vue') },
        { path: 'profile', name: 'profile', component: () => import('@/pages/ProfilePage.vue') },
        { path: 'jobs', name: 'jobs', component: () => import('@/pages/JobsPage.vue') },
        { path: 'models', redirect: { path: '/settings', query: { tab: 'channels' } } },
        {
          path: 'admin',
          name: 'admin',
          component: () => import('@/pages/AdminPage.vue'),
          meta: { admin: true }
        }
      ]
    },
    {
      path: '/canvas/:canvasId',
      name: 'canvas',
      component: () => import('@/pages/CanvasPage.vue')
    },
    // 剧集工作台：同一份画布数据，只是外面套步骤条 + 引导卡（docs/studio-workbench-plan.md）
    {
      path: '/studio/:canvasId',
      name: 'studio',
      component: () => import('@/pages/CanvasPage.vue')
    },
    { path: '/:pathMatch(.*)*', redirect: '/' }
  ]
})

// 刷新页面时 access token 只存在内存里，需要用 httpOnly refresh cookie 恢复会话。
// 守卫必须等这一步完成再判断登录态，否则会把已登录用户弹回登录页。
let bootstrapPromise: Promise<void> | null = null

router.beforeEach(async (to) => {
  const auth = useAuthStore()
  if (!auth.ready) {
    bootstrapPromise ??= auth.bootstrap()
    await bootstrapPromise
  }
  if (to.meta.public) {
    if (auth.user && to.name === 'login') {
      return { path: '/' }
    }
    return true
  }
  if (!auth.user) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  if (to.meta.admin && !auth.isAdmin()) {
    return { path: '/' }
  }
  return true
})

export default router
