<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import Icon from './Icon.vue'
import Pagination from './Pagination.vue'
import SqlDirectoryImport from './SqlDirectoryImport.vue'

const SqlEditor = defineAsyncComponent(() => import('./SqlPreview.vue').then(module => module.default))
interface FileInfo { path: string; size: number }
interface Draft { revision: string; base: string; source: string; updatedBy?: string; updatedAt?: string; files: FileInfo[] }
interface Release { sha256: string; source: string; publishedBy?: string; publishedAt?: string; files: FileInfo[] }
interface Buffer { original: string; path: string; saved?: string; text?: string; naming?: { description: string; version: string; directory: string } }
const props = defineProps<{
  project: string; environment: string; releases: string[]; release: string; manage: boolean; encoding?: string
  api: <T>(action: string, args?: object) => Promise<T>
  request: (path: string, init: RequestInit) => Promise<Response>
}>()
const emit = defineEmits<{ published: [name: string]; removed: [name: string]; dirty: [value: boolean]; busy: [value: boolean]; select: [name: string] }>()
const { locale } = useI18n()
const tr = (zh: string, en: string) => locale.value === 'en' ? en : zh
const sqlLimit = 512 * 1024
const draftKey = '@draft'
const source = ref(''), draft = ref<Draft>(), info = ref<Release>(), buffer = ref<Buffer>()
const busy = ref(false), error = ref(''), feedback = ref(''), query = ref(''), page = ref(0)
const descriptionInput = ref<HTMLInputElement>()
const folderInput = ref<HTMLInputElement>(), folderFiles = shallowRef<File[]>([])
const removedName = ref('')
const publishName = ref(''), publishedName = ref(''), pathInput = ref<HTMLInputElement>(), editorKey = ref(0), sqlInput = ref<HTMLInputElement>(), zipInput = ref<HTMLInputElement>()
const target = computed(() => ({ project: props.project, environment: props.environment }))
const working = computed(() => source.value === draftKey)
const hasDraft = computed(() => !!draft.value && draft.value.revision !== 'none')
const matchingDraft = computed(() => !working.value && hasDraft.value && !!source.value && draft.value?.base === source.value)
const editable = computed(() => props.manage && !!draft.value && !matchingDraft.value)
const files = computed(() => (working.value ? draft.value?.files : info.value?.files) || [])
const matches = computed(() => files.value.filter(f => f.path.toLowerCase().includes(query.value.trim().toLowerCase())))
const pageSize = 30
const dirty = computed(() => !!buffer.value && (buffer.value.path !== buffer.value.original || buffer.value.text !== buffer.value.saved || !!buffer.value.naming?.description || !!buffer.value.naming?.version || !!buffer.value.naming?.directory))
const draftLabel = computed(() => draft.value?.base ? tr('草稿 · 基于 ', 'Draft from ') + draft.value.base :
  draft.value?.source === 'upload' ? tr('草稿 · 上传的 ZIP', 'Draft from ZIP') : tr('共享草稿', 'Shared draft'))
const folderTarget = computed(() => props.project + ' / ' + props.environment + ' · ' + (hasDraft.value
  ? tr('合并到', 'Merge into ') + draftLabel.value
  : source.value ? tr('基于当前版本创建草稿 ', 'Create draft from ') + source.value : tr('创建共享草稿', 'Create shared draft')))
const date = (value: string) => new Date(value).toLocaleString(locale.value, { hour12: false })
const leaf = (path: string) => path.slice(path.lastIndexOf('/') + 1)
const directory = (path: string) => path.slice(0, Math.max(0, path.lastIndexOf('/')))
const canRead = (file: FileInfo) => file.size <= sqlLimit && file.path.toLowerCase().endsWith('.sql')
watch(busy, value => emit('busy', value), { flush: 'sync' })
watch(dirty, value => emit('dirty', value), { flush: 'sync' })
watch(query, () => { page.value = 0 })
function discard() {
  return !dirty.value || window.confirm(tr('放弃当前文件未保存的修改？', 'Discard unsaved changes to this file?'))
}

let generation = 0
async function run(action: (id: number) => Promise<void>) {
  const id = ++generation
  busy.value = true
  error.value = feedback.value = ''
  try { await action(id) }
  catch (e) { if (id === generation) error.value = e instanceof Error ? e.message : String(e) }
  finally { if (id === generation) busy.value = false }
}
onBeforeUnmount(() => { generation++; emit('busy', false) })

