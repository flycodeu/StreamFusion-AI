<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink } from 'vue-router'
import { ElAlert, ElTag } from 'element-plus'
import EChartBox from '../../../components/charts/EChartBox.vue'
import { readChartPalette } from '../../../components/charts/chartTheme'
import { currentTheme } from '../../../styles/theme'
import type { OperationsOverview, OverviewSection } from '../api/types'
import { buildHorizontalBarOption, buildOperationsTrendOption } from '../chartOptions'
import { formatSectionReason, formatTargetType } from '../labels'
import { formatDateTime } from '../../../utils/dateTime'

defineOptions({ name: 'OperationsAuditSection' })

const props = defineProps<{
  operations: OverviewSection<OperationsOverview>
  days: 7 | 14
  loading: boolean
  auditLink: string | null
}>()

const emit = defineEmits<{
  (e: 'update:days', value: 7 | 14): void
}>()

const trendOption = computed(() =>
  buildOperationsTrendOption(props.operations.data?.dailyTrend ?? [], currentTheme.value),
)

const topModulesOption = computed(() =>
  buildHorizontalBarOption(
    (props.operations.data?.topTargetTypes ?? []).map((item) => ({
      label: formatTargetType(item.name),
      count: item.count,
    })),
    {
      unit: '次',
      color: readChartPalette(currentTheme.value).primaryHover,
      left: 78,
      theme: currentTheme.value,
    },
  ),
)

function switchDays(next: 7 | 14) {
  if (props.loading || props.days === next) return
  emit('update:days', next)
}
</script>

<template>
  <div v-if="operations.authorized" class="overview-row overview-row--7-5">
    <section class="overview-panel">
      <div class="overview-panel-head">
        <div class="overview-panel-title-group">
          <h2 class="overview-panel-title">操作审计与登录趋势</h2>
          <span v-if="operations.data" class="overview-panel-note">
            今日操作 {{ operations.data.todayOperations.total }} 次 · 今日登录
            {{ operations.data.todayLogins }} 次
          </span>
        </div>
        <div class="overview-panel-actions">
          <div class="overview-segmented" role="tablist" aria-label="统计时间窗口">
            <button
              type="button"
              class="overview-seg-btn"
              :class="{ 'is-active': days === 7 }"
              @click="switchDays(7)"
            >
              近 7 天
            </button>
            <button
              type="button"
              class="overview-seg-btn"
              :class="{ 'is-active': days === 14 }"
              @click="switchDays(14)"
            >
              近 14 天
            </button>
          </div>
          <RouterLink v-if="auditLink" :to="auditLink" class="overview-link">审计记录 →</RouterLink>
        </div>
      </div>

      <ElAlert
        v-if="operations.status === 'UNAVAILABLE' && operations.reasonCode"
        :title="formatSectionReason(operations.reasonCode)"
        type="error"
        :closable="false"
        show-icon
      />

      <EChartBox
        v-if="operations.data"
        :option="trendOption"
        height="260px"
        label="近期操作与登录趋势图"
        empty-text="统计窗口内暂无操作记录"
      />
      <div v-else class="overview-empty-block">当前未能加载操作趋势统计</div>
    </section>

    <section class="overview-panel">
      <div class="overview-panel-head">
        <div class="overview-panel-title-group">
          <h2 class="overview-panel-title">高频模块与近期失败操作</h2>
        </div>
        <RouterLink v-if="auditLink" :to="auditLink" class="overview-link">全部记录 →</RouterLink>
      </div>

      <template v-if="operations.data">
        <EChartBox
          :option="topModulesOption"
          height="148px"
          label="高频操作模块分布图"
          empty-text="近周期内暂无模块操作数据"
        />

        <div class="overview-subhead">
          <span>最近失败 / 拒绝操作</span>
          <span class="overview-panel-note">最多展示最近 5 条</span>
        </div>

        <div v-if="operations.data.recentFailures.length" class="overview-list">
          <div
            v-for="(item, idx) in operations.data.recentFailures"
            :key="item.id || `${item.action}-${idx}`"
            class="overview-list-row"
          >
            <div class="overview-list-main">
              <span class="overview-list-name">
                {{ formatTargetType(item.targetType) }} · {{ item.action }}
              </span>
              <span class="overview-list-sub">
                {{ item.actorName || '未知操作人' }}
                <template v-if="item.reasonCode"> · {{ item.reasonCode }}</template>
                · {{ formatDateTime(item.createdAt) }}
              </span>
            </div>
            <div class="overview-list-right">
              <ElTag
                :type="item.result === 'DENIED' ? 'warning' : 'danger'"
                size="small"
                effect="plain"
              >
                {{ item.result === 'DENIED' ? '已拒绝' : '失败' }}
              </ElTag>
            </div>
          </div>
        </div>
        <div v-else class="overview-empty-block">近期无失败或被拒绝的操作记录</div>
      </template>

      <div v-else class="overview-empty-block">当前未能加载高频模块与失败操作明细</div>
    </section>
  </div>
</template>
