<script setup lang="ts">
import { computed } from 'vue'
import { ElButton } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
import { sessionState } from '../../../session/state'
import RequestError from '../../../components/feedback/RequestError.vue'
import { usePreviewCapacity } from './usePreviewCapacity'

defineProps<{ showStats: boolean }>()
const { capacity, error, loading, paused, refresh } = usePreviewCapacity(
  computed(() => !!sessionState.me),
)
</script>

<template>
  <div class="preview-capacity" aria-label="全站预览容量">
    <RequestError
      v-if="error"
      :error="error"
      action="读取全站观看数量"
      :advice="paused ? '全站观看数量已暂停更新。' : '暂时无法读取全站观看数量。'"
      retry-label="刷新"
      @retry="refresh()"
    />
    <div v-else class="capacity-line">
      <template v-if="capacity">
        <span title="全站正在使用的观看名额。单路画面另有观看上限。"
          >全站已用 {{ capacity.occupiedSessions }}/{{ capacity.maxSessions }} 路</span
        >
        <template v-if="showStats">
          <span v-if="!capacity.transcodesAvailable"
            >转码待核对<span v-if="capacity.maxTranscodes === 0">（已关闭）</span></span
          >
          <span v-else-if="capacity.maxTranscodes === 0"
            >转码已关闭<span v-if="capacity.occupiedTranscodes"
              >（登记占用 {{ capacity.occupiedTranscodes }}）</span
            ></span
          >
          <span v-else>转码 {{ capacity.occupiedTranscodes }}/{{ capacity.maxTranscodes }}</span>
          <span v-if="capacity.closingSessions">待释放 {{ capacity.closingSessions }}</span>
        </template>
      </template>
      <span v-else>{{ loading ? '正在读取观看数量…' : '观看数量暂不可用' }}</span>
      <ElButton
        :icon="Refresh"
        text
        circle
        size="small"
        :loading="loading"
        aria-label="刷新预览容量"
        @click="refresh()"
      />
    </div>
  </div>
</template>

<style scoped>
.preview-capacity {
  margin-right: auto;
  min-width: 0;
  font-size: 13px;
  color: #475569;
}
.capacity-line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}
.capacity-line > span {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  background: #f8fafc;
  color: #334155;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
@media (max-width: 680px) {
  .preview-capacity {
    flex-basis: 100%;
    order: 2;
  }
}
</style>
