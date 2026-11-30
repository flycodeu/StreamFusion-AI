<script setup lang="ts">
import {
  ElAlert,
  ElButton,
  ElDialog,
  ElForm,
  ElFormItem,
  ElInput,
  ElOption,
  ElSelect,
} from "element-plus";
import type { useProjectEditor } from "./useProjectEditor";
import type { ProjectGitAccount } from "../../applicationProjects";
const props = defineProps<{
  editor: ReturnType<typeof useProjectEditor>;
  gitAccounts: ProjectGitAccount[];
}>();
const {
  projectEditorOpen,
  editingProject,
  projectDraft,
  formError,
  saving,
  saveProject,
} = props.editor;
</script>

<template>
  <ElDialog
    v-model="projectEditorOpen"
    :title="editingProject ? '编辑项目' : '新建项目'"
    width="min(560px, 94vw)"
    append-to-body
    :close-on-click-modal="false"
    :close-on-press-escape="!saving"
    :show-close="!saving"
  >
    <ElForm label-position="top" @submit.prevent="saveProject">
      <div class="form-pair">
        <ElFormItem label="项目名称" required>
          <ElInput
            v-model="projectDraft.name"
            maxlength="60"
            placeholder="请输入项目名称"
          />
        </ElFormItem>
        <ElFormItem label="项目简称（Code）">
          <ElInput
            v-model="projectDraft.code"
            maxlength="63"
            placeholder="例如 nt-camera，选填"
          />
        </ElFormItem>
      </div>
      <ElFormItem label="项目简介">
        <ElInput
          v-model="projectDraft.description"
          type="textarea"
          :rows="2"
          maxlength="1000"
          placeholder="选填"
        />
      </ElFormItem>
      <ElFormItem
        label="主仓库地址"
        :required="!!editingProject?.repositories[0]"
      >
        <ElInput
          v-model="projectDraft.repositoryUrl"
          placeholder="例如 https://git.example.com/team/project.git"
        />
      </ElFormItem>
      <div v-if="projectDraft.repositoryUrl" class="form-pair">
        <ElFormItem label="Git 分支">
          <ElInput v-model="projectDraft.branch" placeholder="例如 main" />
        </ElFormItem>
        <ElFormItem label="Ops 读取仓库的 Git 账号">
          <ElSelect
            v-model="projectDraft.gitAccountId"
            clearable
            placeholder="公开仓库可留空"
            style="width: 100%"
          >
            <ElOption label="公开仓库（无需认证）" value="" />
            <ElOption
              v-for="acc in gitAccounts"
              :key="acc.id"
              :label="`${acc.name} (${acc.authMethod})`"
              :value="acc.id"
            />
          </ElSelect>
        </ElFormItem>
      </div>
      <ElFormItem
        v-if="projectDraft.repositoryUrl"
        label="Jenkins 拉取仓库的凭据 ID"
      >
        <ElInput
          v-model="projectDraft.jenkinsCredentialId"
          clearable
          placeholder="公开仓库可留空"
        />
        <span class="field-hint"
          >填写 Jenkins 凭据列表中用于拉取此仓库的 ID。</span
        >
      </ElFormItem>
      <ElAlert
        v-if="formError"
        type="error"
        show-icon
        :closable="false"
        :title="formError"
        style="margin-bottom: 12px"
      />
      <div class="dialog-footer-actions">
        <ElButton :disabled="saving" @click="projectEditorOpen = false">
          取消
        </ElButton>
        <ElButton
          type="primary"
          native-type="submit"
          :loading="saving"
          :disabled="!projectDraft.name.trim()"
        >
          {{ saving ? "正在保存…" : "保存项目" }}
        </ElButton>
      </div>
    </ElForm>
  </ElDialog>
</template>

<style scoped>
.form-pair {
  display: grid;
  gap: 0 12px;
  grid-template-columns: repeat(2, minmax(0, 1fr));
}
@media (max-width: 600px) {
  .form-pair {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
