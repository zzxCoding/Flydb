<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ApiError } from './api'
import type { CommandResult, ConfigSnapshot, Migration, Run } from './types'
import Brand from './components/Brand.vue'
import Icon from './components/Icon.vue'
import ProfileSidebar from './components/ProfileSidebar.vue'
import OnlineCopy from './components/OnlineCopy.vue'
import OnlineCreateEnvironment from './components/OnlineCreateEnvironment.vue'
import OnlineHistory from './components/OnlineHistory.vue'
import MigrationTable from './components/MigrationTable.vue'
import PlanPanel from './components/PlanPanel.vue'
import RunPanel from './components/RunPanel.vue'
import TeamArtifacts from './components/TeamArtifacts.vue'
import TeamMcpPanel from './components/TeamMcpPanel.vue'
import OnlineSettings from './components/OnlineSettings.vue'
import OnlineConfigFile from './components/OnlineConfigFile.vue'
import OnlineMaintenance from './components/OnlineMaintenance.vue'
import CopyAction from './components/CopyAction.vue'
import OnlineAccounts from './components/OnlineAccounts.vue'
import OnlineAccountMenu from './components/OnlineAccountMenu.vue'
import OnlineTokens from './components/OnlineTokens.vue'
import OnlineEnvironmentManager from './components/OnlineEnvironmentManager.vue'

interface EnvironmentName {
  project: string
  environment: string
  displayName?: string
  environmentRevision?: string
  previousIdentifiers?: string[]
}
interface Environment extends EnvironmentName {
  releases: string[]
  role: string
  config: string
  configs?: string[]
  group?: string
  canCopyProject?: boolean
  running?: boolean
}
interface Catalog {
  user: string
  environments: Environment[]
  removedEnvironments?: EnvironmentName[]
  groups?: string[]
  groupRevision?: string
  canEditConfigFiles?: boolean
  canManageUsers?: boolean
  mcpEndpoint: string
  personalToken: boolean
}
interface Settings {
  snapshot: ConfigSnapshot
  editableKeys: string[]
  knownKeys: string[]
  defaults: Record<string,string>
  target: string
  config: string
  encoding: string
  table: string
  outOfOrder: boolean
}
interface Task {
  id: string
  project: string
  environment: string
  release: string
  config: string
  actor: string
  command: string
  status: string
  client?: string
  reference?: string
  target?: string
  settingsRevision?: string
  baselineVersion?: string
  alignedChecksums?: string[]
  removedFailedRecords?: string[]
  undoneVersion?: string
  verification: string
  artifactSha256: string
  startedAt: string
  endedAt?: string
  plan?: CommandResult['plan']
  migrations?: Migration[]
  inspection?: CommandResult
  executed?: string[]
  error?: { code: string; detail: string }
  verificationError?: { error?: { detail: string } }
  progress?: Run['progress']
  script?: string
  transactionResult?: Run['transactionResult']
  recovery?: string
}
type Tab = 'migrations' | 'artifacts' | 'settings' | 'advanced' | 'history' | 'allRuns' | 'mcp' | 'users' | 'tokens'
const { t, locale } = useI18n()
const tr = (zh: string, en: string) => (locale.value === 'en' ? en : zh)
locale.value = localStorage.getItem('flydb.team.language') === 'en' ? 'en' : 'zh-CN'
const dark = ref(localStorage.getItem('flydb.team.theme') === 'dark')
watch(
  dark,
  (value) => {
    document.documentElement.dataset.theme = value ? 'dark' : 'light'
    localStorage.setItem('flydb.team.theme', value ? 'dark' : 'light')
  },
  { immediate: true },
)
function language() {
  locale.value = locale.value === 'en' ? 'zh-CN' : 'en'
  localStorage.setItem('flydb.team.language', locale.value)
}
const sessionKey = 'flydb.team.browser-session'
const session = ref(localStorage.getItem(sessionKey) || ''),
  rememberDevice = ref(false),
  restoring = ref(true),
  entry = ref(''),
  account = ref<Catalog>(),
  busy = ref(false),
  error = ref('')
const keyFile = ref<HTMLInputElement>()
const username = ref(''), password = ref(''), registering = ref(location.hash === '#register'), activating = ref(false)
function signInMode(register: boolean) {
  registering.value = register
  activating.value = false
  password.value = entry.value = error.value = ''
}
async function chooseKeyFile(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  try {
    if (file.size > 8192) throw new Error(tr('请选择只含一行个人凭据的文本文件。', 'Choose a text file containing only your access token.'))
    const value = (await file.text()).trim()
    if (!value || /[\r\n]/.test(value)) throw new Error(tr('凭据文件应只包含一行个人凭据。', 'The file must contain a single access token.'))
    entry.value = value
    error.value = ''
  } catch (e) { error.value = message(e) }
}
const scope = ref(''),
  release = ref(''),
  tab = ref<Tab>('migrations'),
  sidebar = ref(false)
const creating = ref(false)
const environmentManager = ref<Environment | 'removed'>()
const environmentMessage = ref('')
const copying = ref<'project' | 'environment'>(), fromAllRuns = ref(false)
const current = ref<Task>(),
  tasks = ref<Task[]>([]),
  settings = ref<Settings>(),
  settingsError = ref(''),
  settingsMessage = ref(''),
  chosenConfig = ref('')
const sourceAlias = ref('')
const snapshot = ref<Task>(),
  checkedId = ref(''),
  confirmed = ref(false),
  dirty = ref(false),
  editingBusy = ref(false)
