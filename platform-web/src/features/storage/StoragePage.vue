<script setup lang="ts">
import { ref } from 'vue'
import {
  ElButton,
  ElFormItem,
  ElInput,
  ElTable,
  ElTableColumn,
  ElTag,
  vLoading,
} from 'element-plus'
import type { StorageInstance } from './api/types'
import RequestError from '../../components/feedback/RequestError.vue'
import TablePanel from '../../components/table/TablePanel.vue'
import TableActions from '../../components/table/TableActions.vue'
import StandardPagination from '../../components/table/StandardPagination.vue'
import FilterBar from '../../components/ui/FilterBar.vue'
import InstanceEditor from './configuration/InstanceEditor.vue'
import StorageLibrary from './objects/StorageLibrary.vue'
import StorageResources from './tasks/StorageResources.vue'
import StorageChecks from './tasks/StorageChecks.vue'
import StorageSettings from './configuration/StorageSettings.vue'
import StorageHistoryPolicy from './maintenance/StorageHistoryPolicy.vue'
import { bytes, label, time } from './display'

import { storageViews as views, useStorageWorkspace } from './useStorageWorkspace'

defineOptions({ name: 'StorageManage' })
const {
  currentView,
  instances,
  instance,
  selectedId,
  listPage,
  listSize,
  total,
  keyword,
  loading,
  error,
  editor,
  editing,
  options,
  navigate,
  loadInstances,
  enter,
  back,
  query,
  resetSearch,
  saved,
  refresh,
  edit,
} = useStorageWorkspace()
const policyOpen = ref(false)
const asInstance = (row: unknown) => row as StorageInstance
</script>

<template>
  <div class="content-page storage-workspace">
    <template v-if="!selectedId">
      <FilterBar :loading="loading" @search="query" @reset="resetSearch">
        <ElFormItem label="存储">
          <ElInput
            v-model="keyword"
            class="search-field"
            clearable
            placeholder="名称或 S3 地址"
            aria-label="搜索图床"
          />
        </ElFormItem>
      </FilterBar>
      <RequestError v-if="error" :error="error" class="workspace-error" />
      <TablePanel :initial-loading="loading && !instances.length">
        <template #actions>
          <ElButton type="primary" @click="edit(null)">新建图床</ElButton>
          <ElButton @click="policyOpen = true">全局清理策略</ElButton>
        </template>
        <template #tools>
          <span class="sf-count-pill">共 {{ total }} 个实例</span>
          <ElButton :loading="loading" @click="loadInstances">刷新</ElButton>
        </template>
        <ElTable
          v-loading="loading"
          :data="instances"
          row-key="instanceId"
          border
          empty-text="尚未配置图床服务器"
        >
          <ElTableColumn label="图床名称" min-width="170"
            ><template #default="{ row }"
              ><ElButton link type="primary" @click="enter(row.instanceId)">{{
                row.name
              }}</ElButton></template
            ></ElTableColumn
          >
          <ElTableColumn prop="endpoint" label="S3 地址" min-width="230" show-overflow-tooltip />
          <ElTableColumn label="连接状态" width="130"
            ><template #default="{ row }"
              ><ElTag
                :type="row.accessStatus === 'ACCESSIBLE' ? 'success' : 'info'"
                effect="plain"
                >{{ label(row.accessStatus) }}</ElTag
              ></template
            ></ElTableColumn
          >
          <ElTableColumn label="文件 / 逻辑大小" min-width="180"
            ><template #default="{ row }"
              >{{ row.usage.visibleObjectCount ?? '—' }} /
              {{ bytes(row.usage.logicalBytes) }}</template
            ></ElTableColumn
          >
          <ElTableColumn label="检查时间" min-width="180"
            ><template #default="{ row }">{{ time(row.checkedAt) }}</template></ElTableColumn
          >
          <ElTableColumn
            label="操作"
            width="170"
            fixed="right"
            class-name="table-actions-column"
            :resizable="false"
            ><template #default="{ row }"
              ><TableActions compact
                ><ElButton link type="primary" @click="enter(row.instanceId)">进入文件库</ElButton
                ><ElButton link type="primary" @click="edit(asInstance(row))"
                  >编辑</ElButton
                ></TableActions
              ></template
            ></ElTableColumn
          >
        </ElTable>
        <template #footer>
          <StandardPagination
            v-model:page="listPage"
            v-model:size="listSize"
            :total="total"
            @change="loadInstances"
          />
        </template>
      </TablePanel>
    </template>
    <template v-else>
      <header class="workspace-heading">
        <ElButton text class="back-btn" @click="back">← 图床列表</ElButton>
        <span v-if="instance" class="instance-name">{{ instance.name }}</span>
        <nav class="workspace-navigation" aria-label="图床管理分区">
          <button
            v-for="view in views"
            :key="view.key"
            type="button"
            :aria-current="currentView === view.key ? 'page' : undefined"
            :class="{ active: currentView === view.key }"
            @click="navigate(view.key)"
          >
            {{ view.label }}
          </button>
        </nav>
      </header>
      <RequestError v-if="error" :error="error" class="workspace-error" />
      <main v-loading="loading" class="workspace-content">
        <StorageLibrary
          v-if="instance && currentView === 'files'"
          :key="instance.instanceId"
          :instance="instance"
          @updated="refresh"
          @settings="navigate('settings')"
        />
        <StorageResources
          v-else-if="instance && currentView === 'resources'"
          :key="instance.instanceId"
          :instance="instance"
          @updated="refresh"
        />
        <StorageChecks
          v-else-if="instance && currentView === 'checks'"
          :key="instance.instanceId"
          :instance="instance"
          @updated="refresh"
        />
        <StorageSettings
          v-else-if="currentView === 'settings'"
          :instances="instance ? [instance] : []"
          :instance="instance"
          @edit="edit"
          @select="enter"
          @updated="saved"
        />
      </main>
    </template>
    <StorageHistoryPolicy v-model="policyOpen" />
    <InstanceEditor v-model="editor" :instance="editing" :options="options" @saved="saved" />
  </div>
