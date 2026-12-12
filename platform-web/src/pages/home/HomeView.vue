<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import type { RouteLocationRaw } from 'vue-router'
import {
  ArrowRight,
  VideoCamera,
  Camera,
  Picture,
  Monitor,
  User,
  List,
  Warning,
  Tickets,
} from '@element-plus/icons-vue'
import { ElButton, ElCard } from 'element-plus'
import { getHomeSummary } from '../../features/home/api/api'
import type { HomeSummary } from '../../features/home/api/types'
import RequestError from '../../components/feedback/RequestError.vue'
import PageHeader from '../../components/ui/PageHeader.vue'
import { usePageScope } from '../../composables/usePageScope'
import { findMenuPagePath } from '../../router/menuPath'
import { formatDateTime } from '../../utils/dateTime'
import { sessionState } from '../../session/state'

defineOptions({ name: 'HomeView' })

const router = useRouter()
const page = (component: string) =>
  computed(() => findMenuPagePath(sessionState.me?.routes ?? [], component, undefined, true))

const cameras = page('/camera/Manage')
const preview = page('/preview/Center')
const cameraStatus = page('/camera/Status')
const results = page('/algorithm/Results')
const algoTasks = page('/algorithm/Tasks')
const overview = page('/monitor/Overview')
const server = page('/monitor/Server')
const onlineUsers = page('/monitor/OnlineUsers')
const audit = page('/monitor/Audit')

const platformTarget = computed<string | null>(() => overview.value ?? server.value ?? null)

const shortcuts = computed(() =>
  [
    {
      title: '查看实时画面',
      desc: '切换画面、截图',
      path: preview.value,
      icon: VideoCamera,
    },
    { title: '查询识别结果', desc: '按相机或时间查找', path: results.value, icon: Picture },
    {
      title: '查看异常相机',
      desc: '上次连接有异常',
      path: cameraStatus.value && { path: cameraStatus.value, query: { observation: 'FAILED' } },
      icon: Warning,
    },
    { title: '任务管理', desc: '查看任务运行状态', path: algoTasks.value, icon: List },
    { title: '相机管理', desc: '添加相机与分组', path: cameras.value, icon: Camera },
    { title: '监控总览', desc: '查看平台运行情况', path: overview.value, icon: Monitor },
    { title: '在线用户', desc: '查看已登录账号', path: onlineUsers.value, icon: User },
    { title: '操作记录', desc: '查操作人和时间', path: audit.value, icon: Tickets },
  ].flatMap((item) => (item.path ? [{ ...item, path: item.path }] : [])),
)

const captureScope = usePageScope()
const loading = ref(false)
const checkedAt = ref('')
const platformUp = ref<boolean | null>(null)
const summaryError = ref<unknown>(null)
const summary = ref<HomeSummary | null>(null)
let revision = 0

function navigate(target: RouteLocationRaw | null): void {
  if (!target) return
  void router.push(target)
}

async function refresh(): Promise<void> {
  const active = captureScope()
  const current = ++revision
  loading.value = true
  summaryError.value = null
  try {
    const data = await getHomeSummary()
    if (!active() || current !== revision) return
    summary.value = data
    platformUp.value = data.platform.status === 'UP'
    checkedAt.value = formatDateTime(data.checkedAt)
  } catch (error) {
    if (!active() || current !== revision) return
    summary.value = null
    platformUp.value = null
    summaryError.value = error
    checkedAt.value = ''
  } finally {
    if (active() && current === revision) {
      loading.value = false
    }
  }
}

onMounted(refresh)
watch(
  () => sessionState.epoch,
  () => {
    summary.value = null
    summaryError.value = null
    platformUp.value = null
    checkedAt.value = ''
    // A signed-out page must not issue another 401 while navigating to login.
    if (sessionState.me) void refresh()
  },
)
</script>

