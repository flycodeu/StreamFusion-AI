<script setup lang="ts">
import {
  ElAlert,
  ElButton,
  ElCheckbox,
  ElCheckboxGroup,
  ElDialog,
  ElForm,
  ElFormItem,
  ElInput,
  ElOption,
  ElRadioButton,
  ElRadioGroup,
  ElSelect,
  ElTag,
} from "element-plus";
import type { useRepositorySuggestions } from "./useRepositorySuggestions";
import {
  moduleKinds,
  type ApplicationProject,
  type ProjectGitAccount,
} from "../../applicationProjects";
import { runtimeModeText } from "./modulePresets";
const props = defineProps<{
  editor: ReturnType<typeof useRepositorySuggestions>;
  project?: ApplicationProject;
  gitAccounts: ProjectGitAccount[];
}>();
const {
  inspectionOpen,
  sourcesLoading,
  inspecting,
  inspected,
  inspectionMode,
  inspectionRepoUrl,
  inspectionBranch,
  inspectionGitAccountId,
  inspectionModuleId,
  sourceId,
  inspectionRepository,
  inspectionRepoMismatch,
  localRegistrationRepository,
  inspectionSources,
  inspectionResults,
  selectedDirectories,
  matchingModule,
  syncInspectionRepoFields,
  selectNewDirectories,
  inspect,
  reviewSuggestion,
  addSuggestions,
  saving,
  formError,
} = props.editor;
</script>

