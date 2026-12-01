<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import Icon from './Icon.vue'
import Status from './Status.vue'
interface Row {
  id: string; project: string; environment: string; actor: string; client: string
  command: string; status: string; release: string; verification: string; startedAt: string
}
const props = defineProps<{ project?: string; environment?: string; api: <T>(action: string, data: object) => Promise<T> }>()
const emit = defineEmits<{ open: [id: string] }>()
const { t, locale } = useI18n()
const tr = (zh: string, en: string) => locale.value === 'en' ? en : zh
const query = ref(''), cursors = ref(['']), next = ref(''), rows = ref<Row[]>([])
const error = ref(''), loading = ref(false)
let generation = 0, debounce: ReturnType<typeof setTimeout>, poll: ReturnType<typeof setInterval>
async function load() {
  const n = ++generation
  loading.value = true
  try {
    const data = await props.api<{tasks: Row[]; next?: string}>('history', { project: props.project, environment: props.environment,
      search: query.value, before: cursors.value[cursors.value.length - 1] })
    if (n !== generation) return
    rows.value = data.tasks
    next.value = data.next || ''
    error.value = ''
  } catch (e) { if (n === generation) error.value = e instanceof Error ? e.message : String(e) }
  finally { if (n === generation) loading.value = false }
}
function turn(forward: boolean) {
  if (forward) cursors.value.push(next.value)
  else cursors.value.pop()
  void load()
}
watch(query, () => {
  generation++
  loading.value = true
  cursors.value = ['']
  rows.value = []
  next.value = ''
  clearTimeout(debounce)
  debounce = setTimeout(load, 240)
})
onMounted(() => { void load(); poll = setInterval(() => { if (!loading.value && cursors.value.length === 1) void load() }, 6000) })
onBeforeUnmount(() => { generation++; clearTimeout(debounce); clearInterval(poll) })
</script>
<template>
  <section class="online-history">
    <h2>{{ t(project ? 'history' : 'allRuns') }}</h2>
    <label class="field"><input v-model="query" type="search" maxlength="200" class="migration-search"
      :aria-label="tr('搜索执行记录','Search runs')" :placeholder="tr('搜索项目、环境、版本、账号或任务编号','Search project, environment, release, user or task ID')" /></label>
    <p v-if="error" class="notice error" role="alert">{{ error }} <button class="text-button" @click="load">{{ t('retry') }}</button></p>
    <button v-for="row in rows" :key="row.id" class="team-task-row" @click="emit('open', row.id)">
      <Icon name="history" /><strong>{{ row.project }} / {{ row.environment }}<small>{{ row.command === 'plan' ? tr('预演','Preview') : t(row.command) }} · {{ row.release }}</small></strong>
      <span>{{ row.actor }} <small>{{ row.client }}</small></span><Status :value="row.status" />
      <time>{{ new Date(row.startedAt).toLocaleString(locale, { hour12: false }) }}</time><Icon name="chevron" :size="15" />
    </button>
    <p v-if="!rows.length && !error" class="migration-empty" role="status">{{ loading ? tr('正在读取记录…','Loading runs…') : tr('没有匹配的执行记录','No matching runs') }}</p>
    <div v-if="next || cursors.length > 1" class="dialog-actions">
      <button class="button compact" :disabled="loading || cursors.length < 2" @click="turn(false)">{{ t('previousPage') }}</button>
      <span>{{ tr('页','Page') }} {{ cursors.length }}</span>
      <button class="button compact" :disabled="loading || !next" @click="turn(true)">{{ t('nextPage') }}</button>
    </div>
  </section>
</template>
