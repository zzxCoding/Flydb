<script setup lang="ts">
import { ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
type Maintenance = 'baseline' | 'repair' | 'clean'
interface Ticket {
  token: string; command: Maintenance; target: string; user: string; table: string; release: string
  config: string; baselineVersion?: string; disabled?: boolean
}
const props = defineProps<{ project: string; environment: string; config: string; revision?: string
  release: string; releases: string[]; baseline: string; manage: boolean; busy: boolean
  api: <T>(action: string, args: object) => Promise<T> }>()
const emit = defineEmits<{ select: [release: string]; run: [action: 'validate' | 'undoPreview']; task: [id: string]; busy: [value: boolean] }>()
const { t, locale } = useI18n()
const tr = (zh: string, en: string) => locale.value === 'en' ? en : zh
const version = ref(props.baseline), working = ref(false), error = ref(''), ticket = ref<Ticket>()
const confirmed = ref(false), text = ref('')
function cancel() { ticket.value = undefined; confirmed.value = false; text.value = ''; error.value = '' }
watch(() => [props.release, props.config, props.revision], cancel)
watch(() => props.baseline, value => { version.value = value })
async function operation(command: Maintenance, submit = false) {
  if (working.value || props.busy) return
  working.value = true
  emit('busy', true)
  error.value = ''
  try {
    const data = { project: props.project, environment: props.environment, expectedConfig: props.config, release: props.release, command,
      ...(command === 'baseline' && { baselineVersion: submit ? ticket.value?.baselineVersion : version.value }) }
    if (submit && ticket.value) {
      const task = await props.api<{ id: string }>('runMaintenance', { ...data, token: ticket.value.token, confirmed: confirmed.value, confirmationText: text.value })
      cancel()
      emit('task', task.id)
    } else {
      cancel()
      ticket.value = await props.api<Ticket>('prepareMaintenance', data)
    }
  } catch (e) { error.value = e instanceof Error ? e.message : String(e) }
  finally { working.value = false; emit('busy', false) }
}
</script>

<template>
  <section>
    <h2>{{ t('advanced') }}</h2>
    <label class="inline-field release-source">{{ tr('发布版本', 'Release') }}
      <select :value="release" :disabled="working || busy || !releases.length" @change="emit('select', ($event.target as HTMLSelectElement).value)">
        <option v-for="r in releases" :key="r">{{ r }}</option>
      </select>
    </label>
    <p v-if="!release" class="notice">{{ tr('先在「版本文件」准备一个版本。', 'Prepare a release in Release files first.') }}</p>
    <p v-if="error" class="notice error" role="alert">{{ error }}</p>
    <div v-if="ticket" class="online-confirm" :class="{ danger: ticket.command === 'clean' }" role="region" :aria-label="t(ticket.command)">
      <h3>{{ tr('核对操作目标', 'Review the target') }} · {{ t(ticket.command) }}</h3>
      <p>{{ t(ticket.command === 'clean' ? 'cleanScope' : ticket.command === 'repair' ? 'repairBody' : 'baselineBody') }}</p>
      <dl class="team-facts">
        <dt>{{ tr('项目 / 环境', 'Project / environment') }}</dt><dd>{{ project }} / {{ environment }}</dd>
        <dt>{{ t('target') }}</dt><dd><code>{{ ticket.target }}</code></dd>
        <dt>{{ tr('数据库账号', 'Database user') }}</dt><dd>{{ ticket.user || '—' }}</dd>
        <dt>{{ tr('历史表', 'History table') }}</dt><dd>{{ ticket.table }}</dd>
        <dt>{{ tr('配置 / 制品', 'Configuration / release') }}</dt><dd>{{ ticket.config }} / {{ ticket.release }}</dd>
        <template v-if="ticket.command === 'baseline'"><dt>{{ t('baselineVersion') }}</dt><dd>{{ ticket.baselineVersion }}</dd></template>
      </dl>
      <p v-if="ticket.disabled" class="notice warning">{{ tr('服务器配置已禁止清空此环境。', 'The server configuration disables clean in this environment.') }}</p>
      <template v-else>
        <label class="inline-field"><input v-model="confirmed" type="checkbox" />{{ ticket.command === 'clean' ? t('cleanAcknowledge') : tr('已核对目标和操作影响', 'I reviewed the target and effect') }}</label>
        <label v-if="ticket.command === 'clean'" class="field">{{ t('cleanType') }}<input v-model="text" autocomplete="off" /></label>
      </template>
      <div class="actions">
        <button class="button" :disabled="working" @click="cancel">{{ t('cancel') }}</button>
        <button class="button" :class="ticket.command === 'clean' ? 'danger' : 'primary'" :disabled="working || ticket.disabled || !confirmed || (ticket.command === 'clean' && text !== 'CLEAN')" @click="operation(ticket.command, true)">
          {{ tr('确认', 'Confirm') }} · {{ t(ticket.command) }}
        </button>
      </div>
    </div>
    <div v-else class="online-operations">
      <div class="online-operation"><div><h3>{{ t('validate') }}</h3><p>{{ tr('比对数据库历史与制品内的脚本，并解析待发布的 SQL。', 'Check database history against the artifact and parse pending SQL.') }}</p></div>
        <button class="button" :disabled="busy || working || !release" @click="emit('run', 'validate')">{{ tr('校验发布版本', 'Validate release') }}</button>
      </div>
      <p v-if="!manage" class="muted">{{ tr('撤销迁移、设置基线、修复历史及清空数据库需要此环境的管理权限。', 'Undo, baseline, repair and clean require manage access to this environment.') }}</p>
      <template v-else>
        <div class="online-operation"><div><h3>{{ t('undo') }}</h3><p>{{ tr('先预览可撤销的版本和对应的 U 脚本，再确认执行。', 'Preview the eligible version and its undo SQL before executing.') }}</p></div>
          <button class="button" :disabled="busy || working || !release" @click="emit('run', 'undoPreview')">{{ t('undo-plan') }}</button>
        </div>
        <div v-for="op in (['baseline','repair','clean'] as const)" :key="op" class="online-operation">
          <div><h3>{{ t(op) }}</h3><p>{{ t(op === 'baseline' ? 'baselineBody' : op === 'repair' ? 'repairBody' : 'cleanScope') }}</p></div>
          <div class="actions"><label v-if="op === 'baseline'" class="inline-field">{{ t('baselineVersion') }}<input v-model="version" class="baseline-version" /></label>
            <button class="button" :class="{ danger: op === 'clean' }" :disabled="busy || working || !release || (op === 'baseline' && !version.trim())" @click="operation(op)">{{ tr('核对', 'Review') }} · {{ t(op) }}</button>
          </div>
        </div>
      </template>
    </div>
  </section>
</template>
