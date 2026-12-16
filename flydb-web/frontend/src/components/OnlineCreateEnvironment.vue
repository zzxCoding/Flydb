<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { NModal } from 'naive-ui'
import { useI18n } from 'vue-i18n'
import ConfigCatalog from './ConfigCatalog.vue'
import type { ConfigSnapshot } from '../types'
import { changes } from '../config-draft'
import { ApiError } from '../api'
import JdbcEditor from './JdbcEditor.vue'

interface Scope { project: string; environment: string; role: string; config: string; configs?: string[] }
interface Template { snapshot: ConfigSnapshot; editableKeys: string[]; knownKeys: string[]; defaults: Record<string,string>; target: string }
const props = defineProps<{
  environments: Scope[]
  removed?: { project: string }[]
  selected?: Scope
  api: <T>(action: string, data: object) => Promise<T>
}>()
const emit = defineEmits<{ close: []; created: [scope: { project: string; environment: string }] }>()
const { t, locale } = useI18n()
const tr = (zh: string, en: string) => locale.value === 'en' ? en : zh
const managed = computed(() => props.environments.filter(item => item.role === 'manage'))
const projects = computed(() => [...new Set(managed.value.map(item => item.project))])
const project = ref(projects.value.includes(props.selected?.project || '') ? props.selected!.project : projects.value[0] || '')
const newProject = ref(''), environment = ref(''), accessFrom = ref('')
const conflict = computed(() => {
  const name = newProject.value.trim().toLowerCase()
  if (project.value || !name) return
  const matches = (item: { project: string }) => item.project.toLowerCase() === name
  const existing = managed.value.find(matches)
  if (existing) return { project: existing.project }
  if (props.removed?.some(matches)) return { removed: true }
  if (props.environments.some(matches)) return { inaccessible: true }
})
const sources = computed(() => managed.value.filter(item => item.project === project.value))
watch(sources, list => {
  if (!list.some(item => item.environment === accessFrom.value)) {
    accessFrom.value = list.find(item => item.environment === props.selected?.environment)?.environment || list[0]?.environment || ''
  }
}, { immediate: true })
const url = ref('jdbc:mysql://localhost:3306/'), user = ref('')
const configSources = computed(() => managed.value.flatMap(item => (item.configs || [item.config]).map(config => ({
  project: item.project, environment: item.environment, config, key: [item.project,item.environment,config].join('/'),
}))))
const mode = ref<'blank' | 'copy'>(managed.value.length ? 'copy' : 'blank')
const sourceKey = ref(configSources.value.find(s => s.project === props.selected?.project && s.environment === props.selected?.environment && s.config === props.selected?.config)?.key || configSources.value[0]?.key || '')
const source = computed(() => configSources.value.find(item => item.key === sourceKey.value))
const template = ref<Template>(), inherit = ref(false), loading = ref(false)
const options = ref<Record<string,string>>({}), replaceUrl = ref(false), retry = ref(0)
const edits = computed(() => changes(template.value?.snapshot.values || {},options.value))
const sourceUrl = computed(() => template.value?.target || '')
const sourceUser = computed(() => template.value?.snapshot.effective['flydb.user'] || '')
const credentialMode = ref('password'), password = ref(''), passwordEnv = ref('')
const busy = ref(false), error = ref(''), reloadSource = ref(false)
const copying = computed(() => mode.value === 'copy')
const canSave = computed(() => !busy.value && !loading.value && !conflict.value && (!project.value || accessFrom.value)
  && (!copying.value || !!template.value))
watch([newProject, project, environment, accessFrom], () => { if (!reloadSource.value) error.value = '' })
const count = computed(() => Object.keys(edits.value).length + Number(url.value !== sourceUrl.value)
  + Number(user.value !== sourceUser.value) + Number(credentialMode.value !== 'keep'))
watch(credentialMode, () => { password.value = ''; passwordEnv.value = '' })
watch([mode,sourceKey,retry], async (current, previous, onCleanup) => {
  let active = true
  onCleanup(() => { active = false })
  // 同一来源重新载入时，把用户刚改的差异带到最新快照。
  const reloading = !!template.value && current[0] === previous?.[0] && current[1] === previous?.[1]
  const keepUrl = reloading && url.value !== sourceUrl.value, keepUser = reloading && user.value !== sourceUser.value
  const keepEdits = reloading ? edits.value : {}
  error.value = ''
  reloadSource.value = false
  if (!reloading) {
    template.value = undefined; options.value = {}; replaceUrl.value = false
    password.value = ''; passwordEnv.value = ''; inherit.value = false; user.value = ''
    credentialMode.value = copying.value ? 'keep' : 'password'
    url.value = copying.value ? '' : 'jdbc:mysql://localhost:3306/'
  }
  loading.value = copying.value
  if (!copying.value || !source.value) return
  try {
    const {project, environment, config} = source.value
    const result = await props.api<Template>('environmentTemplate', {project,environment,config})
    if (!active) return
    template.value = result; options.value = {...result.snapshot.values}
    for (const [key,value] of Object.entries(keepEdits)) {
      if (value === null) delete options.value[key]
      else options.value[key] = value
    }
    if (!keepUrl) url.value = sourceUrl.value
    if (!keepUser) user.value = sourceUser.value
  } catch(e) {
    if (active) { error.value = e instanceof Error ? e.message : String(e); reloadSource.value = true }
  }
  finally { if (active) loading.value = false }
}, {immediate:true})

