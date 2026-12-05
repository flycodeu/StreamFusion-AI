<template>
  <main id="main-content" class="main-content" tabindex="-1">
    <slot />
  </main>
</template>

<style scoped>
.main-content {
  --content-spacing: clamp(18px, 1.7vw, 26px);
  flex: 1;
  width: 100%;
  min-width: 0;
  display: flex;
  flex-direction: column;
}
@media (max-width: 680px) {
  .main-content {
    --content-spacing: 14px;
  }
}
</style>
