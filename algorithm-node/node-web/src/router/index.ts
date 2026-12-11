import { createRouter, createWebHistory } from 'vue-router'
import { setUnauthorizedHandler } from '../api/client'
import { clearSessionState, ensureSessionReady, sessionState } from '../session/state'

export const router = createRouter({
  history: createWebHistory('/node/'),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('../features/auth/LoginPage.vue'),
      meta: { standalone: true, title: '登录' },
    },
    {
      path: '/',
      name: 'resources',
      component: () => import('../features/resources/ResourcesPage.vue'),
      meta: { title: '资源总览', breadcrumbs: ['资源总览'] },
    },
    {
      path: '/tasks',
      name: 'tasks',
      component: () => import('../features/tasks/TasksPage.vue'),
      meta: { title: '节点任务', breadcrumbs: ['节点管理', '节点任务'] },
    },
    {
      path: '/events',
      name: 'events',
      component: () => import('../features/events/EventsPage.vue'),
      meta: { title: '告警记录', breadcrumbs: ['节点管理', '告警记录'] },
    },
    {
      path: '/registry',
      name: 'registry',
      component: () => import('../features/nodes/RegistryPage.vue'),
      meta: { title: '平台接入', breadcrumbs: ['节点管理', '平台接入'] },
    },
    {
      path: '/history',
      name: 'history',
      component: () => import('../features/nodes/HistoryPage.vue'),
      meta: { title: '任务记录', breadcrumbs: ['节点管理', '任务记录'] },
    },
    {
      path: '/environment',
      name: 'environment',
      component: () => import('../features/environment/EnvironmentPage.vue'),
      meta: { title: '环境配置', breadcrumbs: ['系统管理', '环境配置'] },
    },
    {
      path: '/logs',
      name: 'logs',
      component: () => import('../features/logs/LogsPage.vue'),
      meta: { title: '运行日志', breadcrumbs: ['系统管理', '运行日志'] },
    },
    {
      path: '/accounts',
      name: 'accounts',
      component: () => import('../features/accounts/AccountsPage.vue'),
      meta: { title: '账号管理', breadcrumbs: ['系统管理', '账号管理'], requiresAdmin: true },
    },
    {
      path: '/:pathMatch(.*)*',
      redirect: '/',
    },
  ],
})

setUnauthorizedHandler(() => {
  clearSessionState()
  const current = router.currentRoute.value
  if (current.path !== '/login') {
    void router.replace({ path: '/login', query: { next: current.fullPath } })
  }
})

router.beforeEach(async (to) => {
  try {
    await ensureSessionReady()
  } catch {
    if (to.path !== '/login') return '/login'
    return true
  }

  if (to.path === '/login') {
    if (sessionState.authenticated) {
      const next =
        typeof to.query.next === 'string' &&
        to.query.next.startsWith('/') &&
        !to.query.next.startsWith('//')
          ? to.query.next
          : '/'
      return next === '/login' ? '/' : next
    }
    return true
  }

  if (!sessionState.authenticated) {
    return { path: '/login', query: { next: to.fullPath } }
  }

  if (to.meta.requiresAdmin && !sessionState.user?.isSuperuser) {
    return '/'
  }

  return true
})

router.afterEach((to) => {
  const title = typeof to.meta.title === 'string' ? to.meta.title : '节点控制台'
  document.title = `${title} · StreamFusion 节点控制台`
})