const env = computed(() => account.value?.environments.find((item) => matchesScope(item, scope.value)))
const profiles = computed(() => (account.value?.environments || []).map(e => ({
  id: id(e), name: e.displayName || e.environment, group: e.group ?? e.project, environment: e.project + ' · ' + role(e.role),
  configPath: id(e), workingDirectory: '',
})))
const sidebarRuns = computed(() => (account.value?.environments || []).filter(e => e.running)
  .map(e => ({ id: id(e), profileId: id(e), status: 'RUNNING' })))
const missing = computed(() => (snapshot.value?.inspection?.migrations || []).filter(m => ['MISSING','FUTURE'].includes(m.state || '')))
const endpoint = computed(() => new URL(account.value?.mcpEndpoint || '/mcp', location.origin).href)
const tabs = computed(
  () =>
    [
      { key: 'migrations', icon: 'database', label: t('migrations') },
      { key: 'artifacts', icon: 'folder', label: tr('版本文件', 'Release files') },
      { key: 'history', icon: 'history', label: t('history') },
      { key: 'settings', icon: 'settings', label: t('connection') },
      { key: 'advanced', icon: 'more', label: t('advanced') },
    ] as const,
)
const canApply = computed(
  () =>
    !!current.value && (current.value.command === 'plan' || (current.value.command === 'undo-plan' && env.value?.role === 'manage')) &&
    current.value.status === 'SUCCEEDED' &&
    !!current.value.plan?.migrationCount &&
    current.value.actor === account.value?.user &&
    !!env.value && matchesScope(env.value, id(current.value)) && env.value.role !== 'view' &&
    current.value.config === env.value?.config &&
    (!current.value.settingsRevision || current.value.settingsRevision === settings.value?.snapshot?.revision) &&
    current.value.release === release.value,
)
const handoff = computed(() => [
  current.value
    ? tr('请用 Flydb MCP 读取这条任务，分别说明执行和核验结果。','Read this Flydb MCP task and summarize execution and verification.')
    : tr('请用 Flydb MCP 预演此版本，列出目标和待执行 SQL。','Preview this release with Flydb MCP and summarize its target and pending SQL.'),
  endpoint.value, scope.value, tr('版本','Release') + ' · ' + (current.value?.release || release.value),
  tr('连接配置','Connection') + ' · ' + (current.value?.config || env.value?.config),
  current.value?.target || settings.value?.target,
  current.value && [locationLink(current.value.id), current.value.id, current.value.status, current.value.verification].filter(Boolean).join(' · '),
].filter(Boolean).join('\n'))
const run = computed<Run | undefined>(() =>
  current.value
    ? {
        ...current.value,
        profileName: operation(current.value.command) + ' · ' + current.value.release,
        result: {
          plan: current.value.plan,
          migrations: current.value.migrations,
          executed: current.value.executed,
          baselineVersion: current.value.baselineVersion,
          alignedChecksums: current.value.alignedChecksums,
          removedFailedRecords: current.value.removedFailedRecords,
          undoneVersion: current.value.undoneVersion,
          error: current.value.error,
          inspection: current.value.inspection,
        },
      }
    : undefined,
)
let epoch = 0,
  detailEpoch = 0,
  settingsEpoch = 0,
  poll: ReturnType<typeof setInterval>,
  polling = false