async function save() {
  if (!canSave.value) return
  busy.value = true
  error.value = ''
  try {
    const result = await props.api<{ project: string; environment: string }>('createEnvironment', {
      project: project.value || newProject.value.trim(), environment: environment.value.trim(),
      ...(project.value ? { accessFrom: accessFrom.value } : {}),
      ...(copying.value ? {
        template: { project: source.value!.project, environment: source.value!.environment, config: source.value!.config,
          revision: template.value!.snapshot.revision, inherit: inherit.value }, optionEdits: edits.value,
      } : {}),
      ...(!copying.value || url.value !== sourceUrl.value ? {url: url.value.trim()} : {}),
      ...(!copying.value || user.value !== sourceUser.value ? {user: user.value} : {}),
      ...(credentialMode.value === 'keep' ? {} : credentialMode.value === 'variable' ? { passwordEnv: passwordEnv.value } : { password: password.value }),
    })
    password.value = ''
    emit('created', result)
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
    reloadSource.value = e instanceof ApiError && e.code === 'CONFIG_CHANGED'
  }
  finally { busy.value = false }
}
</script>

<template>
  <NModal :show="true" :mask-closable="false" :close-on-esc="!busy" @update:show="show => { if (!show && !busy) emit('close') }">
    <!-- 弹窗的焦点组件通过 div 根节点定位内容并限制键盘焦点。 -->
    <div class="dialog-surface environment-dialog" role="dialog" aria-modal="true" aria-labelledby="create-online-environment">
      <form class="profile-dialog" @submit.prevent="save">
        <header class="dialog-header"><h2 id="create-online-environment">{{ tr('新建环境', 'New environment') }}</h2></header>
        <div class="profile-dialog-body">
          <div v-if="configSources.length" class="segmented create-modes" role="group" :aria-label="tr('配置来源','Configuration source')">
            <button type="button" :aria-pressed="copying" @click="mode = 'copy'">{{ tr('复制已有配置','Copy existing configuration') }}</button>
            <button type="button" :aria-pressed="!copying" @click="mode = 'blank'">{{ tr('从空白创建','Start from scratch') }}</button>
          </div>
          <label v-if="copying" class="field"><span>{{ tr('来源配置','Source configuration') }}</span>
            <select v-model="sourceKey" :disabled="busy"><option v-for="item in configSources" :key="item.key" :value="item.key">{{ item.project }} / {{ item.environment }} · {{ item.config }}</option></select>
          </label>
          <div class="form-grid">
            <label v-if="projects.length" class="field"><span>{{ tr('所属项目','Project') }}</span>
              <select v-model="project"><option v-for="name in projects" :key="name">{{ name }}</option><option value="">{{ tr('新建项目…','New project…') }}</option></select>
            </label>
            <label v-if="!project" class="field"><span>{{ tr('新项目标识','New project ID') }}</span>
              <input v-model="newProject" placeholder="orders" maxlength="64" pattern="[A-Za-z0-9][A-Za-z0-9_.\-]{0,63}" required />
            </label>
            <label class="field"><span>{{ tr('环境标识','Environment ID') }}</span>
              <input v-model="environment" placeholder="uat" maxlength="64" pattern="[A-Za-z0-9][A-Za-z0-9_.\-]{0,63}" required />
              <small>{{ tr('以字母或数字开头，可用短横线、点和下划线。','Start with a letter or number. Hyphens, dots and underscores are allowed.') }}</small>
            </label>
          </div>
          <label v-if="project && sources.length > 1" class="field"><span>{{ tr('沿用哪个环境的访问权限','Use access permissions from') }}</span>
            <select v-model="accessFrom" required><option v-for="item in sources" :key="item.environment">{{ item.environment }}</option></select>
            <small>{{ tr('同事在所选环境有什么权限，在新环境也有什么权限。新环境使用下面填写的独立连接。','Colleagues keep the same access level as in the selected environment. This environment gets its own connection below.') }}</small>
          </label>
          <p v-else-if="project" class="muted">{{ tr('访问权限沿用','Access follows') }} {{ project }} / {{ accessFrom }}。</p>
          <div v-else-if="conflict" class="notice project-conflict" role="alert">
            <template v-if="conflict.project">
              {{ tr('这个项目已存在。可沿用项目内的访问权限，也可以换一个新标识。','This project exists. Use its access permissions or choose a new ID.') }}
              <button type="button" class="text-button" @click="project = conflict.project">{{ tr('使用已有项目','Use existing project') }} {{ conflict.project }}</button>
            </template>
            <span v-else-if="conflict.removed">{{ tr('请先从「已删除环境」恢复该项目的环境，或换一个新项目标识。','Restore an environment from Deleted environments or use another project ID.') }}</span>
            <span v-else>{{ tr('请更换项目标识，或联系管理员分配环境管理权限。','Choose another project ID or ask an administrator for management access.') }}</span>
          </div>
          <p v-else class="muted">{{ tr('新项目创建后只有你可以访问。','Only you have access to the new project initially.') }}</p>
          <p v-if="loading" role="status">{{ tr('正在读取来源配置…','Loading source configuration…') }}</p>
          <template v-if="!copying || template">
          <label v-if="copying" class="field"><span><input v-model="inherit" type="checkbox" /> {{ tr('跟随源配置文件','Follow the source configuration file') }}</span>
            <small>{{ inherit ? tr('源文件以后变更时，未覆盖的项会同步更新。','Future source-file changes flow through unless overridden.') : tr('创建独立配置，保留来源里的凭据引用、占位符和发布设置。','Create a separate configuration, preserving credential references, placeholders and release settings.') }}</small>
          </label>
          <h3>{{ tr('数据库连接','Database connection') }}</h3>
          <p class="muted">{{ tr('填写 Flydb 服务器能访问的数据库地址。创建时只保存连接，数据库保持原样。','Enter an address reachable from the Flydb server. Creating the environment only saves its connection.') }}</p>
          <div v-if="copying && sourceUrl.includes('****') && !replaceUrl" class="field"><code>{{ sourceUrl }}</code>
            <button type="button" class="text-button" @click="replaceUrl = true; url = ''">{{ tr('替换连接地址','Replace connection URL') }}</button>
          </div>
          <JdbcEditor v-else v-model="url" />
          <div class="form-grid connection-credentials">
            <label class="field"><span>{{ tr('数据库用户名','Database user') }}</span><input v-model="user" autocomplete="off" /></label>
            <label class="field"><span>{{ tr('密码来源','Password source') }}</span>
              <select v-model="credentialMode"><option v-if="copying" value="keep">{{ tr('沿用来源凭据','Keep source credentials') }}</option><option value="password">{{ tr('输入密码','Enter password') }}</option><option value="variable">{{ tr('服务器环境变量','Server environment variable') }}</option></select>
            </label>
          </div>
          <label v-if="credentialMode === 'password'" class="field"><span>{{ copying ? tr('新的数据库密码','New database password') : tr('数据库密码（可选）','Database password (optional)') }}</span>
            <input v-model="password" :required="copying" type="password" autocomplete="new-password" />
            <small>{{ tr('密码单独保存在服务器的凭据文件中，连接配置只记录引用。','The password is stored in a separate server credential file. The configuration contains its reference.') }}</small>
          </label>
          <label v-else-if="credentialMode === 'variable'" class="field"><span>{{ tr('服务器环境变量名','Server variable name') }}</span>
            <input v-model="passwordEnv" required pattern="[A-Za-z_][A-Za-z0-9_]*" placeholder="ORDERS_DB_PASSWORD" />
            <small>{{ tr('填写 Flydb 服务进程已有的变量名，例如 ORDERS_DB_PASSWORD。','Enter the name of a variable available to the Flydb service process.') }}</small>
          </label>
          <details v-if="copying && template" class="settings-section"><summary>{{ tr('查看和调整发布配置','Review and change release settings') }}</summary>
            <ConfigCatalog :model-value="options" :known-keys="template.knownKeys" :snapshot="template.snapshot" :defaults="template.defaults"
              :editable-keys="template.editableKeys" copying @set="(key,value) => options[key] = value" @remove="key => delete options[key]" />
          </details>
          </template>
          <p v-if="error" class="notice error" role="alert">{{ error }} <button v-if="copying && reloadSource" type="button" class="text-button" @click="retry++">{{ tr('重新读取来源','Reload source') }}</button></p>
        </div>
        <footer class="dialog-actions"><span v-if="copying && template" class="muted" role="status">{{ t('copyEdits',{count}) }}</span><button type="button" class="button" :disabled="busy" @click="emit('close')">{{ t('cancel') }}</button>
          <button class="button primary" :disabled="!canSave">{{ tr('创建环境','Create environment') }}</button></footer>
      </form>
    </div>
  </NModal>
</template>
<style scoped>
.environment-dialog { padding: 0; overflow: hidden; }
.project-conflict { flex-wrap: wrap; gap: 4px 12px; }
.project-conflict button { white-space: normal; overflow-wrap: anywhere; text-align: left; }
.profile-dialog-body > .field, .profile-dialog-body > .form-grid { margin-bottom: 16px; }
.profile-dialog-body > .field:last-child { margin-bottom: 0; }
.create-modes { margin-bottom: 16px; }
.connection-credentials { margin-top: 16px; }
</style>
