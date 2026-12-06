<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { ElConfigProvider } from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import NodeLayout from './layouts/NodeLayout.vue'
import { sessionState } from './session/state'

const route = useRoute()
const standalone = computed(() => Boolean(route.meta.standalone) || !sessionState.authenticated)
</script>

<template>
  <ElConfigProvider :locale="zhCn">
    <RouterView v-if="standalone" />
    <NodeLayout v-else>
      <RouterView />
    </NodeLayout>
  </ElConfigProvider>
</template>
