<script setup lang="ts">
import { computed, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { ElAlert, ElTag } from 'element-plus'
import EChartBox from '../../../components/charts/EChartBox.vue'
import { currentTheme } from '../../../styles/theme'
import type {
  CameraOverview,
  OverviewSection,
  PreviewOverview,
  StorageOverview,
} from '../api/types'
import {
  buildHorizontalBarOption,
  buildNodeCapacityOption,
  buildObservationDonutOption,
} from '../chartOptions'
import {
  formatAccessCategory,
  formatBrand,
  formatNodeKind,
  formatNodeMode,
  formatNodeState,
  formatSectionReason,
  formatStorageStatus,
  storageStatusTagType,
} from '../labels'
import { formatBytes } from '../../../utils/formatBytes'
import { formatDateTime } from '../../../utils/dateTime'

defineOptions({ name: 'CameraMediaSection' })

const props = defineProps<{
  camera: OverviewSection<CameraOverview>
  preview: OverviewSection<PreviewOverview>
  storage: OverviewSection<StorageOverview>
  cameraStatusLink: string | null
  cameraManageLink: string | null
  previewNodesLink: string | null
  storageLink: string | null
}>()

const distributionTab = ref<'brand' | 'access'>('brand')

const showLeft = computed(() => props.camera.authorized)
const showRight = computed(
  () =>
    (props.preview.authorized && Boolean(props.preview.data?.nodeDetailsAuthorized)) ||
    props.storage.authorized,
)

const observationDonut = computed(() =>
  buildObservationDonutOption(props.camera.data, currentTheme.value),
)

const distributionBar = computed(() => {
  const data = props.camera.data
  if (!data) return null
  const raw = distributionTab.value === 'brand' ? data.brands : data.accessCategories
  return buildHorizontalBarOption(
    raw.map((row) => ({
      label:
        distributionTab.value === 'brand' ? formatBrand(row.name) : formatAccessCategory(row.name),
      count: row.count,
    })),
    { unit: '台', left: 82, theme: currentTheme.value },
  )
})

const nodeCapacityChart = computed(() =>
  buildNodeCapacityOption(props.preview.data?.nodes ?? [], currentTheme.value),
)

function nodeStateTagType(
  state: string,
  reasonCode: string | null,
): 'success' | 'warning' | 'danger' | 'info' {
  if (state === 'READY' && !reasonCode) return 'success'
  if (state === 'MAINTENANCE') return 'warning'
  if (state === 'UNKNOWN') return 'info'
  return 'danger'
}
</script>

<template>
  <div
    v-if="showLeft || showRight"
    class="overview-row"
    :class="showLeft && showRight ? 'overview-row--6-6' : 'overview-row--single'"
  >
    <section v-if="showLeft" class="overview-panel">
      <div class="overview-panel-head">
        <div class="overview-panel-title-group">
          <h2 class="overview-panel-title">相机资产与巡检观测</h2>
          <span v-if="camera.data?.scopedToUser" class="overview-panel-note">
            当前仅统计已授权范围
          </span>
        </div>
        <div class="overview-panel-actions">
          <RouterLink v-if="cameraStatusLink" :to="cameraStatusLink" class="overview-link">
            巡检状态 →
          </RouterLink>
          <RouterLink v-else-if="cameraManageLink" :to="cameraManageLink" class="overview-link">
            相机管理 →
          </RouterLink>
        </div>
      </div>

      <ElAlert
        v-if="camera.status === 'UNAVAILABLE' && camera.reasonCode"
        :title="formatSectionReason(camera.reasonCode)"
        type="error"
        :closable="false"
        show-icon
      />

      <template v-if="camera.data">
        <div class="overview-camera-top">
          <EChartBox
            :option="observationDonut"
            height="194px"
            label="相机通道最近巡检观测状态分布"
            empty-text="暂无可见相机通道"
          />
          <div class="overview-list">
            <div class="overview-stat-strip">
              <div class="overview-stat-box">
                <div class="overview-stat-box-label">已启用</div>
                <div class="overview-stat-box-val">{{ camera.data.channelLifecycle.enabled }}</div>
              </div>
              <div class="overview-stat-box">
                <div class="overview-stat-box-label">已停用</div>
                <div class="overview-stat-box-val">{{ camera.data.channelLifecycle.disabled }}</div>
              </div>
              <div class="overview-stat-box">
                <div class="overview-stat-box-label">待归档</div>
                <div class="overview-stat-box-val">
                  {{ camera.data.channelLifecycle.pendingAssignment }}
                </div>
              </div>
            </div>
            <div class="overview-list-row">
              <div class="overview-list-main">
                <span class="overview-list-name">最近巡检快照时间</span>
                <span class="overview-list-sub">口径：在线指最近巡检可访问，非实时心跳</span>
              </div>
              <span class="overview-list-right">
                {{
                  camera.data.observation.latestObservedAt
                    ? formatDateTime(camera.data.observation.latestObservedAt)
                    : '尚未巡检'
                }}
              </span>
            </div>
          </div>
        </div>

        <div class="overview-subhead">
          <span>设备分布</span>
          <div class="overview-segmented" role="tablist" aria-label="相机分布维度">
            <button
              type="button"
              class="overview-seg-btn"
              :class="{ 'is-active': distributionTab === 'brand' }"
              @click="distributionTab = 'brand'"
            >
              按品牌
            </button>
            <button
              type="button"
              class="overview-seg-btn"
              :class="{ 'is-active': distributionTab === 'access' }"
              @click="distributionTab = 'access'"
            >
              按接入方式
            </button>
          </div>
        </div>

        <EChartBox
          :option="distributionBar"
          height="168px"
          label="相机设备品牌与接入方式分布"
          empty-text="暂无设备分布数据"
        />
      </template>

      <div v-else class="overview-empty-block">当前未能加载相机资产统计</div>
    </section>

    <section v-if="showRight" class="overview-panel">
      <div class="overview-panel-head">
        <div class="overview-panel-title-group">
          <h2 class="overview-panel-title">媒体节点与图床存储</h2>
        </div>
        <div class="overview-panel-actions">
          <RouterLink v-if="previewNodesLink" :to="previewNodesLink" class="overview-link">
            预览节点 →
          </RouterLink>
          <RouterLink v-if="storageLink" :to="storageLink" class="overview-link">
            图床管理 →
          </RouterLink>
        </div>
      </div>

      <template v-if="preview.authorized && preview.data?.nodeDetailsAuthorized">
        <ElAlert
          v-if="preview.status !== 'READY' && preview.reasonCode"
          :title="formatSectionReason(preview.reasonCode)"
          :type="preview.status === 'UNAVAILABLE' ? 'error' : 'warning'"
          :closable="false"
          show-icon
        />

        <div class="overview-subhead">
          <span>ZLM / 预览节点负载</span>
          <span v-if="preview.data.nodeSummary" class="overview-panel-note">
            就绪 {{ preview.data.nodeSummary.readyCount }} / {{ preview.data.nodeSummary.total }} ·
            排空 {{ preview.data.nodeSummary.drainingCount }}
          </span>
        </div>

        <EChartBox
          :option="nodeCapacityChart"
          height="148px"
          label="预览与 ZLM 节点观看负载图"
          empty-text="尚未配置预览节点"
        />

        <div v-if="preview.data.nodes.length" class="overview-list">
          <div
            v-for="node in preview.data.nodes.slice(0, 4)"
            :key="node.nodeId"
            class="overview-list-row"
          >
            <div class="overview-list-main">
              <span class="overview-list-name">
                {{ node.name }}（{{ formatNodeKind(node.kind) }}）
              </span>
              <span class="overview-list-sub">
                期望：{{ formatNodeMode(node.desiredMode) }} · 观看 {{ node.viewers }}/{{
                  node.maxViewers
                }}
                · 转码 {{ node.transcodes }}/{{ node.maxTranscodes }}
              </span>
            </div>
            <div class="overview-list-right">
              <ElTag
                :type="nodeStateTagType(node.actualState, node.reasonCode)"
                size="small"
                effect="plain"
              >
                实际：{{ formatNodeState(node.actualState) }}
              </ElTag>
            </div>
          </div>
        </div>
      </template>

      <template v-if="storage.authorized">
        <div class="overview-subhead">
          <span>图床实例状态</span>
          <span v-if="storage.data" class="overview-panel-note">
            {{ storage.data.instanceCount }} 实例 · {{ storage.data.scopeCount }} 范围
          </span>
        </div>

        <ElAlert
          v-if="storage.status !== 'READY' && storage.reasonCode"
          :title="formatSectionReason(storage.reasonCode)"
          :type="storage.status === 'UNAVAILABLE' ? 'error' : 'warning'"
          :closable="false"
          show-icon
        />

        <div v-if="storage.data?.instances.length" class="overview-list">
          <div
            v-for="inst in storage.data.instances.slice(0, 4)"
            :key="inst.instanceId"
            class="overview-list-row"
          >
            <div class="overview-list-main">
              <span class="overview-list-name">
                {{ inst.name }}
                <ElTag v-if="inst.isDefault" size="small" type="primary" effect="plain">默认</ElTag>
              </span>
              <span class="overview-list-sub">
                期望：{{ inst.writeEnabled ? '允许写入' : '只读' }} · {{ inst.scopeCount }} 范围
                <template v-if="inst.logicalBytes != null">
                  · {{ formatBytes(inst.logicalBytes, { unit: 'GiB', empty: '0 GiB' }) }}
                </template>
              </span>
            </div>
            <div class="overview-list-right">
              <ElTag :type="storageStatusTagType(inst.accessStatus)" size="small" effect="plain">
                实际：{{ formatStorageStatus(inst.accessStatus) }}
              </ElTag>
            </div>
          </div>
        </div>
        <div v-else-if="storage.data" class="overview-empty-block">尚未配置图床存储实例</div>
      </template>
    </section>
  </div>
</template>
