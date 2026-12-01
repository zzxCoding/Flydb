<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import ConfigCatalog from './ConfigCatalog.vue'
import type { ConfigSnapshot } from '../types'

const props = defineProps<{ snapshot: ConfigSnapshot; knownKeys: string[]; editableKeys: string[]
  defaults: Record<string, string>; manage: boolean; busy: boolean }>()
const emit = defineEmits<{ save: [values: Record<string, string | null>]; dirty: [value: boolean]; reload: [] }>()
const { t, locale } = useI18n()
const draft = ref({ ...props.snapshot.values })
watch(() => props.snapshot.revision, () => { draft.value = { ...props.snapshot.values } })
const changes = computed(() => {
  const result: Record<string, string | null> = {}
  for (const key of new Set([...Object.keys(draft.value), ...Object.keys(props.snapshot.values)])) {
    if (draft.value[key] !== props.snapshot.values[key]) result[key] = draft.value[key] ?? null
  }
  return result
})
const count = computed(() => Object.keys(changes.value).length)
watch(count, n => emit('dirty', n > 0))
function reload() {
  if (count.value && !window.confirm(locale.value === 'en' ? 'Discard your changes and reload?' : '放弃未保存的修改，重新加载配置？')) return
  emit('reload')
}
</script>

<template>
  <div class="online-settings">
    <div class="section-heading">
      <h3>{{ t('configCatalog') }}</h3>
      <div class="actions">
        <span v-if="count" aria-live="polite">{{ locale === 'en' ? count + ' changed' : count + ' 项待保存' }}</span>
        <button class="button" :disabled="busy" @click="reload">{{ locale === 'en' ? 'Reload' : '重新加载' }}</button>
        <button v-if="manage" class="button primary" :disabled="busy || !count" @click="emit('save', changes)">{{ t('save') }}</button>
      </div>
    </div>
    <fieldset :disabled="busy" class="online-config-fields">
      <ConfigCatalog :model-value="draft" :known-keys="knownKeys" :defaults="defaults" :snapshot="snapshot"
        :editable-keys="editableKeys" :read-only="!manage" @set="(key, value) => draft[key] = value" @remove="key => delete draft[key]" />
    </fieldset>
  </div>
</template>
