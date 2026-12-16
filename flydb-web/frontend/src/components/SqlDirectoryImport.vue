<script setup lang="ts">
import { computed, ref } from 'vue'
import { NModal } from 'naive-ui'
import { useI18n } from 'vue-i18n'
import Pagination from './Pagination.vue'

const props = defineProps<{
  files: File[]
  existing: { path: string; size: number }[]
  destination: string
  busy: boolean
  error: string
}>()
const emit = defineEmits<{ close: []; apply: [entries: { name: string; input: File }[], overwrite: boolean] }>()
const { locale } = useI18n()
const tr = (zh: string, en: string) => locale.value === 'en' ? en : zh
const overwrite = ref(false), page = ref(0)
const pageSize = 12
const root = computed(() => props.files[0]?.webkitRelativePath?.split('/')[0])
const existing = computed(() => new Map(props.existing.map(file => [file.path, file.size])))
const entries = computed(() => props.files.filter(file => /\.sql$/i.test(file.name)).map(input => {
  // 浏览器返回「选中的文件夹/子目录/文件」，版本内只保留文件夹下的相对路径。
  const relative = input.webkitRelativePath
  const name = relative?.includes('/') ? relative.slice(relative.indexOf('/') + 1) : ''
  return { name, input, conflict: existing.value.has(name) }
}).sort((a, b) => Number(b.conflict) - Number(a.conflict) || a.name.localeCompare(b.name)))
const conflicts = computed(() => entries.value.filter(item => item.conflict).length)
const selected = computed(() => entries.value.filter(item => overwrite.value || !item.conflict))
const problem = computed(() => {
  if (!entries.value.length) return tr('这个目录和子目录中没有 .sql 文件。','No .sql files found in this folder or its subfolders.')
  if (entries.value.some(item => !item.name)) return tr('无法读取子目录路径，请换用支持选择文件夹的浏览器。','Use a browser that supports folder selection.')
  if (existing.value.size + entries.value.length - conflicts.value > 20000)
    return tr('合并后超过 20,000 个文件，请选择更小的目录。','The merged draft would exceed 20,000 files. Select a smaller folder.')
  const total = props.existing.reduce((sum, file) => sum + file.size, 0)
    + selected.value.reduce((sum, file) => sum + file.input.size - (existing.value.get(file.name) || 0), 0)
  if (total > 512 * 1024 * 1024) return tr('合并后超过 512 MiB，请选择更小的目录。','The merged draft would exceed 512 MiB. Select a smaller folder.')
  return ''
})
</script>

<template>
  <NModal :show="true" :mask-closable="false" :close-on-esc="!busy" @update:show="show => { if (!show && !busy) emit('close') }">
    <div class="dialog-surface sql-directory" role="dialog" aria-modal="true" aria-labelledby="sql-directory-title">
      <div class="profile-dialog">
        <header class="dialog-header"><h2 id="sql-directory-title">{{ tr('导入 SQL 目录', 'Import SQL folder') }}</h2></header>
        <div class="profile-dialog-body">
          <strong>{{ root }}</strong>
          <span class="muted"> · {{ entries.length }} SQL · {{ tr('忽略其他文件 ', 'Other files ignored ') }}{{ files.length - entries.length }}</span>
          <p class="muted">{{ destination }}</p>
          <label v-if="conflicts" class="overwrite">
            <input type="checkbox" v-model="overwrite" :disabled="busy" />
            {{ tr('覆盖相同路径的文件', 'Overwrite matching paths') }} ({{ conflicts }})
          </label>
          <ul v-if="entries.length">
            <li v-for="entry in entries.slice(page * pageSize, (page + 1) * pageSize)" :key="entry.name">
              <code>{{ entry.name }}</code>
              <span :class="entry.conflict ? 'conflict' : 'accent'">{{ entry.conflict
                ? overwrite ? tr('覆盖','Replace') : tr('跳过','Skip') : tr('新增','Add') }}</span>
            </li>
          </ul>
          <Pagination v-if="entries.length > pageSize" v-model="page" :total="entries.length" :size="pageSize" />
          <div v-if="problem || error" class="notice error" role="alert">{{ problem || error }}</div>
        </div>
        <footer class="dialog-actions">
          <button class="button" :disabled="busy" @click="emit('close')">{{ tr('取消','Cancel') }}</button>
          <button class="button primary" :disabled="busy || !!problem || !selected.length" @click="emit('apply', selected, overwrite)">
            {{ busy ? tr('正在导入…','Importing…') : tr('导入到草稿','Import to draft') + ' (' + selected.length + ')' }}
          </button>
        </footer>
      </div>
    </div>
  </NModal>
</template>

<style scoped>
.sql-directory { padding: 0; overflow: hidden; overflow-wrap: anywhere; }
.overwrite { display: flex; align-items: center; gap: 8px; margin-bottom: 12px; cursor: pointer; }
ul { list-style: none; padding: 0; margin: 0; }
li { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 9px 0; border-top: 1px solid var(--line); font-size: 13px; }
li span { flex-shrink: 0; }
.conflict { color: var(--warning); }
</style>
