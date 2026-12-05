<script setup lang="ts">
import { ElButton, ElDialog } from 'element-plus'
import { Check } from '@element-plus/icons-vue'
import { currentTheme, setTheme, themeOptions, type ThemeId } from '../../styles/theme'

const open = defineModel<boolean>({ required: true })

function selectTheme(id: ThemeId): void {
  setTheme(id)
}
</script>

<template>
  <ElDialog
    v-model="open"
    title="切换主题"
    class="management-dialog"
    width="min(460px, 94vw)"
    destroy-on-close
  >
    <div class="theme-grid" role="radiogroup" aria-label="界面主题">
      <button
        v-for="item in themeOptions"
        :key="item.id"
        type="button"
        class="theme-card"
        :class="{ 'is-active': currentTheme === item.id }"
        :aria-pressed="currentTheme === item.id"
        @click="selectTheme(item.id)"
      >
        <div class="theme-preview" :style="{ background: item.canvasColor }">
          <div class="theme-preview__sidebar" :style="{ background: item.sidebarColor }">
            <span class="theme-preview__brand" :style="{ background: item.accentColor }" />
            <span class="theme-preview__nav is-active" :style="{ background: item.accentColor }" />
            <span class="theme-preview__nav" />
            <span class="theme-preview__nav" />
          </div>
          <div class="theme-preview__main">
            <div class="theme-preview__topbar" :style="{ background: item.topbarColor }" />
            <div class="theme-preview__content">
              <div class="theme-preview__block" />
            </div>
          </div>
          <span v-if="currentTheme === item.id" class="theme-preview__check" aria-hidden="true">
            <Check class="theme-preview__check-icon" />
          </span>
        </div>
        <div class="theme-card__meta">
          <span class="theme-card__name">{{ item.name }}</span>
          <span class="theme-card__desc">{{ item.description }}</span>
        </div>
      </button>
    </div>

    <template #footer>
      <ElButton type="primary" @click="open = false">完成</ElButton>
    </template>
  </ElDialog>
</template>

<style scoped>
.theme-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.theme-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 10px;
  border: 1.5px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface);
  text-align: left;
  cursor: pointer;
  transition:
    border-color 0.15s ease,
    box-shadow 0.15s ease;
}

.theme-card:hover {
  border-color: var(--sf-primary-hover);
}

.theme-card.is-active {
  border-color: var(--sf-primary);
  box-shadow: 0 0 0 2px var(--sf-primary-soft);
}

.theme-preview {
  position: relative;
  display: grid;
  grid-template-columns: 38px 1fr;
  height: 92px;
  width: 100%;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-sm);
  overflow: hidden;
}

.theme-preview__sidebar {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px 6px;
  border-right: 1px solid rgba(148, 163, 184, 0.25);
}

.theme-preview__brand {
  height: 8px;
  width: 18px;
  border-radius: 3px;
  margin-bottom: 4px;
}

.theme-preview__nav {
  height: 5px;
  border-radius: 2px;
  background: rgba(148, 163, 184, 0.45);
}

.theme-preview__nav.is-active {
  opacity: 0.95;
}

.theme-preview__main {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.theme-preview__topbar {
  height: 16px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.25);
}

.theme-preview__content {
  flex: 1;
  padding: 8px;
}

.theme-preview__block {
  height: 100%;
  border-radius: 4px;
  background: #ffffff;
  border: 1px solid rgba(148, 163, 184, 0.25);
}

.theme-preview__check {
  position: absolute;
  right: 6px;
  bottom: 6px;
  display: grid;
  place-items: center;
  width: 20px;
  height: 20px;
  border-radius: 999px;
  background: var(--sf-primary);
  color: #ffffff;
}

.theme-preview__check-icon {
  width: 12px;
  height: 12px;
}

.theme-card__meta {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.theme-card__name {
  font-size: var(--sf-fs-body);
  font-weight: 600;
  color: var(--sf-text-primary);
}

.theme-card__desc {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
}

@media (max-width: 480px) {
  .theme-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
