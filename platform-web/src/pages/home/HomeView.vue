<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import type { RouteLocationRaw } from 'vue-router'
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
  computed(() => findMenuPagePath(sessionState.me?.routes ?? [], component))

const cameras = page('/camera/Manage')
const preview = page('/preview/Center')
const cameraStatus = page('/camera/Status')
const algoTasks = page('/algorithm/Tasks')
const overview = page('/monitor/Overview')
const server = page('/monitor/Server')
const onlineUsers = page('/monitor/OnlineUsers')
const audit = page('/monitor/Audit')

const platformTarget = computed<string | null>(() => overview.value ?? server.value ?? null)

const shortcuts = computed(() =>
  [
    { title: '预览中心', desc: '实时视频流预览与截图', path: preview.value },
    { title: '相机管理', desc: '设备接入与通道配置', path: cameras.value },
    { title: '算法任务', desc: '分析任务编排与运行状态', path: algoTasks.value },
    { title: '监控总览', desc: '主机资源与审计态势总览', path: overview.value },
    { title: '在线用户', desc: '活跃会话核查与强退控制', path: onlineUsers.value },
    { title: '操作记录', desc: '系统操作审计与 IP 封禁', path: audit.value },
  ].filter((item): item is { title: string; desc: string; path: string } => !!item.path),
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
    platformUp.value = false
    summaryError.value = error
    checkedAt.value = formatDateTime(new Date())
  } finally {
    if (active() && current === revision) {
      loading.value = false
    }
  }
}

onMounted(refresh)
watch(
  () => sessionState.epoch,
  () => void refresh(),
)
</script>

<template>
  <main class="content-page home-dashboard">
    <PageHeader title="视频工作台" :card="false" heading-tag="h1">
      <template #actions>
        <ElButton :loading="loading" @click="refresh">刷新</ElButton>
      </template>
    </PageHeader>

    <RequestError :error="summaryError" advice="请检查平台服务连接，或将请求标识提供给运维。" />

    <section class="home-metrics" aria-label="视频运行概况">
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
                : '…'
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
        <h2>预览会话占用</h2>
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
        <h2>连接检查异常设备</h2>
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
        <RouterLink :to="{ path: cameraStatus, query: { observation: 'FAILED' } }" @click.stop>
          查看异常设备 →
        </RouterLink>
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
        <h2>当前在线会话</h2>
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
            {{ overview ? '监控总览 →' : '节点管理 →' }}
          </RouterLink>
        </div>
      </ElCard>
    </section>

    <section v-if="shortcuts.length" class="home-shortcuts" aria-label="常用入口">
      <h2 class="section-heading">常用入口</h2>
      <div class="shortcut-grid">
        <RouterLink
          v-for="item in shortcuts"
          :key="item.path"
          :to="item.path"
          class="sf-card shortcut-card"
        >
          <span class="shortcut-card__title">{{ item.title }}</span>
          <span class="shortcut-card__desc">{{ item.desc }}</span>
        </RouterLink>
      </div>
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
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 210px), 1fr));
  gap: 12px;
}
.shortcut-card {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 14px 16px;
  transition:
    border-color 0.15s ease,
    box-shadow 0.15s ease;
}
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
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
}
</style>
