<!-- Left branding illustration panel displayed on desktop viewports of the login screen. -->
<script setup lang="ts">
import { systemConfig } from '../../config/system'

const brandIcon = systemConfig.logo
const visualHighlights = ['多源流媒体接入', '实时视觉智能分析', '边缘节点协同管理'] as const
</script>

<template>
  <section class="login-visual" aria-label="平台品牌展示">
    <a class="login-brand" href="/login"
      ><img :src="brandIcon" alt="" width="38" height="38" /><span>{{ systemConfig.name }}</span></a
    >
    <div class="visual-content">
      <div class="stream-illustration" aria-hidden="true">
        <svg viewBox="0 0 560 330" fill="none">
          <path
            d="M124 94H230Q260 94 260 130V164M424 94H330Q300 94 300 130V164M130 258H230Q260 258 260 220V180M424 258H330Q300 258 300 220V180"
            stroke="#9EC2F2"
            stroke-width="3"
            stroke-dasharray="6 5"
          />
          <rect
            x="32"
            y="38"
            width="146"
            height="104"
            rx="12"
            fill="white"
            stroke="#C5DBF5"
            stroke-width="2"
          />
          <rect x="46" y="52" width="118" height="69" rx="6" fill="#E6F0FC" />
          <path d="m96 71 22 14-22 14V71Z" fill="#2878E8" opacity="0.82" />
          <path d="M57 131h51" stroke="#B8D2F2" stroke-width="3.5" stroke-linecap="round" />
          <rect
            x="378"
            y="38"
            width="146"
            height="104"
            rx="12"
            fill="white"
            stroke="#C5DBF5"
            stroke-width="2"
          />
          <path d="M397 67h29v29h-29zM441 67h29v29h-29zM485 67h18v29h-18z" fill="#DCEBFC" />
          <path d="M397 114h102" stroke="#B8D2F2" stroke-width="3.5" stroke-linecap="round" />
          <rect
            x="55"
            y="215"
            width="146"
            height="89"
            rx="12"
            fill="white"
            stroke="#C5DBF5"
            stroke-width="2"
          />
          <path
            d="M77 278v-25m29 25v-40m29 40v-17m29 17v-34"
            stroke="#5A9CF0"
            stroke-width="12"
            stroke-linecap="round"
          />
          <rect
            x="368"
            y="215"
            width="146"
            height="89"
            rx="12"
            fill="white"
            stroke="#C5DBF5"
            stroke-width="2"
          />
          <path
            d="M390 239h18m12 0h71M390 259h18m12 0h55M390 279h18m12 0h71"
            stroke="#A9C8F0"
            stroke-width="5"
            stroke-linecap="round"
          />
          <rect
            x="225"
            y="119"
            width="110"
            height="110"
            rx="26"
            fill="white"
            stroke="#BBD5F6"
            stroke-width="2.5"
          />
          <image :href="brandIcon" x="246" y="140" width="68" height="68" />
        </svg>
      </div>
      <h2>{{ systemConfig.loginTagline }}</h2>
      <p class="visual-subtitle">{{ systemConfig.name }} {{ systemConfig.description }}</p>
      <div class="visual-highlights" aria-label="平台核心能力">
        <span v-for="item in visualHighlights" :key="item" class="highlight-pill">{{ item }}</span>
      </div>
    </div>
  </section>
</template>

<style scoped>
.login-visual {
  position: relative;
  display: flex;
  flex-direction: column;
  padding: 36px 56px;
  background:
    radial-gradient(circle at 18% 22%, rgba(40, 120, 232, 0.11), transparent 46%),
    radial-gradient(circle at 82% 78%, rgba(59, 130, 246, 0.09), transparent 48%),
    linear-gradient(145deg, #eef4fc 0%, #e5effc 52%, #dce9fa 100%);
  border-right: 1px solid #e2eaf4;
  overflow: hidden;
}
.login-brand {
  display: inline-flex;
  align-items: center;
  gap: 12px;
  width: fit-content;
  font-size: 21px;
  font-weight: 600;
  color: #1e293b;
}
.visual-content {
  margin: auto;
  width: 100%;
  max-width: 620px;
  padding: 24px 0 48px;
  text-align: center;
}
.stream-illustration {
  max-width: 580px;
  margin: 0 auto 28px;
  filter: drop-shadow(0 12px 24px rgba(30, 64, 115, 0.06));
}
.stream-illustration svg {
  width: 100%;
  display: block;
}
.visual-content h2 {
  margin: 0 0 12px;
  color: #1e3a68;
  font-size: 28px;
  font-weight: 600;
  letter-spacing: 1.5px;
}
.visual-subtitle {
  margin: 0;
  font-size: 16px;
  color: #5b7290;
}
.visual-highlights {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 10px;
  margin-top: 24px;
}
.highlight-pill {
  display: inline-flex;
  align-items: center;
  padding: 6px 14px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.78);
  border: 1px solid rgba(186, 210, 242, 0.85);
  color: #2c5282;
  font-size: 13px;
  font-weight: 500;
  box-shadow: 0 2px 6px rgba(30, 58, 104, 0.04);
}
@media (max-width: 960px) {
  .login-visual {
    padding: 30px;
  }
  .visual-content h2 {
    font-size: 23px;
  }
}
@media (max-width: 768px) {
  .login-visual {
    display: none;
  }
}
</style>