<template>
  <main class="content-page home-dashboard">
    <PageHeader title="视频工作台" :card="false" heading-tag="h1">
      <template #actions>
        <ElButton :loading="loading" @click="refresh">刷新</ElButton>
      </template>
    </PageHeader>

    <section v-if="shortcuts.length" class="home-shortcuts" aria-label="常用入口">
      <h2 class="section-heading">常用入口</h2>
      <div :class="['shortcut-grid', { 'single-entry': shortcuts.length === 1 }]">
        <RouterLink
          v-for="item in shortcuts"
          :key="item.title"
          :to="item.path"
          class="sf-card shortcut-card"
        >
          <span class="shortcut-icon"><component :is="item.icon" aria-hidden="true" /></span>
          <span class="shortcut-copy"
            ><span class="shortcut-card__title">{{ item.title }}</span>
            <span class="shortcut-card__desc">{{ item.desc }}</span></span
          ><ArrowRight class="shortcut-arrow" aria-hidden="true" />
        </RouterLink>
      </div>
    </section>

    <h2 class="section-heading">运行概况</h2>
    <RequestError v-if="summaryError" :error="summaryError" action="加载运行概况" />

    <section v-if="!summaryError" class="home-metrics" aria-label="视频运行概况">
      <ElCard
        v-if="cameras || preview || summary?.camera.authorized"
        shadow="never"
        class="home-metric"
        :class="{ 'is-clickable': !!cameras }"
        :role="cameras ? 'link' : undefined"
        :tabindex="cameras ? 0 : undefined"
        @click="navigate(cameras)"
        @keydown.enter.prevent="navigate(cameras)"
      >
        <h2>可见相机</h2>
        <p class="home-value">
          {{
            summary?.camera.status === 'READY' && summary.camera.data
              ? `${summary.camera.data.visibleDevices} 台`
              : summary?.camera.status === 'UNAVAILABLE'
                ? '读取失败'
                : loading
                  ? '正在读取'
                  : '未读取'
          }}
        </p>
        <RouterLink v-if="cameras" :to="cameras" @click.stop>管理相机 →</RouterLink>
      </ElCard>

      <ElCard
        v-if="preview || summary?.preview.authorized"
        shadow="never"
        class="home-metric"
        :class="{ 'is-clickable': !!preview }"
        :role="preview ? 'link' : undefined"
        :tabindex="preview ? 0 : undefined"
        @click="navigate(preview)"
        @keydown.enter.prevent="navigate(preview)"
      >
        <h2>全站预览占用</h2>
        <p class="home-value">
          {{
            summary?.preview.status === 'READY' && summary.preview.data
              ? `${summary.preview.data.occupiedSessions} / ${summary.preview.data.maxSessions}`
              : summary?.preview.status === 'UNAVAILABLE'
                ? '读取失败'
                : loading
                  ? '…'
                  : '未读取'
          }}
        </p>
        <RouterLink v-if="preview" :to="preview" @click.stop>打开预览中心 →</RouterLink>
      </ElCard>

      <ElCard
        v-if="cameraStatus && summary?.camera.authorized"
        shadow="never"
        class="home-metric is-clickable"
        role="link"
        tabindex="0"
        @click="navigate({ path: cameraStatus, query: { observation: 'FAILED' } })"
        @keydown.enter.prevent="navigate({ path: cameraStatus, query: { observation: 'FAILED' } })"
      >
        <h2>上次连接检查异常</h2>
        <p
          class="home-value"
          :class="{ 'is-danger': (summary.camera.data?.controlFailedChannels ?? 0) > 0 }"
        >
          {{
            summary.camera.status === 'READY' && summary.camera.data
              ? summary.camera.data.controlFailedChannels
              : summary.camera.status === 'UNAVAILABLE'
                ? '读取失败'
                : loading
                  ? '…'
                  : '未读取'
          }}
        </p>
      </ElCard>

      <ElCard
        v-if="summary?.onlineUsers.authorized"
        shadow="never"
        class="home-metric"
        :class="{ 'is-clickable': !!onlineUsers }"
        :role="onlineUsers ? 'link' : undefined"
        :tabindex="onlineUsers ? 0 : undefined"
        @click="navigate(onlineUsers)"
        @keydown.enter.prevent="navigate(onlineUsers)"
      >
        <h2>当前在线用户</h2>
        <p class="home-value">
          {{
            summary.onlineUsers.status === 'READY' && summary.onlineUsers.data
              ? `${summary.onlineUsers.data.onlineCount} 人`
              : summary.onlineUsers.status === 'UNAVAILABLE'
                ? '读取失败'
                : loading
                  ? '…'
                  : '未读取'
          }}
        </p>
        <RouterLink v-if="onlineUsers" :to="onlineUsers" @click.stop>查看在线用户 →</RouterLink>
      </ElCard>

      <ElCard
        shadow="never"
        class="home-metric"
        :class="{ 'is-clickable': !!platformTarget }"
        :role="platformTarget ? 'link' : undefined"
        :tabindex="platformTarget ? 0 : undefined"
        @click="navigate(platformTarget)"
        @keydown.enter.prevent="navigate(platformTarget)"
      >
        <h2>平台服务连接</h2>
        <p
          class="home-value"
          :class="{ 'is-success': platformUp === true, 'is-danger': platformUp === false }"
        >
          {{ platformUp === null ? '检查中' : platformUp ? '正常' : '异常' }}
        </p>
        <div class="platform-foot">
          <p v-if="checkedAt" class="check-time">{{ checkedAt }}</p>
          <RouterLink v-if="platformTarget" :to="platformTarget" @click.stop>
            {{ overview ? '监控总览 →' : '主机与运行环境 →' }}
          </RouterLink>
        </div>
      </ElCard>
    </section>
  </main>
