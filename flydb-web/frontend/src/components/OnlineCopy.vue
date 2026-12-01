<script setup lang="ts">
import { computed, ref } from 'vue'
import { NModal } from 'naive-ui'
import { useI18n } from 'vue-i18n'
interface Scope { project: string; environment: string; config: string; configs?: string[] }
const props = defineProps<{
  kind: 'project' | 'environment'; source: Scope; environments: Scope[]; target?: string
  api: <T>(action: string, data: object) => Promise<T>
}>()
const emit = defineEmits<{ close: []; created: [value: { project: string; environment: string }] }>()
const { t, locale } = useI18n()
const tr = (zh: string, en: string) => locale.value === 'en' ? en : zh
const whole = computed(() => props.kind === 'project')
const name = ref(((whole.value ? props.source.project : props.source.environment).slice(0, 59)) + '-copy')
const alias = ref(props.source.config), busy = ref(false), error = ref('')
const sources = computed(() => whole.value ? props.environments.filter(e => e.project === props.source.project) : [props.source])
async function save() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    const result = await props.api<{project: string; environment: string}>(whole.value ? 'duplicateProject' : 'duplicateEnvironment', {
      project: props.source.project, environment: props.source.environment, name: name.value.trim(),
      ...(whole.value ? {} : { config: alias.value }),
    })
    emit('created', result)
  } catch (e) { error.value = e instanceof Error ? e.message : String(e) }
  finally { busy.value = false }
}
</script>
<template>
  <NModal :show="true" :mask-closable="!busy" @update:show="value => { if (!value && !busy) emit('close') }">
    <div class="dialog-surface"><form @submit.prevent="save">
      <h2>{{ whole ? tr('复制项目','Copy project') : tr('复制环境','Copy environment') }}</h2>
      <div class="muted">{{ tr('来源','Source') }} · {{ source.project }}{{ whole ? '' : ' / ' + source.environment }}</div>
      <label class="field"><span>{{ whole ? tr('新项目标识','New project ID') : tr('新环境标识','New environment ID') }}</span>
        <input v-model="name" maxlength="64" pattern="[A-Za-z0-9][A-Za-z0-9_.\-]{0,63}" required autofocus :disabled="busy" />
        <small>{{ tr('以字母或数字开头，可使用点、短横线和下划线。','Start with a letter or number. Dots, hyphens and underscores are allowed.') }}</small>
      </label>
      <label v-if="!whole && (source.configs?.length || 0) > 1" class="field">
        <span>{{ tr('副本使用的服务器连接配置','Server connection for the copy') }}</span>
        <select v-model="alias" :disabled="busy"><option v-for="a in source.configs" :key="a">{{ a }}</option></select>
      </label>
      <ul class="copy-scopes"><li v-for="e in sources" :key="e.environment"><strong>{{ e.environment }}</strong><code>{{ whole ? e.config : alias }}</code></li></ul>
      <p v-if="!whole && target && alias === source.config" class="profile-target"><code>{{ target }}</code></p>
      <p>{{ tr('副本沿用登记的数据库连接和权限，带上当前配置和已发布版本。草稿与执行记录从空白开始。复制不会创建数据库。','The copy reuses registered connections and access, including configuration and published releases. Drafts and task history start empty. Copying does not create a database.') }}</p>
      <p v-if="error" role="alert" class="notice error">{{ error }}</p>
      <footer class="dialog-actions"><button type="button" class="button" :disabled="busy" @click="emit('close')">{{ t('cancel') }}</button><button class="button primary" :disabled="busy || !name.trim()">{{ tr('创建副本','Create copy') }}</button></footer>
    </form></div>
  </NModal>
</template>
