<script setup lang="ts">
import { computed, ref } from 'vue'
import { validOctet } from '../../model/address'
import { minScanPrefix } from './scanRange'

const props = defineProps<{ label: string; disabled: boolean }>()
const address = defineModel<string>({ required: true })
const prefix = defineModel<number>('prefix')
const prefixes = Array.from({ length: 33 - minScanPrefix }, (_, i) => i + minScanPrefix)
const parts = computed(() => address.value.split('.'))
const invalid = computed(() => parts.value.some((part) => part && !validOctet(part)))
const pasteError = ref('')
const group = ref<globalThis.HTMLElement>()
function focusPart(index: number) {
  const input = group.value?.querySelectorAll?.('input')[index]
  input?.focus()
  input?.select()
}
function update(index: number, event: globalThis.Event) {
  const input = event.currentTarget as globalThis.HTMLInputElement
  const value = input.value
  pasteError.value = ''
  if (!/^\d{0,3}$/.test(value)) {
    input.value = parts.value[index] ?? ''
    return
  }
  const next = Array.from({ length: 4 }, (_, i) => (i === index ? value : (parts.value[i] ?? '')))
  address.value = next.some(Boolean) ? next.join('.') : ''
  if (index < 3 && value.length === 3 && validOctet(value)) focusPart(index + 1)
}
function navigate(index: number, event: globalThis.KeyboardEvent) {
  const field = event.currentTarget as globalThis.HTMLInputElement
  if (event.key === '.') {
    event.preventDefault()
    // Auto-advance selects the next octet, which may already contain a value.
    const selected = field.selectionStart === 0 && field.selectionEnd === field.value.length
    if (!selected && validOctet(field.value) && index < 3) focusPart(index + 1)
  } else if (event.key === 'Backspace' && !field.value && index > 0) {
    event.preventDefault()
    focusPart(index - 1)
  }
}
function paste(event: globalThis.ClipboardEvent) {
  const text = event.clipboardData?.getData('text').trim()
  if (!text || /^\d{1,3}$/.test(text)) return
  event.preventDefault()
  const [ip, mask, ...extra] = text.split('/')
  const octets = ip?.split('.') ?? []
  if (
    extra.length ||
    octets.length !== 4 ||
    !octets.every(validOctet) ||
    (mask !== undefined &&
      (prefix.value === undefined || !prefixes.some((value) => String(value) === mask)))
  ) {
    pasteError.value = '粘贴失败，请检查地址格式。'
    return
  }
  pasteError.value = ''
  address.value = octets.join('.')
  if (mask !== undefined) prefix.value = Number(mask)
  focusPart(3)
}
</script>

<template>
  <div class="ip-field">
    <div
      ref="group"
      role="group"
      :aria-label="props.label"
      class="ipv4-address"
      :class="{ invalid, disabled }"
    >
      <template v-for="i in 4" :key="i">
        <span v-if="i > 1" aria-hidden="true">.</span>
        <input
          type="text"
          inputmode="numeric"
          autocomplete="off"
          spellcheck="false"
          maxlength="3"
          :disabled="disabled"
          :aria-label="label + ' 第 ' + i + ' 段'"
          :aria-invalid="!!parts[i - 1] && !validOctet(parts[i - 1]!)"
          :value="parts[i - 1] ?? ''"
          @input="update(i - 1, $event)"
          @keydown="navigate(i - 1, $event)"
          @paste="paste"
        />
      </template>
      <template v-if="prefix !== undefined">
        <span aria-hidden="true">/</span>
        <select
          :value="prefix"
          aria-label="网段前缀长度"
          :disabled="disabled"
          @change="prefix = Number(($event.target as globalThis.HTMLSelectElement).value)"
        >
          <option v-for="n in prefixes" :key="n" :value="n">{{ n }}</option>
        </select>
      </template>
    </div>
    <span v-if="invalid || pasteError" class="ip-error" role="status">{{
      invalid ? '每段请填写 0～255 的十进制整数。' : pasteError
    }}</span>
  </div>
</template>
<style scoped>
.ip-field {
  width: 100%;
  min-width: 0;
}
.ipv4-address {
  display: flex;
  align-items: center;
  height: var(--el-component-size, 32px);
  box-sizing: border-box;
  background: var(--el-fill-color-blank);
  border: 1px solid var(--el-border-color);
  border-radius: var(--el-border-radius-base);
  padding: 0 6px;
  color: var(--sf-text-primary);
  transition:
    border-color 140ms ease,
    box-shadow 140ms ease;
}
.ipv4-address:hover:not(.disabled) {
  border-color: var(--el-border-color-hover);
}
.ipv4-address:focus-within {
  border-color: var(--sf-primary);
  box-shadow: 0 0 0 2px rgba(37, 99, 235, 0.12);
}
.ipv4-address.invalid {
  border-color: var(--el-color-danger);
}
.ipv4-address.disabled {
  background: var(--el-disabled-bg-color);
}
.ipv4-address > span {
  color: var(--sf-text-muted);
  font-weight: 600;
  user-select: none;
}
.ipv4-address input,
.ipv4-address select {
  background: transparent;
  color: inherit;
  font-family: var(--sf-font-mono);
  font-size: var(--sf-fs-sub);
  font-variant-numeric: tabular-nums;
  border: 0;
}
.ipv4-address input {
  flex: 1;
  width: 0;
  min-width: 0;
  height: 80%;
  text-align: center;
  padding: 0;
  border-radius: 3px;
}
.ipv4-address input:focus {
  outline: 0;
  background: var(--sf-primary-soft);
}
.ipv4-address select {
  margin-left: 4px;
  max-width: 4em;
  cursor: pointer;
}
.ipv4-address select:focus {
  outline: 0;
}
.ip-error {
  color: var(--el-color-danger);
  font-size: var(--sf-fs-caption);
  line-height: 1.4;
}
</style>
