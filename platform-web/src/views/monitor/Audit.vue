<script setup lang="ts">
import AuditPage from '../../features/audit/AuditPage.vue'
import IpBlockPanel from '../../features/security/IpBlockPanel.vue'

defineOptions({ name: 'SystemAudit' })
</script>

<template>
  <AuditPage>
    <template #ip-blocks>
      <IpBlockPanel />
    </template>
  </AuditPage>
</template>
