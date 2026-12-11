<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  ElAlert,
  ElButton,
  ElEmpty,
  ElImageViewer,
  ElInput,
  ElOption,
  ElPagination,
  ElRadioButton,
  ElRadioGroup,
  ElSelect,
  ElTable,
  ElTableColumn,
  ElTag,
  vLoading,
} from 'element-plus'
import { Refresh, Search } from '@element-plus/icons-vue'
import { errorText, requestJson } from '../../api/client'
import { scenarioLabel } from '../tasks/localTypes'
import EventDetailDrawer from './EventDetailDrawer.vue'
import {
  IMAGE_STORAGE_STATE,
  imageStateText,
  platformStateLabel,
  platformStateTone,
  type EventImageMeta,
  type EventRecordItem,
  type EventsPayload,
} from './eventStates'

const data = ref<EventsPayload | null>(null)
const source = ref<'ALL' | 'LOCAL' | 'PLATFORM'>('ALL')
const scenario = ref('')
const taskQuery = ref('')
const appliedTaskQuery = ref('')
const page = ref(1)
const pageSize = ref(20)
const pageSizes = [20, 50, 100]
const loading = ref(false)
const retryingImageId = ref<string | null>(null)
const retryingAll = ref(false)
const error = ref('')
const actionNotice = ref<{ tone: 'success' | 'warning' | 'error'; text: string } | null>(null)
const selected = ref<EventRecordItem | null>(null)
const previewUrl = ref<string | null>(null)
let seq = 0

interface SingleRetryResponse {
  succeeded: boolean
  alreadyVerified: boolean
  image: EventImageMeta | null
  error: string | null
}

interface BatchRetryResponse {
  attempted: number
  verified: number
  failed: number
  skippedMissing: number
  lastError: string | null
}

const hasFailedImages = computed(() =>
  (data.value?.items ?? []).some(
    (item) =>
      item.annotatedImage?.storageState === IMAGE_STORAGE_STATE.FAILED ||
      item.rawImage?.storageState === IMAGE_STORAGE_STATE.FAILED,
  ),
)

function taskSubtitle(row: EventRecordItem): string {
  const parts: string[] = []
  const device = row.deviceName?.trim() || ''
  const camera = row.cameraName?.trim() || ''
  if (device && device !== row.taskName) {
    parts.push(device)
  }
  if (camera && camera !== row.taskName && camera !== device) {
    parts.push(camera)
  }
  return parts.join(' / ')
}

function searchTask() {
  appliedTaskQuery.value = taskQuery.value.trim()
  void load(1)
}

async function load(targetPage = page.value, targetSize = pageSize.value): Promise<void> {
  const token = ++seq
  loading.value = true
  error.value = ''
  try {
    const res = await requestJson<EventsPayload>('/node/api/events/', {
      params: {
        source: source.value,
        scenario: scenario.value || undefined,
        taskId: appliedTaskQuery.value || undefined,
        page: targetPage,
        pageSize: targetSize,
      },
    })
    if (token !== seq) return
    data.value = res
    page.value = res.page
    pageSize.value = res.pageSize
    if (selected.value) {
      const updated = res.items.find((it) => it.eventId === selected.value?.eventId)
      if (updated) selected.value = updated
    }
  } catch (err) {
    if (token !== seq) return
    error.value = errorText(err, '读取告警记录失败')
  } finally {
    if (token === seq) loading.value = false
  }
}

async function retrySingleImage(imageId: string): Promise<void> {
  retryingImageId.value = imageId
  actionNotice.value = null
  try {
    const res = await requestJson<SingleRetryResponse>(`/node/api/events/images/${imageId}/retry/`, {
      method: 'POST',
    })
    if (res.succeeded) {
      actionNotice.value = {
        tone: 'success',
        text: res.alreadyVerified ? '图片已归档至 SeaweedFS。' : '图片已重新上传并校验归档成功。',
      }
    } else {
      const detail = res.error ? `（${res.error}）` : ''
      actionNotice.value = {
        tone: 'error',
        text: `重新上传失败${detail}。如返回 403，请先核对 .env 中的 S3 密钥并重启 node-agent。`,
      }
    }
    await load(page.value)
  } catch (err) {
    actionNotice.value = {
      tone: 'error',
      text: errorText(err, '重试上传失败'),
    }
  } finally {
    retryingImageId.value = null
  }
}

