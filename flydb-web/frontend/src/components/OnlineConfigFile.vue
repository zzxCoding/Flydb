<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ApiError } from '../api'
import type { ConfigSnapshot } from '../types'
import Icon from './Icon.vue'
const ConfigTextEditor = defineAsyncComponent(() => import('./ConfigTextEditor.vue').then(module => module.default))
interface Document { fileName: string; config: string; content: string; revision: string; references: string[] }
const props = defineProps<{ project: string; environment: string; alias: string; knownKeys: string[]
  defaults?: Record<string,string>; snapshot?: ConfigSnapshot; api: <T>(action: string, args: object) => Promise<T> }>()
const emit = defineEmits<{ dirty: [value: boolean]; busy: [value: boolean]; saved: [] }>()
const { t, locale } = useI18n()
const tr = (zh: string, en: string) => locale.value === 'en' ? en : zh
const original = ref<Document>(), disk = ref<Document>(), content = ref(''), busy = ref(false)
const error = ref(''), conflict = ref(false), saved = ref(false)
const dirty = computed(() => !!original.value && original.value.content !== content.value)
const target = { project: props.project, environment: props.environment, expectedConfig: props.alias }
watch(dirty, value => emit('dirty', value), { flush: 'sync' })
watch(busy, value => emit('busy', value), { flush: 'sync' })
watch(content, () => { saved.value = false }, { flush: 'sync' })
let mounted = true
function accept(file: Document) {
  original.value = file
  content.value = file.content
  disk.value = undefined
  conflict.value = false
}
async function read() {
  if (busy.value) return
  busy.value = true; error.value = ''; saved.value = false
  try {
    const file = await props.api<Document>('configFile',target)
    if (!mounted) return
    if (!dirty.value) accept(file)
    else if (file.revision !== original.value?.revision) { disk.value = file; conflict.value = true }
    else { disk.value = undefined; conflict.value = false }
  } catch (e) { if (mounted) error.value = e instanceof Error ? e.message : String(e) }
  finally { if (mounted) busy.value = false }
}
function merge(keep: boolean) {
  const latest = disk.value
  if (!latest) return
  const draft = content.value
  accept(latest)
  if (keep) content.value = draft
  error.value = ''
}
async function save() {
  if (!original.value || busy.value || !dirty.value || conflict.value) return
  busy.value = true; error.value = ''
  try {
    const file = await props.api<Document>('saveConfigFile', { ...target, revision: original.value.revision, content: content.value })
    if (!mounted) return
    accept(file); saved.value = true; emit('saved')
  } catch (e) {
    if (!mounted) return
    error.value = e instanceof Error ? e.message : String(e)
    if (e instanceof ApiError && e.code === 'CONFIG_CONFLICT') conflict.value = true
  } finally { if (mounted) busy.value = false }
}
onMounted(read)
onBeforeUnmount(() => { mounted = false; emit('busy',false) })
</script>
<template>
  <section class="online-settings source-config">
    <div class="section-heading">
      <div><h3>{{ original?.fileName || tr('服务器原文件','Server configuration file') }}</h3>
        <p class="muted">{{ tr('保存将写入服务器上的原文件。表单中单独设置的环境覆盖值仍优先生效。','Saving writes the original file on the server. Environment overrides in the form retain precedence.') }}</p>
      </div>
      <div class="actions">
        <span v-if="dirty" class="draft-badge">{{ t('unsaved') }}</span>
        <button class="button" :disabled="busy" @click="read">{{ t('reload') }}</button>
        <button class="button primary" :disabled="busy || !dirty || conflict" @click="save"><Icon name="check" :size="15" />{{ tr('保存原文件','Save original file') }}</button>
      </div>
    </div>
    <p v-if="original" class="muted small source-references">{{ tr('直接引用此文件','Direct references') }} · {{ original.references.join('，') }}</p>
    <p v-if="error" class="notice error" role="alert">{{ error }}</p>
    <p v-if="saved" class="notice success" role="status">{{ tr('已保存到服务器原文件','Saved to the original file on the server') }}</p>
    <p v-if="snapshot?.sources['flydb.driver-download'] === 'OFFLINE_MODE'" class="notice warning">{{ t('teamDriverOffline') }}</p>
    <section v-if="disk" class="source-comparison">
      <h3>{{ t('currentFile') }}</h3>
      <ConfigTextEditor :model-value="disk.content" :filename="disk.fileName" :known-keys="knownKeys" readonly :label="t('currentFile')" />
      <div class="actions"><button class="button" @click="merge(false)">{{ t('loadFileDiscard') }}</button>
        <button class="button" @click="merge(true)">{{ t('keepSourceDraft') }}</button></div>
      <h3>{{ t('myFileDraft') }}</h3>
    </section>
    <ConfigTextEditor v-if="original" v-model="content" :filename="original.fileName" :known-keys="knownKeys" :defaults="defaults"
      :disabled="busy" :label="tr('原始配置文件内容','Original configuration text')" @save="save" />
    <p v-else-if="busy" role="status" class="muted">{{ tr('正在读取服务器原文件…','Reading the original file…') }}</p>
  </section>
</template>
