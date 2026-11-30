<script setup lang="ts">
import {
  ElAlert,
  ElButton,
  ElDialog,
  ElForm,
  ElFormItem,
  ElInput,
  ElInputNumber,
  ElOption,
  ElSelect,
  ElTabPane,
  ElTabs,
} from "element-plus";
import type { useModuleEditor } from "./useModuleEditor";
import {
  pipelineKinds,
  environmentPresets,
  dependencyPresets,
  profilePresets,
  runtimeModePresets,
} from "./modulePresets";
const props = defineProps<{ editor: ReturnType<typeof useModuleEditor> }>();
const {
  moduleEditorOpen,
  editingProject: project,
  moduleDraft,
  moduleEditorTab,
  newRepositoryBranch,
  newRepositoryJenkinsCredential,
  saving,
  formError,
  saveModule,
  onModuleKindChange,
  separateRepository,
} = props.editor;
</script>

<template>
  <ElDialog
    v-model="moduleEditorOpen"
    :title="moduleDraft.id ? '编辑模块' : '添加模块'"
    width="min(760px, 95vw)"
    append-to-body
    :close-on-click-modal="false"
    :close-on-press-escape="!saving"
    :show-close="!saving"
  >
    <ElForm label-position="top" @submit.prevent="saveModule">
      <ElTabs v-model="moduleEditorTab" style="margin-top: -6px">
        <ElTabPane label="基本信息与依赖" name="basic">
          <div class="form-pair">
            <ElFormItem label="模块名称" required>
              <ElInput
                v-model="moduleDraft.name"
                maxlength="60"
                placeholder="请输入模块名称"
              />
            </ElFormItem>
            <ElFormItem label="模块类型">
              <ElSelect
                v-model="moduleDraft.kind"
                style="width: 100%"
                @change="onModuleKindChange($event)"
              >
                <ElOption
                  v-for="(label, kind) in pipelineKinds"
                  :key="kind"
                  :label="label"
                  :value="kind"
                />
              </ElSelect>
            </ElFormItem>
          </div>
          <div class="form-pair">
            <ElFormItem label="代码仓库">
              <ElSelect v-model="moduleDraft.repositoryId" style="width: 100%">
                <ElOption label="未登记仓库" value="" />
                <ElOption
                  v-for="(repository, index) in project?.repositories"
                  :key="repository.id"
                  :label="index === 0 ? '主仓库' : repository.name"
                  :value="repository.id"
                />
                <ElOption label="登记其他仓库" :value="separateRepository" />
              </ElSelect>
            </ElFormItem>
            <ElFormItem label="源码目录">
              <ElInput
                v-model="moduleDraft.directory"
                placeholder="例如 platform-api，根目录填 ."
              />
            </ElFormItem>
          </div>

          <div
            v-if="moduleDraft.repositoryId === separateRepository"
            class="form-pair"
          >
            <ElFormItem label="仓库地址" required>
              <ElInput
                v-model="moduleDraft.repositoryUrl"
                placeholder="请输入 Git 仓库地址"
              />
            </ElFormItem>
            <ElFormItem label="Git 分支">
              <ElInput v-model="newRepositoryBranch" placeholder="main" />
            </ElFormItem>
          </div>
          <ElFormItem
            v-if="moduleDraft.repositoryId === separateRepository"
            label="Jenkins 拉取仓库的凭据 ID"
          >
            <ElInput
              v-model="newRepositoryJenkinsCredential"
              clearable
              placeholder="公开仓库可留空"
            />
          </ElFormItem>

          <div class="form-pair">
            <ElFormItem label="所需构建 / 运行环境">
              <ElSelect
                v-model="moduleDraft.environment"
                filterable
                allow-create
                default-first-option
                clearable
                placeholder="自动识别或选择运行环境（支持手动输入）"
                style="width: 100%"
              >
                <ElOption
                  v-for="item in environmentPresets"
                  :key="item"
                  :label="item"
                  :value="item"
                />
              </ElSelect>
            </ElFormItem>
            <ElFormItem label="推荐部署形态">
              <ElSelect
                v-model="moduleDraft.runtimeMode"
                filterable
                allow-create
                clearable
                placeholder="后端/算法推荐原生 systemd，前端推荐 Nginx 静态"
                style="width: 100%"
              >
                <ElOption
                  v-for="item in runtimeModePresets"
                  :key="item.value"
                  :label="item.label"
                  :value="item.value"
                />
              </ElSelect>
            </ElFormItem>
          </div>

          <ElFormItem label="依赖软件与中间件（支持搜索、多选或自填）">
            <ElSelect
              v-model="moduleDraft.dependencies"
              multiple
              filterable
              allow-create
              default-first-option
              clearable
              placeholder="例如 MySQL、Redis、Nginx、Java 21、SeaweedFS"
              style="width: 100%"
            >
              <ElOption
                v-for="dep in dependencyPresets"
                :key="dep"
                :label="dep"
                :value="dep"
              />
            </ElSelect>
          </ElFormItem>

          <ElFormItem label="模块描述">
            <ElInput
              v-model="moduleDraft.description"
              maxlength="200"
              placeholder="例如 平台后端核心服务"
            />
          </ElFormItem>
          <p class="muted" style="margin: 0 0 8px; font-size: 12px">
            模块访问地址由系统根据「运行配置」中所绑定的目标服务器及端口 / Nginx
            站点自动计算，无需手填。
          </p>
        </ElTabPane>

        <ElTabPane label="构建与识别信息" name="build">
          <ElAlert
            title="Jenkins QA 按模块类型使用预设流程。下列命令和路径来自仓库识别，供核对。"
            type="info"
            show-icon
            :closable="false"
            style="margin-bottom: 12px"
          />
          <div class="form-pair">
            <ElFormItem label="构建命令">
              <ElInput
                v-model="moduleDraft.buildCommand"
                placeholder="未识别"
                readonly
              />
            </ElFormItem>
            <ElFormItem label="产物输出路径">
              <ElInput
                v-model="moduleDraft.artifactPath"
                placeholder="未识别"
                readonly
              />
            </ElFormItem>
          </div>

          <div class="form-pair">
            <ElFormItem label="测试命令">
              <ElInput
                v-model="moduleDraft.testCommand"
                placeholder="未识别"
                readonly
              />
            </ElFormItem>
          </div>

          <div class="form-pair">
            <ElFormItem label="默认服务端口">
              <ElInputNumber
                v-model="moduleDraft.defaultPort"
                :min="0"
                :max="65535"
                controls-position="right"
                style="width: 100%"
              />
            </ElFormItem>
            <ElFormItem label="健康检查路径">
              <ElInput
                v-model="moduleDraft.healthPath"
                placeholder="例如 /actuator/health（选填）"
              />
            </ElFormItem>
          </div>

          <div class="form-pair">
            <ElFormItem label="可选环境 Profile">
              <ElSelect
                v-model="moduleDraft.profiles"
                multiple
                filterable
                allow-create
                default-first-option
                clearable
                placeholder="例如 dev、test、prod"
                style="width: 100%"
              >
                <ElOption
                  v-for="p in profilePresets"
                  :key="p"
                  :label="p"
                  :value="p"
                />
              </ElSelect>
            </ElFormItem>
            <ElFormItem label="手工环境检测命令（选填）">
              <ElInput
                v-model="moduleDraft.checkCommand"
                placeholder="登记供人工参考；Jenkins 按模块类型检查环境"
              />
            </ElFormItem>
          </div>

          <ElFormItem label="启动命令参考">
            <ElInput
              v-model="moduleDraft.startCommand"
              type="textarea"
              :rows="2"
              placeholder="例如 sh mvnw spring-boot:run 或 uv run --locked python -m app"
            />
          </ElFormItem>

          <div
            v-if="
              moduleDraft.envHints?.length || moduleDraft.proxyHints?.length
            "
            class="hint-summary"
          >
            <span v-if="moduleDraft.envHints?.length" class="muted">
              已识别 {{ moduleDraft.envHints.length }} 项外部配置变量：
              {{
                moduleDraft.envHints
                  .slice(0, 8)
                  .map((h) => h.name)
                  .join("、")
              }}
              <template v-if="moduleDraft.envHints.length > 8">…</template>
            </span>
            <span v-if="moduleDraft.proxyHints?.length" class="muted">
              已识别前端代理路径：
              {{ moduleDraft.proxyHints.map((p) => p.location).join("、") }}
            </span>
          </div>
        </ElTabPane>
      </ElTabs>

      <ElAlert
        v-if="formError"
        type="error"
        show-icon
        :closable="false"
        :title="formError"
        style="margin: 10px 0 12px"
      />
      <div class="dialog-footer-actions">
        <ElButton :disabled="saving" @click="moduleEditorOpen = false">
          取消
        </ElButton>
        <ElButton
          type="primary"
          native-type="submit"
          :loading="saving"
          :disabled="!moduleDraft.name.trim()"
        >
          {{ saving ? "正在保存…" : "保存模块" }}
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
.hint-summary {
  display: grid;
  gap: 4px;
  padding: 8px 10px;
  background: #f8fafc;
  border: 1px solid var(--border);
  border-radius: 6px;
  font-size: 12px;
}
@media (max-width: 600px) {
  .form-pair {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