</template>

<style scoped>
.home-dashboard {
  display: grid;
  gap: var(--sf-space-md);
  align-content: start;
}
.home-metrics {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 220px), 1fr));
  gap: var(--sf-space-md);
}
.home-metric {
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-lg);
  box-shadow: var(--sf-shadow-xs);
  transition:
    border-color 0.15s ease,
    box-shadow 0.15s ease,
    transform 0.15s ease;
}
.home-metric.is-clickable {
  cursor: pointer;
}
.home-metric:hover {
  border-color: var(--sf-border-strong);
  box-shadow: var(--sf-shadow-sm);
}
.home-metric.is-clickable:hover {
  border-color: var(--sf-primary-border);
  transform: translateY(-1px);
}
.home-metric :deep(.el-card__body) {
  padding: 18px 20px;
}
.home-metric h2 {
  margin: 0;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
  font-weight: 500;
}
.home-value {
  margin: 10px 0 12px;
  color: var(--sf-text-primary);
  font-size: var(--sf-fs-kpi);
  font-weight: 700;
  line-height: 1.25;
  font-variant-numeric: tabular-nums;
}
.home-value.is-success {
  color: var(--sf-success);
}
.home-value.is-danger {
  color: var(--sf-danger);
}
.home-metric a {
  color: var(--sf-primary);
  font-size: var(--sf-fs-sub);
  font-weight: 500;
}
.home-metric a:hover {
  color: var(--sf-primary-active);
  text-decoration: underline;
}
.platform-foot {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.check-time {
  color: var(--sf-text-secondary);
  margin: 0;
  font-size: var(--sf-fs-caption);
  font-variant-numeric: tabular-nums;
}
.home-shortcuts {
  display: grid;
  gap: 12px;
}
.section-heading {
  margin: 0;
  font-size: var(--sf-fs-section);
  font-weight: 600;
  color: var(--sf-text-primary);
}
.shortcut-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 206px), 1fr));
  gap: 12px;
}
.shortcut-card {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 16px 12px;
  min-height: 96px;
  transition:
    border-color 0.15s ease,
    box-shadow 0.15s ease;
}
.shortcut-copy {
  display: grid;
  gap: 6px;
  flex: 1;
}
.shortcut-icon {
  display: grid;
  place-items: center;
  background: var(--sf-primary-soft);
  color: var(--sf-primary-active);
  width: 38px;
  height: 38px;
  flex: none;
  border-radius: var(--sf-radius-md);
}
.shortcut-icon svg {
  width: 22px;
  height: 22px;
}
.shortcut-arrow {
  width: 16px;
  height: 16px;
  color: var(--sf-text-secondary);
  flex: none;
}
.single-entry .shortcut-card {
  border-color: var(--sf-primary-border);
  background: var(--sf-primary-soft);
}
.single-entry .shortcut-icon {
  background: var(--sf-primary);
  color: #fff;
}
.shortcut-card:focus-visible,
.shortcut-card:hover {
  border-color: var(--sf-primary-border);
  box-shadow: var(--sf-shadow-sm);
}
.shortcut-card__title {
  font-size: var(--sf-fs-body);
  font-weight: 600;
  color: var(--sf-text-primary);
}
.shortcut-card__desc {
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-sub);
  line-height: 1.5;
  text-wrap: balance;
}
</style>