async function read(file: FileInfo, id: number) {
  buffer.value = { original: file.path, path: file.path }
  let text: string | undefined
  if (canRead(file)) {
    const result = await props.api<{text: string; revision: string}>(working.value ? 'draftFile' : 'releaseFile', {
      ...target.value, path: file.path, ...(working.value ? {} : { release: source.value }),
    })
    if (id !== generation) return
    if (working.value && result.revision !== draft.value?.revision)
      throw new Error(tr('草稿已更新，请重新加载文件。', 'The draft changed. Reload the files.'))
    text = result.text
  }
  if (id === generation) {
    buffer.value = { original: file.path, path: file.path, text, saved: text }
    editorKey.value++
  }
}
function selectFile(file: FileInfo) {
  if (busy.value || buffer.value?.original === file.path || !discard()) return
  void run(id => read(file, id))
}
async function showSource(value: string, id: number, preferPath?: string) {
  source.value = value
  query.value = ''
  page.value = 0
  buffer.value = undefined
  info.value = undefined
  if (!working.value && value) {
    const release = await props.api<Release>('releaseFiles', { ...target.value, release: value })
    if (id !== generation) return
    info.value = release
  }
  const first = files.value.find(f => f.path === preferPath) || files.value.find(canRead) || files.value[0]
  if (first) {
    page.value = Math.floor(files.value.indexOf(first) / pageSize)
    await read(first, id)
  }
}
let explicitRelease = false
function load(preference?: string, path?: string) {
  return run(async id => {
    const current = props.manage ? await props.api<Draft>('draft', target.value) : undefined
    if (id !== generation) return
    draft.value = current
    const resume = hasDraft.value && (preference === draftKey || (preference === undefined &&
      (!current?.base || current.base === props.release || !props.release)))
    await showSource(resume ? draftKey : props.release, id, path)
    if (id === generation && removedName.value) {
      feedback.value = tr('已从此环境移除版本 ', 'Removed release from this environment: ') + removedName.value
      removedName.value = ''
    }
    if (id === generation && publishedName.value && publishedName.value === source.value) {
      feedback.value = tr('已发布新版本 ', 'Published release ') + publishedName.value
      publishedName.value = ''
    }
  })
}
watch(() => [props.project, props.environment, props.release], () => {
  folderFiles.value = []
  const preference = explicitRelease ? props.release : undefined
  explicitRelease = false
  buffer.value = undefined
  info.value = undefined
  publishName.value = ''
  void load(preference)
}, { immediate: true })
function changeSource(event: Event) {
  const select = event.target as HTMLSelectElement, next = select.value
  select.value = source.value
  if (busy.value || !discard()) return
  if (next !== draftKey && next !== props.release) {
    explicitRelease = true
    emit('select', next)
  } else void load(next)
}
function resumeDraft() {
  if (!busy.value && discard()) void load(draftKey, buffer.value?.original)
}
function newFile() {
  if (busy.value || !discard()) return
  buffer.value = { original: '', path: '', saved: '', text: '', naming: { description: '', version: '', directory: '' } }
  editorKey.value++
  void nextTick(() => descriptionInput.value?.focus())
  error.value = feedback.value = ''
}
async function suggestName() {
  const file = buffer.value, fields = file?.naming
  if (!file || !fields?.description.trim() || !draft.value || busy.value) return
  await run(async id => {
    const result = await props.api<{path: string}>('suggestScript', {
      ...target.value, revision: draft.value!.revision, release: working.value ? '' : source.value,
      description: fields.description.trim(), ...(fields.version.trim() && { scriptVersion: fields.version.trim() }),
      ...(fields.directory.trim() && { directory: fields.directory.trim() }),
    })
    if (id === generation && buffer.value === file) {
      file.path = result.path
      file.naming = undefined
      await nextTick()
      pathInput.value?.focus()
    }
  })
}
async function importSql(event: Event) {
  const input = event.target as HTMLInputElement, file = input.files?.[0]
  input.value = ''
  if (!file || busy.value || !discard()) return
  await run(async id => {
    if (!canRead({path: file.name, size: file.size})) throw new Error(tr('请选择 512 KiB 以内的 SQL 文件', 'Choose a SQL file up to 512 KiB'))
    const bytes = await file.arrayBuffer()
    let text: string
    try { text = new TextDecoder(props.encoding || 'UTF-8', { fatal: true, ignoreBOM: true }).decode(bytes) }
    catch { throw new Error(tr('文件编码与环境配置不一致', 'File encoding differs from the environment setting')) }
    if (id !== generation) return
    buffer.value = { original: '', path: file.name, text, saved: '' }
    editorKey.value++
  })
}
function replaceMessage() {
  return tr('此操作将替换当前环境已有的「', 'This will replace the existing “') + draftLabel.value +
    tr('」。继续？', '”. Continue?')
}
// 打开已发布文件只读取数据。第一次写入携带基础版本和草稿修订号，由服务器一次提交。
function mutation() {
  return { ...target.value, revision: draft.value!.revision,
    ...(working.value ? {} : { base: source.value, replaceDraft: hasDraft.value }) }
}
function reveal(path: string) {
  if (!matches.value.some(f => f.path === path)) query.value = ''
  const index = matches.value.findIndex(f => f.path === path)
  page.value = Math.floor(Math.max(0, index) / pageSize)
}
async function save() {
  const file = buffer.value
  if (!editable.value || !file || busy.value || !file.path.trim() || !dirty.value) return
  if (!working.value && hasDraft.value && !window.confirm(replaceMessage())) return
  await run(async () => {
    const path = file.path.trim()
    const updated = await props.api<Draft>('saveFile', { ...mutation(), path,
      ...(file.original ? { originalPath: file.original } : { createOnly: true }),
      ...(!file.original || file.text !== file.saved ? { text: file.text } : {}),
    })
    source.value = draftKey
    draft.value = updated
    reveal(path)
    const renamed = !!file.original && file.original !== path
    buffer.value = { original: path, path, saved: file.text, text: file.text }
    // 扩展名变化后按新类型展示，二进制改名不经文本编解码。
    const entry = updated.files.find(f => f.path === path)
    if (entry && canRead(entry) !== (file.text !== undefined)) {
      buffer.value = { original: path, path }
      if (canRead(entry)) await read(entry, generation)
    }
    feedback.value = renamed ? tr('已在草稿中更名为 ', 'Renamed in draft to ') + path : tr('文件已保存到草稿', 'File saved to draft')
  })
}
async function removeFile(file: FileInfo) {
  if (!editable.value || busy.value) return
  const selected = buffer.value?.original === file.path
  let prompt = tr('从草稿删除文件「', 'Remove “') + file.path + tr('」？已发布版本仍保留此文件。', '” from the draft? Published versions retain this file.')
  if (selected && dirty.value) prompt += '\n' + tr('此文件未保存的修改也会丢弃。', 'Unsaved edits to this file will be discarded.')
  if (!working.value && hasDraft.value) prompt += '\n' + replaceMessage()
  if (!window.confirm(prompt)) return
  await run(async id => {
    const index = files.value.findIndex(f => f.path === file.path)
    draft.value = await props.api<Draft>('deleteFile', { ...mutation(), path: file.path })
    source.value = draftKey
    if (selected) {
      buffer.value = undefined
      const next = files.value[Math.min(index, files.value.length - 1)]
      if (next) { reveal(next.path); await read(next, id) }
    } else page.value = Math.min(page.value, Math.max(0, Math.ceil(matches.value.length / pageSize) - 1))
    feedback.value = tr('已从草稿删除 ', 'Removed from draft: ') + file.path
  })
}
function scanDirectory(event: Event) {
  const input = event.target as HTMLInputElement
  const selected = Array.from(input.files || [])
  input.value = ''
  if (!selected.length || busy.value || !draft.value) return
  error.value = feedback.value = ''
  folderFiles.value = selected
}
async function uploadDirectory(entries: { name: string; input: File }[], overwrite: boolean) {
  if (busy.value || !draft.value || !entries.length || !discard()) return
  const headers: Record<string, string> = {
    'Content-Type': 'application/zip', 'X-Flydb-Draft-Revision': draft.value.revision,
  }
  // 有草稿时始终合并到该草稿，避免浏览其他版本时无意替换同事的文件。
  if (!hasDraft.value && source.value) headers['X-Flydb-Base'] = source.value
  if (overwrite) headers['X-Flydb-Overwrite'] = 'true'
  await run(async id => {
    const { downloadZip } = await import('client-zip')
    const body = await downloadZip(entries).blob()
    if (id !== generation) return
    if (body.size > 512 * 1024 * 1024) throw new Error(tr('上传包超过 512 MiB，请分批导入。', 'Upload exceeds 512 MiB. Import in smaller batches.'))
    const response = await props.request('/team/importSql/' + props.project + '/' + props.environment, { method: 'POST', headers, body })
    const data = await response.json()
    if (id !== generation) return
    if (!response.ok) throw new Error(data.detail || String(response.status))
    draft.value = data
    folderFiles.value = []
    feedback.value = tr(`已将 ${entries.length} 个 SQL 文件导入共享草稿`, `Imported ${entries.length} SQL files into the shared draft`)
    await showSource(draftKey, id, entries[0].name)
  })
}
async function uploadZip(event: Event) {
  const input = event.target as HTMLInputElement, file = input.files?.[0]
  input.value = ''
  if (!file || busy.value || !draft.value || !discard()) return
  if (!file.name.toLowerCase().endsWith('.zip') || file.size > 512 * 1024 * 1024) {
    error.value = tr('请选择 512 MiB 以内的 ZIP 文件', 'Choose a ZIP up to 512 MiB')
    return
  }
  if (hasDraft.value && !window.confirm(replaceMessage())) return
  await run(async id => {
    const response = await props.request('/team/upload/' + props.project + '/' + props.environment, {
      method: 'POST', headers: { 'Content-Type': 'application/zip', 'X-Flydb-Draft-Revision': draft.value!.revision }, body: file,
    })
    const data = await response.json()
    if (!response.ok) throw new Error(data.detail || String(response.status))
    draft.value = data
    await showSource(draftKey, id)
    feedback.value = tr('ZIP 已载入草稿', 'ZIP imported into the draft')
  })
}
async function begin(base: string) {
  if (busy.value || !draft.value || !discard() || (hasDraft.value && !window.confirm(replaceMessage()))) return
  await run(async id => {
    draft.value = await props.api<Draft>('beginDraft', { ...target.value, revision: draft.value!.revision, base })
    await showSource(draftKey, id)
  })
}
async function removeRelease() {
  const name = source.value
  if (!props.manage || busy.value || !props.releases.includes(name)) return
  const scope = props.project + '/' + props.environment
  let prompt = tr('从 ', 'Remove ') + scope + tr(' 移除整份版本「', ' release “') + name + tr('」？', '”?')
  prompt += '\n' + tr('移除后，此环境无法再用它发起任务。已有任务、共享草稿和其他环境的版本都会保留。', 'This environment can no longer start tasks with this release. Existing tasks, the shared draft and releases in other environments are retained.')
  prompt += '\n' + tr('此环境发布新版本时需使用新的版本名。', 'Future releases in this environment need a new name.')
  if (dirty.value) prompt += '\n' + tr('当前文件未保存的修改将丢弃。', 'Unsaved edits to this file will be discarded.')
  if (!window.confirm(prompt)) return
  await run(async id => {
    await props.api('removeRelease', { ...target.value, release: name })
    if (id !== generation) return
    buffer.value = undefined
    removedName.value = name
    emit('removed', name)
  })
}
async function publish() {
  if (!working.value || busy.value || dirty.value || !draft.value?.files.length || !publishName.value.trim()) return
  await run(async () => {
    const result = await props.api<{release: string}>('publish', { ...target.value, revision: draft.value!.revision, release: publishName.value.trim() })
    publishName.value = ''
    buffer.value = undefined
    draft.value = undefined
    explicitRelease = true
    publishedName.value = result.release
    emit('published', result.release)
  })
}
</script>