</template>

<style scoped>
.storage-workspace {
  min-width: 0;
}
.workspace-heading {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  align-items: center;
  margin-bottom: 14px;
  padding: 12px var(--sf-card-padding-x);
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-lg);
  box-shadow: var(--sf-shadow-xs);
}
.back-btn {
  font-weight: 500;
  color: var(--sf-text-regular);
}
.instance-name {
  color: var(--sf-text-primary);
  font-size: var(--sf-fs-section);
  font-weight: 600;
  overflow-wrap: anywhere;
}
.workspace-navigation {
  display: inline-flex;
  gap: 4px;
  margin-left: auto;
  padding: 3px;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  flex-wrap: wrap;
}
.workspace-navigation button {
  border: 0;
  background: transparent;
  padding: 6px 14px;
  border-radius: var(--sf-radius-sm);
  color: var(--sf-text-secondary);
  font: inherit;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
  transition:
    background-color 120ms ease,
    color 120ms ease,
    box-shadow 120ms ease;
}
.workspace-navigation button:hover:not(.active) {
  color: var(--sf-text-primary);
}
.workspace-navigation button.active {
  color: var(--sf-primary);
  background: var(--sf-surface);
  font-weight: 600;
  box-shadow: var(--sf-shadow-xs);
}
.workspace-content {
  min-height: 360px;
  min-width: 0;
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-lg);
  box-shadow: var(--sf-shadow-xs);
  overflow: hidden;
}
.workspace-error {
  margin-bottom: 14px;
}
@media (max-width: 700px) {
  .workspace-heading {
    margin-bottom: 12px;
  }
  .workspace-navigation {
    margin-left: 0;
    width: 100%;
    gap: 2px;
  }
  .workspace-navigation button {
    flex: 1;
    padding: 7px 10px;
  }
}
</style>
