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
import { errorText, requestJson, requestJsonWithTrace, ApiError } from '../../api/client'
import ErrorDetails from '../../components/ErrorDetails.vue'
import { sessionState } from '../../session/state'
import { scenarioNameOnly } from '../tasks/localTypes'
import EventDetailDrawer from './EventDetailDrawer.vue'
import {
  IMAGE_STORAGE_STATE,
  imageStateText,
  platformStateLabel,
  platformStateTone,
  recordKind,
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
let lastQuery = { page: 1, size: 20 }
const retryingImageId = ref<string | null>(null)
const retryingAll = ref(false)
const error = ref('')
const requestError = ref<unknown>()
const actionError = ref<{
  error?: unknown
  traceId?: string | null
  time?: string
  subject: string
}>()
const lastUpdated = ref('')
const canRetry = computed(() => Boolean(sessionState.user?.isSuperuser))
const hasFilters = computed(
  () => source.value !== 'ALL' || scenario.value || appliedTaskQuery.value,
)
function clearFilters() {
  source.value = 'ALL'
  scenario.value = ''
  taskQuery.value = ''
  searchTask()
}
const actionNotice = ref<{ tone: 'success' | 'warning' | 'error'; text: string } | null>(null)
const selected = ref<EventRecordItem | null>(null)
const previewUrl = ref<string | null>(null)
let seq = 0

interface SingleRetryResponse {
  succeeded: boolean
  alreadyVerified: boolean
  image: EventImageMeta | null
}

interface BatchRetryResponse {
  attempted: number
  verified: number
  failed: number
  skippedMissing: number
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

function selectRecord(item: EventRecordItem | null) {
  actionNotice.value = null
  selected.value = item
}

function searchTask() {
  appliedTaskQuery.value = taskQuery.value.trim()
  void load(1)
}

async function load(targetPage = page.value, targetSize = pageSize.value): Promise<void> {
  const token = ++seq
  lastQuery = { page: targetPage, size: targetSize }
  loading.value = true
  error.value = ''
  requestError.value = undefined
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
    if (!Array.isArray(res?.items) || !Number.isInteger(res.total))
      throw new ApiError(200, 'INVALID_RESPONSE', '')
    data.value = res
    lastUpdated.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
    page.value = res.page
    pageSize.value = res.pageSize
    if (selected.value) {
      const updated = res.items.find((it) => it.eventId === selected.value?.eventId)
      if (updated) selected.value = updated
    }
  } catch (err) {
    if (token !== seq) return
    requestError.value = err
    error.value = data.value
      ? '更新失败，当前显示 ' + lastUpdated.value + ' 的查询结果。'
      : errorText(err, '暂时无法读取检测记录，请重新加载。')
  } finally {
    if (token === seq) loading.value = false
  }
}

async function retrySingleImage(imageId: string): Promise<void> {
  if (!canRetry.value || retryingAll.value || retryingImageId.value) return
  retryingImageId.value = imageId
  actionNotice.value = null
  actionError.value = undefined
  try {
    const { data: res, traceId } = await requestJsonWithTrace<SingleRetryResponse>(
      `/node/api/events/images/${imageId}/retry/`,
      {
        method: 'POST',
      },
    )
    if (res.succeeded) {
      actionNotice.value = {
        tone: 'success',
        text: res.alreadyVerified ? '图片已归档。' : '图片已重新上传并归档。',
      }
    } else {
      actionError.value = {
        traceId,
        time: new Date().toISOString(),
        subject: '上传图片 ' + imageId,
      }
      actionNotice.value =
        res.image?.storageState === IMAGE_STORAGE_STATE.STAGED
          ? { tone: 'warning', text: '图片等待上传，请稍后刷新查看。' }
          : { tone: 'error', text: '图片未能上传，请稍后重试。' }
    }
    await load(page.value)
  } catch (err) {
    actionError.value = { error: err, subject: '上传图片 ' + imageId }
    actionNotice.value = {
      tone: 'error',
      text: errorText(err, '未能确认上传结果，请刷新查看。', 'write'),
    }
  } finally {
    retryingImageId.value = null
  }
}

async function retryAllFailed(): Promise<void> {
  if (!canRetry.value || retryingAll.value || retryingImageId.value) return
  retryingAll.value = true
  actionNotice.value = null
  actionError.value = undefined
  try {
    const { data: res, traceId } = await requestJsonWithTrace<BatchRetryResponse>(
      '/node/api/events/images/retry-failed/',
      {
        method: 'POST',
      },
    )
    if (res.attempted === 0 && res.skippedMissing === 0) {
      actionNotice.value = { tone: 'success', text: '当前没有处于上传失败状态的图片。' }
    } else if (res.failed === 0 && res.skippedMissing === 0) {
      actionNotice.value = { tone: 'success', text: `已成功归档 ${res.verified} 张图片。` }
    } else {
      actionError.value = { traceId, time: new Date().toISOString(), subject: '批量上传图片' }
      actionNotice.value = {
        tone: res.verified > 0 ? 'warning' : 'error',
        text: `已归档 ${res.verified} 张，上传失败 ${res.failed} 张，找不到原文件 ${res.skippedMissing} 张。`,
      }
    }
    await load(page.value)
  } catch (err) {
    actionError.value = { error: err, subject: '批量上传图片' }
    actionNotice.value = {
      tone: 'error',
      text: errorText(err, '未能确认重试结果，请刷新查看。', 'write'),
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
          style="width: 150px"
          @change="load(1)"
        >
          <ElOption
            v-for="sc in data?.scenarios ?? []"
            :key="sc"
            :label="scenarioNameOnly(sc)"
            :value="sc"
          />
        </ElSelect>
        <ElInput
          v-model="taskQuery"
          clearable
          size="small"
          placeholder="任务名称或编号"
          style="width: 190px"
          @keyup.enter="searchTask"
          @clear="searchTask"
        >
          <template #append>
            <ElButton aria-label="查询" :icon="Search" @click="searchTask" />
          </template>
        </ElInput>
      </div>
      <div class="sf-toolbar-group">
        <ElButton
          v-if="canRetry && hasFailedImages"
          :disabled="Boolean(retryingImageId)"
          size="small"
          type="warning"
          plain
          :loading="retryingAll"
          @click="retryAllFailed"
        >
          重试失败图片
        </ElButton>
        <ElButton
          size="small"
          :icon="Refresh"
          :loading="loading"
          @click="load(lastQuery.page, lastQuery.size)"
          >{{ error ? '重新加载' : '刷新' }}</ElButton
        >
      </div>
    </div>

    <ElAlert v-if="error" :title="error" type="error" show-icon :closable="false" />
    <ErrorDetails v-if="error" :error="requestError" subject="读取检测记录" />
    <ElAlert
      v-if="actionNotice && !selected"
      :title="actionNotice.text"
      :type="actionNotice.tone"
      show-icon
      @close="actionNotice = null"
    />

    <ErrorDetails
      v-if="actionNotice && !selected && actionError"
      label="上传详情"
      v-bind="actionError"
    />
    <section v-if="data || !error" class="sf-card">
      <ElTable
        v-loading="loading"
        :data="data?.items ?? []"
        border
        row-key="eventId"
        max-height="max(280px, calc(100dvh - 290px))"
        style="width: 100%"
      >
        <template #empty>
          <ElEmpty
            v-if="data && !loading"
            :image-size="64"
            :description="hasFilters ? '没有符合条件的记录' : '暂无检测记录'"
          >
            <ElButton v-if="hasFilters" @click="clearFilters">清空筛选</ElButton>
          </ElEmpty>
        </template>
        <ElTableColumn label="发生时间" width="122">
          <template #default="{ row }">
            <time>{{ row.observedAt }}</time>
          </template>
        </ElTableColumn>
        <ElTableColumn label="任务 / 相机" min-width="164" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="cell-stack">
              <span class="cell-primary">{{ row.taskName }}</span>
              <span class="cell-sub">{{
                [row.sourceType === 'LOCAL' ? '本地' : '平台', taskSubtitle(row as EventRecordItem)]
                  .filter(Boolean)
                  .join(' · ')
              }}</span>
            </div>
          </template>
        </ElTableColumn>
        <ElTableColumn label="检测结果" min-width="140">
          <template #default="{ row }">
            <div class="cell-stack">
              <span>{{ scenarioNameOnly(row.scenarioCode) }}</span>
              <span>
                <ElTag
                  size="small"
                  :type="
                    row.resultKind === 'ALARM'
                      ? 'danger'
                      : row.resultKind === 'RECOGNITION'
                        ? 'primary'
                        : 'info'
                  "
                  >{{ recordKind(row.resultKind) }}</ElTag
                >
                <span v-if="Number.isFinite(row.confidence)" class="cell-sub">
                  {{ Number((row.confidence * 100).toFixed(1)) }}%</span
                >
              </span>
            </div>
          </template>
        </ElTableColumn>
        <ElTableColumn label="标注图" width="110" align="center">
          <template #default="{ row }">
            <div class="img-cell-stack">
              <button
                v-if="
                  (row as EventRecordItem).annotatedImage?.available &&
                  (row as EventRecordItem).annotatedImage?.url
                "
                aria-label="放大查看标注图"
                type="button"
                class="thumb-button"
                @click="previewUrl = (row as EventRecordItem).annotatedImage!.url!"
              >
                <img
                  :src="(row as EventRecordItem).annotatedImage!.url!"
                  alt="标注图"
                  class="thumb-img"
                />
              </button>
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
                {{
                  imageStateText(
                    (row as EventRecordItem).annotatedImage,
                    (row as EventRecordItem).saveAnnotatedImage,
                  )
                }}
              </ElTag>
              <ElButton
                v-if="
                  canRetry && (row as EventRecordItem).annotatedImage?.storageState === 'FAILED'
                "
                :disabled="retryingAll || Boolean(retryingImageId)"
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
        <ElTableColumn label="上报状态" width="108" align="center">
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
        <ElTableColumn label="操作" width="78" fixed="right" align="center">
          <template #default="{ row }">
            <ElButton link type="primary" @click="selectRecord(row as EventRecordItem)">
              详情
            </ElButton>
          </template>
        </ElTableColumn>
      </ElTable>

      <ElPagination
        v-if="data && data.total > 0"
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
      :can-retry="canRetry && !retryingAll"
      @close="selectRecord(null)"
      @retry-image="retrySingleImage"
    >
      <ElAlert
        v-if="actionNotice"
        :title="actionNotice.text"
        :type="actionNotice.tone"
        show-icon
        @close="actionNotice = null"
      />
      <ErrorDetails v-if="actionNotice && actionError" label="上传详情" v-bind="actionError" />
    </EventDetailDrawer>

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

.thumb-button {
  border: 0;
  background: transparent;
  padding: 0;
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