<template>
  <ElDialog
    v-model="inspectionOpen"
    :title="inspectionModuleId ? '识别模块环境与参数' : '自动识别仓库模块'"
    width="min(820px, 95vw)"
    append-to-body
    :close-on-click-modal="false"
    :close-on-press-escape="!saving"
    :show-close="!saving"
  >
    <div class="project-form">
      <div class="inspection-mode-row">
        <ElRadioGroup v-model="inspectionMode" :disabled="inspecting || saving">
          <ElRadioButton value="repo">项目 Git 仓库</ElRadioButton>
          <ElRadioButton value="local" :disabled="!inspectionSources.length">
            控制器本地目录{{
              inspectionSources.length ? ` (${inspectionSources.length})` : ""
            }}
          </ElRadioButton>
        </ElRadioGroup>
        <span v-if="sourcesLoading" class="muted" style="font-size: 12px">
          正在检查本地来源…
        </span>
      </div>

      <ElForm
        v-if="inspectionMode === 'repo'"
        label-position="top"
        class="repo-inspect-form"
        @submit.prevent="inspect"
      >
        <div class="form-pair">
          <ElFormItem label="选择已登记仓库" style="margin-bottom: 10px">
            <ElSelect
              v-model="inspectionRepository"
              :disabled="inspecting || saving"
              style="width: 100%"
              @change="syncInspectionRepoFields"
            >
              <ElOption
                v-for="(repository, index) in project?.repositories"
                :key="repository.id"
                :label="
                  index === 0
                    ? `主仓库 · ${repository.url}`
                    : `${repository.name} · ${repository.url}`
                "
                :value="repository.id"
              />
              <ElOption
                v-if="!project?.repositories.length"
                label="临时填写仓库"
                value=""
              />
            </ElSelect>
          </ElFormItem>
          <ElFormItem label="分支（选填）" style="margin-bottom: 10px">
            <ElInput
              v-model="inspectionBranch"
              :disabled="inspecting || saving"
              placeholder="默认分支可留空"
            />
          </ElFormItem>
        </div>
        <div class="repo-url-bar">
          <ElFormItem label="Git 仓库地址" style="margin-bottom: 0; flex: 1">
            <ElInput
              v-model="inspectionRepoUrl"
              :disabled="inspecting || saving"
              placeholder="https://github.com/org/repo.git"
            />
          </ElFormItem>
          <ElFormItem label="Git 账号" style="margin-bottom: 0; width: 210px">
            <ElSelect
              v-model="inspectionGitAccountId"
              clearable
              :disabled="inspecting || saving"
              placeholder="公开仓库可留空"
              style="width: 100%"
            >
              <ElOption label="公开仓库" value="" />
              <ElOption
                v-for="acc in gitAccounts"
                :key="acc.id"
                :label="`${acc.name} (${acc.authMethod})`"
                :value="acc.id"
              />
            </ElSelect>
          </ElFormItem>
          <ElButton
            type="primary"
            native-type="submit"
            :loading="inspecting"
            :disabled="!inspectionRepoUrl.trim() || saving"
          >
            {{ inspecting ? "正在浅克隆识别…" : "拉取并识别" }}
          </ElButton>
        </div>
      </ElForm>

      <form v-else class="source-picker" @submit.prevent="inspect">
        <ElFormItem label="源码来源" style="margin-bottom: 0">
          <ElSelect
            v-model="sourceId"
            placeholder="选择控制器上的源码"
            :disabled="inspecting || saving"
            style="width: 100%"
          >
            <ElOption
              v-for="source in inspectionSources"
              :key="source.id"
              :label="source.name"
              :value="source.id"
            />
          </ElSelect>
        </ElFormItem>
        <ElButton
          type="primary"
          native-type="submit"
          :loading="inspecting"
          :disabled="!sourceId || saving"
        >
          {{ inspecting ? "正在识别…" : "开始识别" }}
        </ElButton>
      </form>

      <ElAlert
        v-if="formError"
        type="error"
        show-icon
        :closable="false"
        :title="formError"
      />
      <p v-if="inspected && !inspectionResults.length" class="muted">
        没有识别到支持的模块（Java / Maven / Node.js /
        Python），您可以关闭弹窗并手动添加模块。
      </p>
      <ElAlert
        v-if="inspectionRepoMismatch && inspectionResults.length"
        type="warning"
        show-icon
        :closable="false"
        title="当前地址与所选仓库不同。可查看识别结果；应用前请选回已登记的地址，或更新项目仓库地址后重新识别。"
      />

      <ElFormItem
        v-if="
          inspectionMode === 'local' &&
          inspectionResults.length &&
          !inspectionModuleId &&
          project?.repositories.length
        "
        label="登记到仓库"
        style="margin-bottom: 0"
      >
        <ElSelect
          v-model="localRegistrationRepository"
          :disabled="saving"
          style="width: 100%"
          @change="selectNewDirectories"
        >
          <ElOption label="未登记仓库" value="" />
          <ElOption
            v-for="(repository, index) in project.repositories"
            :key="repository.id"
            :label="index === 0 ? '主仓库' : repository.name"
            :value="repository.id"
          />
        </ElSelect>
      </ElFormItem>

      <ElCheckboxGroup v-model="selectedDirectories" class="inspection-list">
        <article
          v-for="item in inspectionResults"
          :key="item.directory"
          class="inspection-result"
        >
          <div class="project-toolbar">
            <div
              style="
                display: flex;
                align-items: center;
                gap: 8px;
                flex-wrap: wrap;
              "
            >
              <ElCheckbox
                v-if="
                  !inspectionRepoMismatch && !matchingModule(item.directory)
                "
                :value="item.directory"
                :disabled="saving"
              >
                {{ item.name }}
              </ElCheckbox>
              <span v-else style="font-weight: 500">{{ item.name }}</span>
              <ElTag size="small" type="info">{{
                moduleKinds[item.kind]
              }}</ElTag>
              <span class="mono-cell">{{ item.directory }}</span>
              <ElTag v-if="item.recommendedRuntimeMode" size="small">
                {{ runtimeModeText(item.recommendedRuntimeMode) }}
              </ElTag>
            </div>
            <ElButton
              v-if="!inspectionRepoMismatch && matchingModule(item.directory)"
              link
              type="primary"
              size="small"
              :disabled="saving"
              @click="reviewSuggestion(item)"
            >
              填入模块空项
            </ElButton>
          </div>
          <div class="inspect-meta-lines">
            <div><strong>环境与依赖：</strong>{{ item.environment }}</div>
            <div v-if="item.dependencies?.length">
              <strong>检测组件：</strong>{{ item.dependencies.join("、") }}
            </div>
            <div v-if="item.profiles?.length || item.defaultPort">
              <strong>配置档案：</strong>
              <template v-if="item.profiles?.length">
                Profile [{{ item.profiles.join(", ") }}]（默认
                {{ item.defaultProfile || item.profiles[0] }}）
              </template>
              <template v-if="item.defaultPort">
                · 默认端口 {{ item.defaultPort }}</template
              >
              <template v-if="item.envHints?.length">
                · 识别 {{ item.envHints.length }} 个外部环境变量</template
              >
            </div>
            <div v-if="item.proxyHints?.length">
              <strong>前端代理：</strong
              >{{
                item.proxyHints
                  .map(
                    (p) =>
                      `${p.location}${p.targetPort ? " → :" + p.targetPort : ""}`,
                  )
                  .join("；")
              }}
            </div>
            <div v-if="item.buildCommand">
              <strong>构建命令：</strong><code>{{ item.buildCommand }}</code>
              <span v-if="item.artifactPath" class="muted">
                → {{ item.artifactPath }}</span
              >
            </div>
            <small v-if="item.evidence.length">
              识别依据：{{ item.evidence.join("、") }}
            </small>
          </div>
        </article>
      </ElCheckboxGroup>

      <div class="dialog-footer-actions">
        <ElButton :disabled="saving" @click="inspectionOpen = false">
          关闭
        </ElButton>
        <ElButton
          v-if="!inspectionRepoMismatch && selectedDirectories.length"
          type="primary"
          :loading="saving"
          @click="addSuggestions"
        >
          {{
            saving
              ? "正在登记…"
              : `登记所选 ${selectedDirectories.length} 个模块`
          }}
        </ElButton>
      </div>
    </div>
  </ElDialog>
</template>

<style scoped>
.mono-cell {
  font: 12px/1.5 var(--mono);
  color: #475569;
}
.project-form {
  display: grid;
  gap: 12px;
}
.project-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.form-pair {
  display: grid;
  gap: 0 12px;
  grid-template-columns: repeat(2, minmax(0, 1fr));
}
.source-picker {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: end;
  gap: 10px;
}
.inspection-mode-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}
.repo-url-bar {
  display: flex;
  align-items: flex-end;
  flex-wrap: wrap;
  gap: 10px;
}
.inspection-list {
  display: grid;
  gap: 10px;
}
.inspect-meta-lines {
  display: grid;
  gap: 4px;
  font-size: 12px;
  color: #334155;
  line-height: 1.5;
}
.inspect-meta-lines strong {
  font-weight: 500;
  color: #64748b;
}
.inspection-result {
  display: grid;
  gap: 6px;
  min-width: 0;
  border: 1px solid var(--border);
  border-radius: 6px;
  padding: 12px;
}
.inspection-result small {
  color: var(--muted);
  overflow-wrap: anywhere;
}
.inspection-result .result-choice {
  display: flex;
  align-items: center;
  gap: 8px;
}
@media (max-width: 600px) {
  .form-pair,
  .source-picker {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
