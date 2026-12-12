<script setup lang="ts">
import { ElAlert } from 'element-plus'
import type { AccessJob } from '../api/types'
import { accessJobMessage } from '../model/presentation'
import { formatDateTime } from '../../../../utils/dateTime'
defineProps<{ job: AccessJob; compact?: boolean }>()
</script>
<template>
  <ElAlert v-if="job.diagnostic" type="error" :closable="false" :title="accessJobMessage(job)" />
  <details v-if="job.diagnostic && !compact" class="field-note">
    <summary>排查信息</summary>
    <p>诊断代码 {{ job.diagnostic.reasonCode }} · 任务 {{ job.jobId }}</p>
    {{ job.diagnostic.occurredAt ? formatDateTime(job.diagnostic.occurredAt) : '' }}
    <span v-if="job.diagnostic.originTraceId">请求标识：{{ job.diagnostic.originTraceId }}</span>
  </details>
</template>
