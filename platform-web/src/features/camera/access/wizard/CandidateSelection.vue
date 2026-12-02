<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElButton, ElCheckbox, ElFormItem, ElOption, ElSelect, ElTag } from 'element-plus'
import type { AccessCandidate, CandidateSelection, CandidateProfile } from '../api/types'
import StandardPagination from '../../../../components/table/StandardPagination.vue'
import { initialSelections } from '../model/form'
import { usageLabel, effectiveUsage } from '../../model/streamLabels'
import { streamLabel } from '../../model/streamLabels'

const props = defineProps<{
  candidates: AccessCandidate[]
  disabled: boolean
  single?: boolean
  compact?: boolean
  collapseProfiles?: boolean
  addressOnly?: boolean
  allowMapping?: boolean
}>()
const model = defineModel<CandidateSelection[]>({ required: true })
const page = ref(1)
const candidatesWithLabels = computed(() =>
  props.candidates.map((candidate) => {
    const profiles = candidate.profiles.map((profile) => ({
      ...profile,
      streamProfileId: profile.profileId,
      label: profile.name,
    }))
    return {
      ...candidate,
      profiles: profiles.map((profile) => ({
        ...profile,
        displayLabel: streamLabel(profile, profiles),
      })),
    }
  }),
)
const visible = computed(() =>
  candidatesWithLabels.value.slice((page.value - 1) * 12, page.value * 12),
)
function selected(candidateId: string) {
  return model.value.find((item) => item.candidateId === candidateId)
}
function knownParameters(profile: CandidateProfile): string {
  return [
    profile.videoCodec,
    profile.width && profile.height ? `${profile.width} × ${profile.height}` : null,
    profile.frameRate == null ? null : `${profile.frameRate} fps`,
    profile.bitrateKbps == null ? null : `${profile.bitrateKbps} kbps`,
  ]
    .filter(Boolean)
    .join(' · ')
}
function toggleCandidate(candidate: AccessCandidate, checked: boolean) {
  model.value = model.value.filter((item) => item.candidateId !== candidate.candidateId)
  if (checked)
    model.value = [
      ...(props.single ? [] : model.value),
      ...initialSelections(
        props.allowMapping ? [{ ...candidate, mappingRequired: false }] : [candidate],
      ),
    ]
}
function toggleProfile(candidate: AccessCandidate, profile: CandidateProfile, checked: boolean) {
  const selection = selected(candidate.candidateId)
  if (!selection) return
  selection.profileIds = checked
    ? [...selection.profileIds, profile.profileId]
    : selection.profileIds.filter((value) => value !== profile.profileId)
  if (!selection.profileIds.includes(selection.defaultProfileId ?? ''))
    selection.defaultProfileId = selection.profileIds[0]
  model.value = [...model.value]
}
</script>

<template>
  <div class="candidate-selection">
    <div class="selection-toolbar">
      <strong
        >{{ addressOnly ? '已整理' : '读取到' }} {{ candidates.length }} 个通道 · 已选
        {{ model.length }} 个</strong
      >
      <div>
        <ElButton v-if="!single" :disabled="disabled" @click="model = initialSelections(candidates)"
          >选择可导入通道</ElButton
        ><ElButton :disabled="disabled" @click="model = []">清空选择</ElButton>
      </div>
    </div>
    <p v-if="!candidates.length" class="empty-state">本页无相机通道。</p>
    <section
      v-for="candidate in compact ? candidatesWithLabels : visible"
      :key="candidate.candidateId"
      class="candidate-row"
      :class="{ compact }"
    >
      <header>
        <ElCheckbox
          :model-value="!!selected(candidate.candidateId)"
          :disabled="disabled || (candidate.mappingRequired && !allowMapping)"
          @update:model-value="toggleCandidate(candidate, !!$event)"
          >{{ candidate.name }}</ElCheckbox
        ><ElTag v-if="candidate.mappingRequired" type="warning" effect="plain">{{
          allowMapping ? '通道映射待确认' : '通道映射待确认，请在已有设备详情中绑定'
        }}</ElTag
        ><ElTag v-else-if="!candidate.profiles.length" type="info" effect="plain"
          >暂无码流资料</ElTag
        ><span v-else-if="!compact">{{ candidate.profiles.length }} 路码流</span>
      </header>
      <details
        v-if="!compact && candidate.profiles.length && selected(candidate.candidateId)"
        :open="!collapseProfiles"
      >
        <summary>码流设置</summary>
        <div v-for="profile in candidate.profiles" :key="profile.profileId" class="profile-row">
          <ElCheckbox
            :model-value="selected(candidate.candidateId)!.profileIds.includes(profile.profileId)"
            :disabled="disabled"
            @update:model-value="toggleProfile(candidate, profile, !!$event)"
            >{{ profile.displayLabel }}</ElCheckbox
          >
          <span v-if="!addressOnly" class="profile-parameters"
            >{{ usageLabel(effectiveUsage(profile)) }} · {{ profile.videoCodec || '编码未获取' }} ·
            {{
              profile.width && profile.height
                ? `${profile.width} × ${profile.height}`
                : '分辨率未获取'
            }}
            · {{ profile.frameRate == null ? '帧率未获取' : `${profile.frameRate} fps` }} ·
            {{ profile.bitrateKbps == null ? '码率未获取' : `${profile.bitrateKbps} kbps` }}</span
          >
          <span v-else-if="knownParameters(profile)" class="profile-parameters">{{
            knownParameters(profile)
          }}</span>
        </div>
        <ElFormItem
          v-if="selected(candidate.candidateId)!.profileIds.length"
          label="默认码流"
          class="default-profile"
          ><ElSelect
            v-model="selected(candidate.candidateId)!.defaultProfileId"
            clearable
            :disabled="disabled"
            placeholder="可留空，暂不设置默认码流"
            ><ElOption
              v-for="profile in candidate.profiles.filter((item) =>
                selected(candidate.candidateId)!.profileIds.includes(item.profileId),
              )"
              :key="profile.profileId"
              :value="profile.profileId"
              :label="profile.displayLabel" /></ElSelect
        ></ElFormItem>
      </details>
    </section>
    <StandardPagination
      v-if="!compact && candidates.length > 12"
      v-model:page="page"
      :size="12"
      :total="candidates.length"
      small
      layout="total, prev, pager, next"
    />
  </div>
</template>

<style scoped>
.selection-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}
.candidate-row {
  padding: 14px 16px;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-sm);
  margin-bottom: 12px;
}
.candidate-row header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.candidate-selection:has(.compact) {
  max-height: 440px;
  overflow-y: auto;
}
.candidate-row.compact {
  padding: 6px 10px;
  margin-bottom: 0;
  border: 0;
  border-bottom: 1px solid var(--sf-border-light);
  border-radius: 0;
}
.candidate-row header > span,
.profile-parameters,
.empty-state {
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
}
.profile-row {
  display: flex;
  align-items: center;
  gap: 16px;
  padding-left: 22px;
  flex-wrap: wrap;
}
.candidate-row summary {
  cursor: pointer;
  color: var(--sf-primary);
  margin: 6px 0;
}
.default-profile {
  margin: 10px 0 0 22px;
  max-width: 370px;
}
.invalid-selection {
  color: var(--el-color-danger);
  margin: 8px 0 0 22px;
}
</style>