<template>
  <section class="artifacts">
    <div class="section-heading artifact-heading">
      <div><h2>{{ tr('版本文件', 'Release files') }}</h2>
        <p class="muted small">{{ manage ? tr('改动先保存到共享草稿，准备好后再发布新版本。', 'Save changes to the shared draft, then publish a new release when ready.') : tr('选择文件查看已发布的 SQL。', 'Select a file to read its published SQL.') }}</p>
      </div>
      <div v-if="manage" class="actions">
        <input type="file" ref="folderInput" hidden webkitdirectory multiple @change="scanDirectory" />
        <button class="button compact" :disabled="busy || !draft || (!!source && !working && !info)" @click="folderInput?.click()"><Icon name="folder" />{{ tr('导入 SQL 目录', 'Import SQL folder') }}</button>
        <input type="file" ref="zipInput" hidden accept=".zip,application/zip" @change="uploadZip" />
        <button class="button compact" :disabled="busy || !draft" @click="zipInput?.click()"><Icon name="upload" />{{ tr('上传版本 ZIP', 'Upload release ZIP') }}</button>
      </div>
    </div>
    <SqlDirectoryImport v-if="manage && draft && folderFiles.length" :files="folderFiles" :busy="busy" :error="error"
      :existing="hasDraft ? draft.files : files" :destination="folderTarget" @close="folderFiles = []" @apply="uploadDirectory" />
    <div class="file-toolbar">
      <label class="inline-field">{{ tr('版本', 'Version') }}
        <select :value="source" :disabled="busy || (!releases.length && !hasDraft)" @change="changeSource">
          <option v-if="!releases.length && !hasDraft" value="">{{ tr('尚无版本', 'No releases yet') }}</option>
          <option v-if="hasDraft" :value="draftKey">{{ draftLabel }}</option>
          <option v-for="r in releases" :key="r" :value="r">{{ r }}</option>
        </select>
      </label>
      <button v-if="manage && source && !working && !matchingDraft" class="button compact" :disabled="busy || !draft || !info" @click="begin(source)">{{ tr('从此版本建草稿', 'Create draft from this release') }}</button>
      <button v-if="matchingDraft" class="button compact" :disabled="busy" @click="resumeDraft">{{ tr('继续编辑草稿', 'Continue editing draft') }}</button>
      <button v-if="manage" class="button compact" :disabled="busy || !draft" @click="begin('')">{{ tr('建立空草稿', 'Create empty draft') }}</button>
      <button v-if="manage && releases.includes(source)" class="button compact danger" :disabled="busy" @click="removeRelease"><Icon name="trash" :size="15" />{{ tr('移除版本', 'Remove release') }}</button>
    </div>
    <div v-if="working ? draft?.updatedAt : info" class="artifact-meta">
      <span v-if="working && draft?.updatedAt" class="muted small">{{ tr('最近保存', 'Last saved') }} · {{ draft.updatedBy }} · {{ date(draft.updatedAt) }}</span>
      <span v-else-if="info && !working" class="muted small">{{ info.source === 'copy' ? tr('来自副本源版本','Copied release') : info.source === 'catalog' ? tr('服务器登记', 'Registered on server') : tr('已发布', 'Published') }}<template v-if="info.publishedBy"> · {{ info.publishedBy }} · {{ date(info.publishedAt!) }}</template></span>
      <details v-if="info && !working" class="muted small"><summary>{{ tr('校验值', 'Checksum') }} · SHA-256</summary><code>{{ info.sha256 }}</code></details>
    </div>
    <p v-if="feedback" class="accent small" role="status">{{ feedback }}</p>
    <p v-if="error" class="notice error" role="alert">{{ error }}
      <button class="text-button" :disabled="busy" @click="discard() && load(source, buffer?.original)">{{ tr('重新加载文件', 'Reload files') }}</button>
    </p>
    <form v-if="manage && working && draft" class="publish-form file-publish" @submit.prevent="publish">
      <label class="field">{{ tr('新版本名', 'New version name') }}<input v-model="publishName" placeholder="v1.1" required pattern="[A-Za-z0-9][A-Za-z0-9_.\-]{0,63}" /></label>
      <button class="button primary" :disabled="busy || dirty || !draft.files.length || !publishName.trim()">{{ tr('发布为新版本', 'Publish new version') }}</button>
      <small class="muted">{{ dirty ? tr('先保存文件再发布', 'Save the file before publishing') : tr('发布后可在「迁移」中预演', 'Preview the new release in Migrations') }}</small>
    </form>
    <div class="artifact-workspace" :aria-busy="busy">
      <aside class="artifact-explorer">
        <div class="explorer-heading"><h3>{{ tr('文件', 'Files') }} <span class="tab-count">{{ files.length }}</span></h3></div>
        <div v-if="editable" class="explorer-actions">
          <button class="text-button" :disabled="busy" @click="newFile"><Icon name="plus" :size="15" />{{ tr('新建 SQL', 'New SQL') }}</button>
          <input ref="sqlInput" type="file" accept=".sql" hidden @change="importSql" />
          <button class="text-button" :disabled="busy" @click="sqlInput?.click()"><Icon name="upload" :size="15" />{{ tr('导入 SQL', 'Import SQL') }}</button>
        </div>
        <label class="file-search"><Icon name="search" :size="15" /><input v-model="query" type="search" :aria-label="tr('搜索文件', 'Search files')" :placeholder="tr('搜索文件名或目录', 'Search files or paths')" /></label>
        <div class="workspace-file-list">
          <div v-for="file in matches.slice(page * pageSize, (page + 1) * pageSize)" :key="file.path" class="workspace-file" :class="{ selected: buffer?.original === file.path }">
            <button class="file-select" :aria-label="file.path" :title="file.path" :aria-current="buffer?.original === file.path ? 'true' : undefined" :disabled="busy" @click="selectFile(file)">
              <Icon name="file" :size="16" /><span><strong>{{ leaf(file.path) }}</strong><small v-if="directory(file.path)">{{ directory(file.path) }}/</small></span>
            </button>
            <button v-if="editable" class="icon-button file-remove" :disabled="busy" :title="tr('删除文件', 'Remove file')" :aria-label="tr('删除 ', 'Remove ') + file.path" @click="removeFile(file)"><Icon name="trash" :size="15" /></button>
          </div>
          <p v-if="!matches.length" class="muted small">{{ query ? tr('没有匹配的文件', 'No matching files') : busy ? tr('正在读取文件…', 'Loading files…') : tr('暂无文件', 'No files yet') }}</p>
        </div>
        <Pagination v-if="matches.length > pageSize" v-model="page" :size="pageSize" :total="matches.length" />
      </aside>
      <div class="artifact-editor">
        <template v-if="buffer">
          <form v-if="buffer.naming" class="script-name-form" @submit.prevent="suggestName">
            <label class="field">{{ tr('变更说明','Change description') }}<input ref="descriptionInput" v-model="buffer.naming.description" maxlength="150" :disabled="busy" :placeholder="tr('例如 add order index','e.g. add order index')" /></label>
            <button class="button compact" :disabled="busy || !buffer.naming.description.trim()">{{ tr('生成文件名','Generate filename') }}</button>
            <details><summary>{{ tr('指定版本或子目录','Specify a version or directory') }}</summary>
              <label class="field">{{ tr('版本号','Version') }}<input v-model="buffer.naming.version" :disabled="busy" placeholder="2.1" /></label>
              <label class="field">{{ tr('版本内子目录','Directory in this release') }}<input v-model="buffer.naming.directory" :disabled="busy" placeholder="db/orders" /></label>
            </details>
          </form>
          <div class="editor-toolbar">
            <label v-if="editable" class="field file-path">{{ tr('文件名或相对路径', 'Filename or relative path') }}
              <input ref="pathInput" v-model="buffer.path" :disabled="busy" spellcheck="false" autocomplete="off" placeholder="db/V2__add_index.sql" @keydown.enter.prevent="save" />
            </label>
            <div v-else class="file-path"><small class="muted">{{ tr('只读', 'Read only') }}</small><strong>{{ buffer.path }}</strong></div>
            <button v-if="editable" class="button primary compact" :disabled="busy || !dirty || !buffer.path.trim()" @click="save">{{ tr('保存到草稿', 'Save to draft') }}</button>
          </div>
          <SqlEditor v-if="buffer.text !== undefined" :key="editorKey" v-model:text="buffer.text" :label="editable ? tr('SQL 编辑器','SQL editor') : buffer.original" :editable="editable" :disabled="busy" @save="save" />
          <p v-else class="no-editor muted">{{ tr('在线编辑支持 512 KiB 以内的 SQL 文件。', 'SQL files up to 512 KiB can be edited online.') }}</p>
          <footer class="file-status"><span>{{ dirty ? tr('有未保存的修改', 'Unsaved changes') : working ? tr('服务器草稿', 'Server draft') : tr('已发布版本', 'Published release') }}</span>
            <small v-if="buffer.text !== undefined">{{ encoding || 'UTF-8' }}</small>
          </footer>
        </template>
        <div v-else class="no-editor muted"><Icon name="folder" :size="27" /><p>{{ busy ? tr('正在读取文件…', 'Loading files…') : editable ? tr('选择文件，或新建、导入 SQL。', 'Select a file, create SQL, or import a script.') : tr('选择文件查看内容', 'Select a file to see its contents') }}</p></div>
      </div>
    </div>
  </section>
</template>