async function retryAllFailed(): Promise<void> {
  retryingAll.value = true
  actionNotice.value = null
  try {
    const res = await requestJson<BatchRetryResponse>('/node/api/events/images/retry-failed/', {
      method: 'POST',
    })
    if (res.attempted === 0 && res.skippedMissing === 0) {
      actionNotice.value = { tone: 'success', text: '当前没有处于上传失败状态的图片。' }
    } else if (res.failed === 0 && res.skippedMissing === 0) {
      actionNotice.value = { tone: 'success', text: `已成功归档 ${res.verified} 张图片。` }
    } else {
      const errHint = res.lastError ? `；最近错误：${res.lastError}` : ''
      actionNotice.value = {
        tone: res.verified > 0 ? 'warning' : 'error',
        text: `重试完成：成功 ${res.verified}，失败 ${res.failed}，缺失暂存 ${res.skippedMissing}${errHint}`,
      }
    }
    await load(page.value)
  } catch (err) {
    actionNotice.value = {
      tone: 'error',
      text: errorText(err, '批量重试失败'),
    }
  } finally {
    retryingAll.value = false
  }
}

onMounted(() => void load(1))
</script>

<template>
  <div class="content-page">
    <div class="sf-toolbar-card">
      <div class="sf-toolbar-group">
        <span class="sf-section-title">告警记录</span>
        <span v-if="data" class="sf-count-pill">共 {{ data.total }} 条</span>
        <ElRadioGroup v-model="source" size="small" @change="load(1)">
          <ElRadioButton value="ALL">全部</ElRadioButton>
          <ElRadioButton value="LOCAL">本地任务</ElRadioButton>
          <ElRadioButton value="PLATFORM">平台任务</ElRadioButton>
        </ElRadioGroup>
        <ElSelect
          v-model="scenario"
          clearable
          size="small"
          placeholder="全部场景"
          style="width: 170px"
          @change="load(1)"
        >
          <ElOption
            v-for="sc in data?.scenarios ?? []"
            :key="sc"
            :label="scenarioLabel(sc)"
            :value="sc"
          />
        </ElSelect>
        <ElInput
          v-model="taskQuery"
          clearable
          size="small"
          placeholder="按任务/相机名称筛选"
          style="width: 190px"
          @keyup.enter="searchTask"
          @clear="searchTask"
        >
          <template #append>
            <ElButton :icon="Search" @click="searchTask" />
          </template>
        </ElInput>
      </div>
      <div class="sf-toolbar-group">
        <ElButton
          v-if="hasFailedImages"
          size="small"
          type="warning"
          plain
          :loading="retryingAll"
          @click="retryAllFailed"
        >
          重试失败图片
        </ElButton>
        <ElButton size="small" :icon="Refresh" :loading="loading" @click="load()">刷新</ElButton>
      </div>
    </div>

    <ElAlert v-if="error" :title="error" type="error" show-icon :closable="false" />
    <ElAlert
      v-if="actionNotice"
      :title="actionNotice.text"
      :type="actionNotice.tone"
      show-icon
      @close="actionNotice = null"
    />

    <section class="sf-card">
      <ElTable
        v-loading="loading"
        :data="data?.items ?? []"
        border
        row-key="eventId"
        max-height="max(280px, calc(100dvh - 290px))"
        style="width: 100%"
      >
        <template #empty>
          <ElEmpty :image-size="64" description="暂无节点告警事件记录" />
        </template>
        <ElTableColumn label="触发时间" width="166">
          <template #default="{ row }">
            <span class="sf-mono">{{ (row as EventRecordItem).observedAt }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="来源" width="84" align="center">
          <template #default="{ row }">
            <ElTag
              size="small"
              :type="(row as EventRecordItem).sourceType === 'LOCAL' ? 'success' : 'info'"
              effect="plain"
            >
              {{ (row as EventRecordItem).sourceType === 'LOCAL' ? '本地' : '平台' }}
            </ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn label="任务 / 相机" min-width="210" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="cell-stack">
              <span class="cell-primary">{{ (row as EventRecordItem).taskName }}</span>
              <span v-if="taskSubtitle(row as EventRecordItem)" class="cell-sub">
                {{ taskSubtitle(row as EventRecordItem) }}
              </span>
            </div>
          </template>
        </ElTableColumn>
        <ElTableColumn label="场景 / 原因" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="cell-stack">
              <span>{{ scenarioLabel((row as EventRecordItem).scenarioCode) }}</span>
              <span v-if="(row as EventRecordItem).reasonCode" class="cell-sub sf-mono">
                {{ (row as EventRecordItem).reasonCode }}
              </span>
            </div>
          </template>
        </ElTableColumn>
        <ElTableColumn label="置信度" width="88" align="center">
          <template #default="{ row }">
            <span class="sf-mono">{{ ((row as EventRecordItem).confidence * 100).toFixed(1) }}%</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="标注图" width="134" align="center">
          <template #default="{ row }">
            <div class="img-cell-stack">
              <img
                v-if="(row as EventRecordItem).annotatedImage?.available && (row as EventRecordItem).annotatedImage?.url"
                :src="(row as EventRecordItem).annotatedImage!.url!"
                alt="标注图"
                title="点击放大查看"
                class="thumb-img"
                @click="previewUrl = (row as EventRecordItem).annotatedImage!.url!"
              />
              <ElTag
                v-if="(row as EventRecordItem).annotatedImage?.storageState === 'FAILED'"
                size="small"
                type="danger"
                effect="plain"
              >
                上传失败
              </ElTag>
              <ElTag
                v-else-if="!(row as EventRecordItem).annotatedImage?.available"
                size="small"
                type="info"
                effect="plain"
              >
                {{ imageStateText((row as EventRecordItem).annotatedImage, (row as EventRecordItem).saveAnnotatedImage) }}
              </ElTag>
              <ElButton
                v-if="(row as EventRecordItem).annotatedImage?.storageState === 'FAILED'"
                link
                type="primary"
                size="small"
                :loading="retryingImageId === (row as EventRecordItem).annotatedImage?.imageId"
                @click.stop="retrySingleImage((row as EventRecordItem).annotatedImage!.imageId)"
              >
                重试上传
              </ElButton>
            </div>
          </template>
        </ElTableColumn>
        <ElTableColumn label="归档状态" width="114" align="center">
          <template #default="{ row }">
            <ElTag
              size="small"
              :type="platformStateTone((row as EventRecordItem).platformState)"
              effect="plain"
            >
              {{ platformStateLabel((row as EventRecordItem).platformState) }}
            </ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn label="操作" width="100" fixed="right" align="center">
          <template #default="{ row }">
            <ElButton link type="primary" @click="selected = row as EventRecordItem">
              查看详情
            </ElButton>
          </template>
        </ElTableColumn>
      </ElTable>

      <ElPagination
        v-if="data"
        class="sf-pager-row"
        size="small"
        layout="total, sizes, prev, pager, next, jumper"
        :current-page="page"
        :page-size="pageSize"
        :page-sizes="pageSizes"
        :total="data.total"
        :disabled="loading"
        @update:current-page="(next) => load(next)"
        @update:page-size="(next) => load(1, next)"
      />
    </section>

    <EventDetailDrawer
      :item="selected"
      :can-view-raw="Boolean(data?.canViewRaw)"
      :retrying-image-id="retryingImageId"
      @close="selected = null"
      @retry-image="retrySingleImage"
    />

    <ElImageViewer
      v-if="previewUrl"
      :url-list="[previewUrl]"
      teleported
      hide-on-click-modal
      @close="previewUrl = null"
    />
  </div>
</template>

<style scoped>
.sf-pager-row {
  flex-wrap: wrap;
}

.cell-stack {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  min-width: 0;
}

.cell-primary {
  font-weight: 500;
  color: var(--sf-text-primary);
}

.cell-sub {
  font-size: 12px;
  color: var(--sf-text-secondary);
}

.thumb-img {
  width: 72px;
  height: 42px;
  object-fit: cover;
  border-radius: 4px;
  border: 1px solid var(--sf-border);
  cursor: zoom-in;
  display: block;
  margin: 0 auto;
}

.img-cell-stack {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
}
</style>