function id(e: EnvironmentName) {
  return e.project + '/' + e.environment
}
function matchesScope(e: EnvironmentName, key: string | null) {
  return id(e) === key || e.previousIdentifiers?.some(alias => e.project + '/' + alias === key)
}
function locationLink(id: string) {
  return location.origin + location.pathname + '#task=' + id
}
function role(r: string) {
  return r === 'manage'
    ? tr('管理员', 'Manage')
    : r === 'execute'
      ? tr('可执行', 'Execute')
      : tr('只读', 'View only')
}
function operation(c: string) {
  return c === 'plan' ? tr('预演', 'Preview') : t(c)
}
function date(value?: string) {
  return value ? new Date(value).toLocaleString(locale.value, { hour12: false }) : '—'
}
function message(e: unknown) {
  return e instanceof Error ? e.message : String(e)
}
async function request(path: string, init: RequestInit) {
  const headers = new Headers(init.headers)
  const proof = session.value
  if (proof) headers.set('X-Flydb-Session', proof)
  const response = await fetch(path, { ...init, headers, credentials: 'same-origin' })
  if (proof !== session.value) throw new ApiError('SESSION_CHANGED', tr('登录账号已更改','The signed-in account has changed'), 401)
  if (proof && proof === session.value && response.status === 401) {
    clearAccount()
    error.value = tr('登录已失效，请重新登录。', 'Your session has expired. Sign in again.')
  }
  return response
}
async function api<T>(action: string, args: object = {}): Promise<T> {
  const response = await request('/team/' + action, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(args),
  })
  const data = await response.json()
  if (!response.ok) throw new ApiError(data.code || 'REQUEST_FAILED', data.detail || String(response.status), response.status)
  return data
}
function permitted() {
  if (editingBusy.value) return false
  return !dirty.value || window.confirm(tr('放弃尚未保存的修改？', 'Discard unsaved changes?'))
}
function setHash(value: string) {
  history.replaceState(null, '', location.pathname + location.search + (value ? '#' + value : ''))
}
function clearAccount() {
  if (localStorage.getItem(sessionKey) === session.value) localStorage.removeItem(sessionKey)
  session.value = ''
  entry.value = ''
  signInMode(false)
  creating.value = false
  environmentManager.value = undefined
  environmentMessage.value = ''
  copying.value = undefined
  fromAllRuns.value = false
  sourceAlias.value = ''
  account.value = undefined
  scope.value = ''
  dirty.value = false
  sidebar.value = false
  settings.value = snapshot.value = current.value = undefined
  error.value = ''
}
async function switchAccount() {
  if (busy.value || !permitted()) return
  busy.value = true
  try {
    await api('logout')
    clearAccount()
  } catch (e) { error.value = message(e) }
  finally { busy.value = false }
}
function accountChanged(event: StorageEvent) {
  if (event.key !== sessionKey || event.newValue === session.value) return
  // 其他标签页切换身份后，旧标签页需重新进入，避免将旧页面上的操作提交给新账号。
  clearAccount()
  error.value = tr('此浏览器的登录状态已更改。', 'The sign-in on this browser has changed.')
}
function nav(next: Tab) {
  if (dirty.value && next === tab.value && !current.value) { sidebar.value = false; return }
  if (!permitted()) return
  dirty.value = false
  current.value = undefined
  detailEpoch++
  confirmed.value = false
  fromAllRuns.value = false
  sourceAlias.value = ''
  tab.value = next
  if (next === 'settings' || next === 'advanced') void getSettings()
  sidebar.value = false
  error.value = ''
  environmentMessage.value = ''
  setHash(next === 'migrations' ? '' : next)
}
function choose(e: Environment) {
  if (busy.value || !permitted()) return
  dirty.value = false
  scope.value = id(e)
  sidebar.value = false
  nav(['allRuns','mcp','users','tokens'].includes(tab.value) ? 'migrations' : tab.value)
}
function changeRelease(value: string, keepTask = false) {
  release.value = value
  if (!keepTask) {
    current.value = undefined
    detailEpoch++
  }
  confirmed.value = false
  snapshot.value = undefined
  checkedId.value = ''
  void updateSnapshot(tasks.value)
}
function settingsMode(file: boolean) {
  if (file === !!sourceAlias.value || busy.value || !permitted()) return
  dirty.value = false
  settingsMessage.value = ''
  sourceAlias.value = file ? env.value?.config || '' : ''
  if (!file) void getSettings()
}
async function sourceSaved() {
  snapshot.value = undefined
  checkedId.value = ''
  await getSettings()
}
async function getSettings() {
  if (!sourceAlias.value) dirty.value = false
  settingsMessage.value = ''
  const selected = env.value,
    n = ++settingsEpoch
  settings.value = undefined
  settingsError.value = ''
  if (!selected) return
  try {
    const data = await api<Settings>('settings', {
      project: selected.project,
      environment: selected.environment,
    })
    if (n === settingsEpoch) {
      selected.config = data.config
      chosenConfig.value = data.config
      settings.value = data
      if (snapshot.value && (snapshot.value.config !== data.config || (snapshot.value.settingsRevision && snapshot.value.settingsRevision !== data.snapshot?.revision))) { snapshot.value = undefined; checkedId.value = '' }
    }
  } catch (e) {
    if (n === settingsEpoch) settingsError.value = message(e)
  }
}
async function saveSettings(values: Record<string, string | null>) {
  const selected = env.value
  if (!selected || !settings.value || busy.value) return
  busy.value = true
  editingBusy.value = true
  error.value = ''
  settingsMessage.value = ''
  try {
    settings.value = await api<Settings>('saveSettings', {
      project: selected.project, environment: selected.environment, expectedConfig: settings.value.config,
      revision: settings.value.snapshot.revision, values,
    })
    settingsMessage.value = t('saved')
    dirty.value = false
    checkedId.value = ''
    snapshot.value = undefined
  } catch (e) { error.value = message(e) }
  finally { busy.value = false; editingBusy.value = false }
}
watch(
  scope,
  () => {
    sourceAlias.value = ''
    epoch++
    if (!current.value || !env.value || !matchesScope(env.value, id(current.value))) {
      detailEpoch++
      current.value = undefined
    }
    tasks.value = []
    confirmed.value = false
    dirty.value = false
    if (account.value && scope.value) localStorage.setItem('flydb.team.scope.' + account.value.user, scope.value)
    release.value = env.value?.releases[0] || ''
    chosenConfig.value = env.value?.config || ''
    snapshot.value = undefined
    checkedId.value = ''
    void getSettings()
    void refresh()
  },
  { flush: 'sync' },
)
async function login(manual = true) {
  busy.value = true
  error.value = ''
  try {
    if (manual) {
      const headers = new Headers({ 'Content-Type': 'application/json' })
      if (registering.value && activating.value) headers.set('Authorization', 'Bearer ' + entry.value.trim())
      const response = await fetch(registering.value ? '/team/register' : '/team/login', {
        method: 'POST', credentials: 'same-origin',
        headers, body: JSON.stringify({ username: username.value.trim(), password: password.value, remember: rememberDevice.value }),
      })
      const data = await response.json()
      if (data.code === 'ACTIVATION_REQUIRED') activating.value = true
      if (!response.ok) throw new Error(data.detail || String(response.status))
      session.value = data.session
      localStorage.setItem(sessionKey, data.session)
      signInMode(false)
    }
    account.value = await api<Catalog>('catalog')
    entry.value = ''
    const remembered = localStorage.getItem('flydb.team.scope.' + account.value.user)
    const initial = account.value.environments.find(e => matchesScope(e, remembered)) || account.value.environments[0]
    scope.value = initial ? id(initial) : ''
    if (!location.hash && env.value?.role === 'manage') nav('artifacts')
    else await route()
  } catch (e) {
    if (manual || account.value) error.value = message(e)
  } finally {
    restoring.value = false
    busy.value = false
  }
}
async function route() {
  if (!account.value) return
  const hash = location.hash.slice(1)
  if (dirty.value || editingBusy.value) {
    if (!permitted()) {
      setHash(current.value ? 'task=' + current.value.id : tab.value)
      return
    }
    dirty.value = false
  }
  if (hash.startsWith('task=')) {
    if (current.value?.id === hash.slice(5)) return
    await openTask(hash.slice(5))
    return
  }
  if (hash === 'users' && account.value.canManageUsers) nav('users')
  else if (hash === 'tokens' && account.value.personalToken) nav('tokens')
  else if (['artifacts', 'settings', 'advanced', 'history', 'allRuns', 'mcp'].includes(hash)) nav(hash as Tab)
  else nav('migrations')
}
async function openTask(taskId: string, showInspection = false) {
  const n = ++detailEpoch
  try {
    const task = await api<Task>('task', { taskId })
    if (n !== detailEpoch) return
    const destination = account.value?.environments.find(item => id(item) === id(task))
    if (destination) scope.value = id(destination)
    const available = destination?.releases.includes(task.release)
    if (available && release.value !== task.release) changeRelease(task.release)
    current.value = task
    confirmed.value = false
    fromAllRuns.value = fromAllRuns.value || tab.value === 'allRuns' || !destination
    tab.value = available && showInspection && task.command === 'inspect' ? 'migrations' : 'history'
    if (available && task.inspection && task.config === env.value?.config && (!task.settingsRevision || task.settingsRevision === settings.value?.snapshot?.revision)) {
      snapshot.value = task
      checkedId.value = task.id
    }
    setHash('task=' + task.id)
  } catch (e) {
    if (n === detailEpoch) error.value = message(e)
  }
}
async function updateSnapshot(list: Task[]) {
  const last = list.find(
    (item) =>
      item.release === release.value &&
      item.config === env.value?.config &&
      item.status === 'SUCCEEDED' &&
      (!item.settingsRevision ? !Object.keys(settings.value?.snapshot?.values ?? {}).length : item.settingsRevision === settings.value?.snapshot?.revision) &&
      ['inspect', 'migrate', 'undo', 'repair', 'clean', 'baseline'].includes(item.command),
  )
  if (!last || checkedId.value === last.id) return
  const n = epoch
  checkedId.value = last.id
  try {
    const data = await api<Task>('task', { taskId: last.id })
    if (n === epoch && checkedId.value === last.id && data.inspection) snapshot.value = data
  } catch (e) {
    if (n === epoch && checkedId.value === last.id) {
      checkedId.value = ''
      error.value = message(e)
    }
  }
}
async function refresh() {
  const selected = env.value,
    n = epoch
  if (!selected) return
  try {
    const data = await api<{ tasks: Task[] }>('tasks', {
      project: selected.project,
      environment: selected.environment,
    })
    if (n !== epoch) return
    tasks.value = data.tasks
    const task = current.value
    if (task?.status === 'RUNNING') {
      const full = await api<Task>('task', { taskId: task.id })
      if (n === epoch && current.value?.id === task.id) current.value = full
    }
    if (n === epoch) await updateSnapshot(data.tasks)
  } catch (e) {
    if (n === epoch) error.value = message(e)
  }
}
async function act(action: 'preview' | 'apply' | 'undoApply' | 'undoPreview' | 'validate' | 'inspect' | 'configure') {
  const selected = env.value,
    n = epoch
  if (!selected || busy.value) return
  busy.value = true
  error.value = ''
  try {
    const target = { project: selected.project, environment: selected.environment }
    if (action === 'configure') {
      if (!permitted()) return
      const data = await api<{ config: string }>('configure', {
        ...target,
        config: chosenConfig.value,
        expectedConfig: selected.config,
      })
      sourceAlias.value = ''
      selected.config = data.config
      checkedId.value = ''
      snapshot.value = undefined
      await getSettings()
    } else {
      const result = await api<Task>(
        action,
        action === 'apply' || action === 'undoApply'
          ? { reference: current.value?.reference, confirmed: confirmed.value }
          : { ...target, release: release.value },
      )
      if (n === epoch) await openTask(result.id, action === 'inspect')
    }
    if (n === epoch) await refresh()
  } catch (e) {
    if (n === epoch) error.value = message(e)
  } finally {
    busy.value = false
  }
}
let catalogEpoch = 0
function removed(name: string) {
  const selected = env.value
  if (!selected) return
  catalogEpoch++
  selected.releases = selected.releases.filter(version => version !== name)
  if (release.value === name) changeRelease(selected.releases[0] || '')
}
async function published(name: string) {
  const selected = env.value
  if (!selected) return
  if (!selected.releases.includes(name)) selected.releases.push(name)
  changeRelease(name)
  try {
    await refreshVersions()
  } catch (e) {
    error.value = message(e)
  }
}
// 同步同事发布或移除的版本，保留正在编辑的内容和正在查看的历史任务。
async function refreshVersions() {
  const signedIn = account.value
  if (!signedIn) return
  const request = ++catalogEpoch
  const catalog = await api<Catalog>('catalog')
  if (account.value !== signedIn || request !== catalogEpoch) return
  mergeCatalog(catalog)
}
function mergeCatalog(fresh: Catalog) {
  const local = account.value
  if (!local || fresh.user !== local.user) return
  const selected = fresh.environments.find(e => matchesScope(e, scope.value))
  const changed = env.value && env.value.config !== selected?.config
  local.canEditConfigFiles = fresh.canEditConfigFiles
  local.canManageUsers = fresh.canManageUsers
  local.personalToken = fresh.personalToken
  local.groups = fresh.groups
  local.groupRevision = fresh.groupRevision
  local.environments = fresh.environments
  local.removedEnvironments = fresh.removedEnvironments
  // 继续使用管理员刚改过标识的环境，不跳到侧栏里的另一个数据库。
  if (selected && scope.value !== id(selected) && !dirty.value && !editingBusy.value) scope.value = id(selected)
  if (!env.value && !current.value && !dirty.value && !editingBusy.value) {
    scope.value = local.environments.length ? id(local.environments[0]!) : ''
  }
  if (env.value && !env.value.releases.includes(release.value) && !dirty.value && !editingBusy.value) {
    const next = env.value.releases[0] || ''
    if (release.value !== next) changeRelease(next, !!current.value)
  }
  if (changed && !dirty.value && !editingBusy.value) void getSettings()
}
async function organizeGroups(body: Record<string, string>) {
  const revision = account.value?.groupRevision
  try { mergeCatalog(await api<Catalog>('organize', { ...body, revision })) }
  catch (e) { await refreshVersions(); throw e }
}
function chooseScope(key: string) {
  const item = account.value?.environments.find(e => id(e) === key)
  if (item) choose(item)
}
function startCreate() {
  if (!permitted()) return
  sidebar.value = false
  creating.value = true
}
function manageEnvironment(selected: Environment | 'removed') {
  if (!permitted()) return
  sidebar.value = false
  environmentMessage.value = ''
  environmentManager.value = selected
}
async function environmentChanged(action: string) {
  environmentManager.value = undefined
  if (action === 'removeEnvironment') {
    dirty.value = false
    nav('migrations')
  }
  try {
    await refreshVersions()
    environmentMessage.value = action === 'removeEnvironment'
      ? tr('环境已删除，可从左栏「已删除环境」恢复。','Environment deleted. You can restore it from the sidebar.')
      : action === 'restoreEnvironment' ? tr('环境已恢复。','Environment restored.') : tr('环境信息已保存。','Environment saved.')
  } catch (failure) { error.value = message(failure) }
}
async function openCreated(destination: {project: string; environment: string}) {
  copying.value = undefined
  creating.value = false
  dirty.value = false
  try {
    await refreshVersions()
    scope.value = destination.project + '/' + destination.environment
    nav('settings')
  } catch (e) { error.value = message(e) }
}
function startCopy(kind: 'project' | 'environment') {
  if (permitted()) copying.value = kind
}
let ticks = 0
function leaving(event: BeforeUnloadEvent) {
  if (dirty.value || editingBusy.value) {
    event.preventDefault()
    event.returnValue = ''
  }
}
onMounted(() => {
  void login(false)
  window.addEventListener('storage', accountChanged)
  window.addEventListener('hashchange', route)
  window.addEventListener('beforeunload', leaving)
  poll = setInterval(async () => {
    if (!polling) {
      polling = true
      try {
        await refresh()
        if (++ticks % 3 === 0) await refreshVersions()
      } catch (e) {
        error.value = message(e)
      } finally {
        polling = false
      }
    }
  }, 3000)
})
onBeforeUnmount(() => {
  window.removeEventListener('storage', accountChanged)
  clearInterval(poll)
  window.removeEventListener('hashchange', route)
  window.removeEventListener('beforeunload', leaving)
})
</script>
<template>
  <main v-if="!account" class="login-page">
    <div class="login-brand"><Brand /></div>
    <p v-if="restoring" class="muted" role="status">{{ tr('正在恢复登录…', 'Restoring your session…') }}</p>
    <form v-else class="login-card" @submit.prevent="login()">
      <span class="login-symbol"><Icon name="database" :size="28" /></span>
      <h1>{{ registering ? tr('注册账号', 'Create an account') : tr('登录在线服务版', 'Sign in to Flydb Online') }}</h1>
      <p v-if="registering" class="muted">{{ tr('注册后即可登录。需要使用某个环境时，请管理员在「账号管理」中分配权限。','After registration you can sign in. Ask your administrator to grant access to the environments you need.') }}</p>
      <label class="field">{{ tr('账号', 'Username') }}<input v-model="username" name="username" autocomplete="username" maxlength="64" required @input="activating = false; entry = ''" />
        <small v-if="registering">{{ tr('用字母或数字开头，可含点、短横线和下划线。', 'Start with a letter or digit. Dots, hyphens and underscores are allowed.') }}</small>
      </label>
      <label class="field">{{ tr('密码', 'Password') }}<input v-model="password" name="password" type="password" :autocomplete="registering ? 'new-password' : 'current-password'" :minlength="registering ? 12 : undefined" maxlength="256" required />
        <small v-if="registering">{{ tr('至少 12 个字符，可使用便于记忆的长句。', 'Use at least 12 characters. A memorable passphrase works well.') }}</small>
      </label>
      <template v-if="activating">
        <label class="field">{{ tr('原个人访问凭据', 'Existing personal access token') }}<input v-model="entry" type="password" autocomplete="off" required /></label>
        <input type="file" hidden ref="keyFile" accept="text/plain,.txt,.key" @change="chooseKeyFile" />
        <button type="button" class="text-button" :disabled="busy" @click="keyFile?.click()">{{ tr('选择凭据文件', 'Choose token file') }}</button>
      </template>
      <label class="inline-field small login-remember">
        <input v-model="rememberDevice" type="checkbox" />{{ tr('在这台设备上保持登录 7 天', 'Keep me signed in on this device for 7 days') }}
      </label>
      <p v-if="error" class="notice error" role="alert">{{ error }}</p>
      <div class="actions"><button class="button primary" :disabled="busy || !username.trim() || !password || (activating && !entry.trim())">{{ registering ? tr('注册并登录', 'Register and sign in') : tr('登录', 'Sign in') }}</button>
        <button class="text-button" type="button" :disabled="busy" @click="signInMode(!registering)">{{ registering ? tr('已有账号，去登录', 'Back to sign in') : tr('首次使用？注册账号', 'New here? Create an account') }}</button></div>
    </form>
  </main>
  <div v-else class="workbench-shell">
    <OnlineCreateEnvironment v-if="creating" :selected="env" :environments="account.environments" :removed="account.removedEnvironments"
      :api="api" @created="openCreated" @close="creating = false" />
    <OnlineEnvironmentManager v-if="environmentManager" :selected="environmentManager === 'removed' ? undefined : environmentManager"
      :removed="account.removedEnvironments || []" :api="api" @close="environmentManager = undefined" @changed="environmentChanged"
      @connection="environmentManager = undefined; nav('settings')" />
    <aside class="sidebar" :class="{ visible: sidebar }">
      <header class="sidebar-brand">
        <Brand /><button class="icon-button mobile-only" :aria-label="t('close')" @click="sidebar = false">
          <Icon name="close" />
        </button>
      </header>
      <div class="workspace-label">
        <span class="activity-dot" />{{ tr('在线服务版', 'Online Service') }}
      </div>
      <div class="sidebar-section-heading">
        <h2>{{ tr('项目与环境', 'Projects and environments') }}</h2>
        <button v-if="account.canEditConfigFiles" type="button" class="text-button accent" :disabled="busy || editingBusy" @click="startCreate">
          <Icon name="plus" :size="15" />{{ tr('新建环境','New environment') }}
        </button>
        <span v-else class="tab-count">{{ account.environments.length }}</span>
      </div>
      <ProfileSidebar online :profiles="profiles" :groups="account.groups || []" :runs="sidebarRuns"
        :selected="['mcp', 'allRuns', 'users', 'tokens'].includes(tab) || !env ? '' : id(env)" :state-directory="'online/' + account.user"
        :search-label="tr('搜索项目、环境或分组','Search projects, environments or groups')" :navigation-locked="busy || editingBusy"
        :organize-groups="organizeGroups" @choose="chooseScope" />
      <button v-if="account.removedEnvironments?.length" class="all-runs-button" type="button" @click="manageEnvironment('removed')">
        <Icon name="history" :size="17" />{{ tr('已删除环境', 'Deleted environments') }}
      </button>
      <button class="all-runs-button" :class="{ accent: tab === 'allRuns' }" @click="nav('allRuns')">
        <Icon name="history" :size="17" />{{ t('allRuns') }}
      </button>
      <button class="all-runs-button" :class="{ accent: tab === 'mcp' }" @click="nav('mcp')">
        <Icon name="plug" :size="17" />{{ tr('Agent / MCP / CLI 接入', 'Agent / MCP / CLI setup') }}
      </button>
      <footer class="sidebar-footer online-account-footer">
        <button class="account-language" :aria-label="t('language')" :title="t('language')" @click="language">{{ locale === 'en' ? '中文' : 'EN' }}</button>
        <OnlineAccountMenu :user="account.user" :personal-token="account.personalToken" :can-manage-users="account.canManageUsers"
          :can-sign-out="!!session" :busy="busy" :section="tab" @navigate="nav" @sign-out="switchAccount" />
        <button class="icon-button" :aria-label="t('theme')" :title="t('theme')" @click="dark = !dark"><Icon :name="dark ? 'sun' : 'moon'" /></button>
      </footer>
    </aside>
    <button
      v-if="sidebar"
      class="sidebar-backdrop"
      :aria-label="t('close')"
      @click="sidebar = false"
    ></button>
    <main class="main-workspace" :inert="sidebar || undefined">
      <header class="topbar">
        <div class="breadcrumbs">
          <button class="icon-button mobile-only" :aria-label="t('menu')" @click="sidebar = true">
            <Icon name="menu" /></button
          ><Icon name="folder" :size="16" />{{ tr('在线服务版', 'Online Service') }}<span>/</span
          ><strong>{{ tab === 'tokens' ? tr('我的访问凭据','My access tokens') : tab === 'users' ? tr('账号管理','Account management') : tab === 'mcp' ? 'MCP' : tab === 'allRuns' ? t('allRuns') : scope }}</strong>
        </div>
        <button v-if="tab !== 'mcp'" class="button compact" @click="nav('mcp')">
          <Icon name="plug" :size="16" />MCP {{ tr('接入', 'setup') }}
        </button>
      </header>
      <div class="workspace-content team-content">
        <div v-if="error" role="alert" class="notice error">
          {{ error
          }}<button class="icon-button" :aria-label="t('close')" @click="error = ''">
            <Icon name="close" />
          </button>
        </div>
        <p v-if="environmentMessage" role="status" class="notice">{{ environmentMessage }}</p>
        <OnlineHistory v-if="tab === 'allRuns' || fromAllRuns" v-show="tab === 'allRuns'" :api="api" @open="openTask" />
        <OnlineAccounts v-if="tab === 'users' && account.canManageUsers" :api="api" />
        <OnlineTokens v-else-if="tab === 'tokens'" :api="api" @changed="refreshVersions" />
        <TeamMcpPanel
          v-else-if="tab === 'mcp'"
          :endpoint="endpoint" :scope="scope" :release="release"
          :user="account.user"
          :personal-token="account.personalToken"
          :request="request"
          @tokens="nav('tokens')"
        />
        <template v-else-if="(env || (current && run)) && tab !== 'allRuns'"
          ><header v-if="env && (!current || matchesScope(env, id(current)))" class="profile-heading">
            <div>
              <div class="profile-eyebrow">
                <span class="eyebrow">{{ env.project }}</span
                ><span class="role-pill">{{ role(env.role) }}</span>
              </div>
              <h1>{{ env.displayName || env.environment }}</h1>
              <p class="profile-target">
                <Icon name="database" :size="16" /><code>{{
                  settings?.target ||
                  current?.target ||
                  (settingsError
                    ? tr(
                        '环境配置读取失败，可在「连接与配置」查看详情',
                        'See connection settings for details',
                      )
                    : tr('正在读取环境配置…', 'Loading environment settings…'))
                }}</code>
              </p>
            </div>
            <div class="actions scope-actions">
              <button v-if="env.role === 'manage'" class="button compact" :disabled="busy || editingBusy" @click="manageEnvironment(env)">
                <Icon name="settings" :size="15" />{{ tr('管理环境', 'Manage environment') }}
              </button>
              <button v-if="env.canCopyProject" class="button compact" :disabled="busy || editingBusy" @click="startCopy('project')"><Icon name="copy" :size="15" />{{ tr('复制项目','Copy project') }}</button>
              <button v-if="env.role === 'manage'" class="button compact" :disabled="busy || editingBusy" @click="startCopy('environment')">{{ tr('复制环境','Copy environment') }}</button>
              <CopyAction :text="handoff" :label="t('copyForAgent')" />
            </div>
            <OnlineCopy v-if="copying" :kind="copying" :source="env" :environments="account.environments" :target="settings?.target" :api="api" @close="copying = undefined" @created="openCreated" />
          </header>
          <nav v-if="env && (!current || matchesScope(env, id(current)))" class="content-tabs" :aria-label="tr('环境工作区', 'Environment workspace')">
            <button
              v-for="item in tabs"
              :key="item.key"
              :aria-current="tab === item.key ? 'page' : undefined"
              @click="nav(item.key)"
            >
              <Icon :name="item.icon" :size="16" />{{ item.label
              }}<span v-if="item.key === 'history'" class="tab-count">{{ tasks.length }}</span>
            </button>
          </nav>
          <TeamArtifacts
            v-if="env && tab === 'artifacts'"
            :key="scope"
            :project="env.project"
            :environment="env.environment"
            :release="release"
            :releases="env.releases"
            :manage="env.role === 'manage'"
            :encoding="settings?.encoding"
            :api="api"
            :request="request"
            @select="changeRelease"
            @published="published"
            @removed="removed"
            @dirty="dirty = $event"
            @busy="editingBusy = $event"
          />
          <section v-else-if="env && tab === 'settings'">
            <h2>{{ t('connection') }}</h2>
            <p v-if="settingsError" class="notice error">
              {{ settingsError }}<button class="text-button" @click="getSettings">{{ t('retry') }}</button>
            </p>

            <p v-if="env.role !== 'manage'" class="muted">{{ tr('当前配置', 'Active configuration') }} · {{ env.config }} · {{ role(env.role) }}</p>
            <form v-if="env.role === 'manage'" class="publish-form" @submit.prevent="act('configure')">
              <label class="field"
                >{{ tr('服务器连接配置', 'Server connection profile')
                }}<select v-model="chosenConfig">
                  <option v-for="c in env.configs" :key="c">{{ c }}</option>
                </select></label
              ><button class="button" :disabled="busy || env.config === chosenConfig">{{ tr('切换配置', 'Switch profile') }}</button>
            </form>
            <div v-if="env.role === 'manage'" class="editor-controls">
              <div class="segmented editor-modes" role="group" :aria-label="t('editingMode')">
                <button type="button" :aria-pressed="!sourceAlias" :disabled="busy || editingBusy" @click="settingsMode(false)"><Icon name="settings" />{{ tr('环境配置表单','Environment form') }}</button>
                <button type="button" :aria-pressed="!!sourceAlias" :disabled="!account.canEditConfigFiles || busy || editingBusy" @click="settingsMode(true)"><Icon name="file" />{{ tr('编辑原始 .conf','Edit original .conf') }}</button>
              </div>
              <span class="muted">{{ account.canEditConfigFiles
                ? tr('打开原文件会显示文件中保存的凭据。','Opening the original file displays any credentials stored in it.')
                : tr('原文件由具有文件编辑权限的执行机维护人员管理。','Server maintainers with file editing access manage the original file.') }}</span>
            </div>
            <p v-if="sourceAlias && sourceAlias !== env.config" class="notice warning">{{ tr('当前连接配置已切换，请返回表单后打开当前原文件。','The active profile changed. Return to the form to open the current file.') }}</p>
            <OnlineConfigFile v-if="sourceAlias && account.canEditConfigFiles && env.role === 'manage'" :key="scope + '/' + sourceAlias"
              :project="env.project" :environment="env.environment" :alias="sourceAlias" :api="api"
              :known-keys="settings?.knownKeys || []" :defaults="settings?.defaults" :snapshot="settings?.snapshot"
              @dirty="dirty = $event" @busy="editingBusy = $event" @saved="sourceSaved" />
            <p v-if="!sourceAlias && settingsMessage && !dirty" role="status" class="notice">{{ settingsMessage }}</p>
            <OnlineSettings v-if="!sourceAlias && settings?.snapshot" :key="scope + '/' + settings.config"
              :snapshot="settings.snapshot" :defaults="settings.defaults" :known-keys="settings.knownKeys"
              :editable-keys="settings.editableKeys" :manage="env.role === 'manage'" :busy="busy"
              @save="saveSettings" @dirty="dirty = $event" @reload="getSettings" />
          </section>
          <section v-else-if="env && tab === 'advanced' && settingsError">
            <p role="alert" class="notice error">{{ settingsError }} <button class="text-button" @click="getSettings">{{ t('retry') }}</button></p>
          </section>
          <OnlineMaintenance v-else-if="env && tab === 'advanced'" :key="scope" :project="env.project" :environment="env.environment"
            :release="release" :releases="env.releases" :config="env.config" :revision="settings?.snapshot?.revision"
            :baseline="settings?.snapshot?.effective['flydb.baseline-version'] || '1'" :manage="env.role === 'manage'"
            :busy="busy || !settings" :api="api" @select="changeRelease" @run="act" @task="openTask" @busy="editingBusy = $event" />
          <section v-else-if="env && tab === 'migrations'">
            <div class="release-source">
              <div class="release-source-row">
                <label class="inline-field"
                  ><Icon name="folder" />{{ tr('发布版本', 'Release')
                  }}<select
                    :value="release"
                    :disabled="busy || !env.releases.length"
                    @change="changeRelease(($event.target as HTMLSelectElement).value)"
                  >
                    <option v-for="r in env.releases" :key="r">{{ r }}</option>
                  </select></label
                ><button class="text-button" @click="nav('artifacts')">
                  {{ tr('查看版本文件', 'View release files') }}<Icon name="arrow" :size="15" />
                </button>
              </div>
            </div>
            <div class="migration-toolbar">
              <div>
                <h2>{{ t('scriptStatus') }}</h2>
                <small class="muted">{{
                  snapshot
                    ? t('lastChecked') + ' ' + date(snapshot.endedAt)
                    : tr('按当前发布版本检查数据库历史', 'Compare this release with the database history')
                }}</small>
              </div>
              <div class="actions">
                <button
                  class="button"
                  :disabled="busy || !release || current?.status === 'RUNNING'"
                  @click="act('inspect')"
                >
                  <Icon name="refresh" />{{ t('refresh') }}</button
                ><button class="button primary" :disabled="busy || !release" @click="act('preview')">
                  <Icon name="play" />{{ tr('预演发布', 'Preview release') }}
                </button>
              </div>
            </div>
            <p v-if="current?.error" class="notice error">
              {{ current.error.code }} · {{ current.error.detail }}
            </p>
            <div v-if="missing.length" class="notice warning" role="status"><Icon name="alert" /><div>
              <strong>{{ tr('当前发布版本缺少数据库已执行的脚本','This release is missing scripts already applied to the database') }} · {{ missing.length }}</strong>
              <p>{{ missing[0]?.script }} · {{ tr('请切换到包含原始脚本的版本，再刷新状态。','Select the release containing the original script and refresh its status.') }}</p>
            </div><button class="text-button" @click="nav('artifacts')">{{ tr('查看版本文件','View release files') }}</button></div>
            <MigrationTable :key="scope + '/' + release" :inspection="snapshot?.inspection"
              ><div class="migration-empty">
                <Icon name="database" :size="32" />
                <h3>
                  {{
                    snapshot
                      ? t('noMigrations')
                      : tr('尚无本版本的状态记录', 'No status check for this release yet')
                  }}
                </h3>
                <p>
                  {{
                    release
                      ? tr(
                          '刷新状态，核对脚本和数据库中的版本。',
                          'Refresh status to compare scripts with database history.',
                        )
                      : tr(
                          '先到「版本文件」准备此环境的第一个版本。',
                          'Open Release files to prepare the first release.',
                        )
                  }}
                </p>
              </div></MigrationTable
            >
          </section>
          <section v-else-if="current && run" class="task-detail">
            <div class="section-heading">
              <button class="text-button" @click="nav(fromAllRuns ? 'allRuns' : 'history')">‹ {{ t(fromAllRuns ? 'allRuns' : 'history') }}</button
              ><CopyAction :text="locationLink(current.id)" :label="tr('复制任务链接', 'Copy task link')" />
            </div>
            <div class="task-byline">
              <span v-if="!env || !matchesScope(env, id(current))"><code>{{ id(current) }}</code></span>
              <span
                >{{ tr('发起人', 'Requested by') }} <strong>{{ current.actor }}</strong></span
              ><span v-if="current.client">{{ current.client }}</span
              ><time>{{ date(current.startedAt) }}</time>
            </div>
            <PlanPanel
              v-if="['plan', 'undo-plan'].includes(current.command) && current.plan && current.status === 'SUCCEEDED'"
              :run="run"
              :busy="busy"
              @close="nav(fromAllRuns ? 'allRuns' : 'history')"
              ><template #actions
                ><template v-if="canApply"
                  ><label class="inline-field"
                    ><input v-model="confirmed" type="checkbox" />{{
                      tr('已核对目标、版本和 SQL', 'I reviewed the target, release and SQL')
                    }}</label
                  ><button class="button primary" :disabled="!confirmed || busy" @click="act(current.command === 'undo-plan' ? 'undoApply' : 'apply')">
                    {{ current.command === 'undo-plan' ? t('confirmUndo') : tr('确认并执行', 'Confirm and execute') }}
                  </button></template
                ></template
              ></PlanPanel
            >
            <RunPanel v-else :run="run" @close="nav(fromAllRuns ? 'allRuns' : 'history')" />
            <p v-if="current.verificationError" class="notice error">
              {{ current.verificationError.error?.detail }}
            </p>
            <details class="plan-digest">
              <summary>{{ tr('制品摘要和任务编号', 'Artifact digest and task ID') }}</summary>
              <code>SHA-256 {{ current.artifactSha256 }}</code>
              <p>
                <code>{{ current.id }}</code>
              </p>
            </details>
          </section>
          <OnlineHistory v-if="env && tab === 'history' && !fromAllRuns" v-show="!current" :key="scope" :project="env.project" :environment="env.environment" :api="api" @open="openTask" />
        </template>
        <p v-else-if="!env && tab !== 'allRuns'" class="muted">
          {{ account.canEditConfigFiles ? tr('还没有可用环境。新建第一个环境，填写服务器要连接的数据库。', 'Create your first environment to register a database connection.') : tr('当前账号尚未分配环境。', 'No environments assigned to this account.') }}
          <button v-if="account.canEditConfigFiles" type="button" class="button" @click="startCreate">{{ tr('新建第一个环境','Create first environment') }}</button>
        </p>
      </div>
    </main>
  </div>
</template>
