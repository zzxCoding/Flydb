<script setup lang="ts">
import { ref } from 'vue'
import { NModal } from 'naive-ui'
import { useI18n } from 'vue-i18n'

interface Entry {
  project: string
  environment: string
  displayName?: string
  environmentRevision?: string
  running?: boolean
}
const props = defineProps<{
  selected?: Entry
  removed: Entry[]
  api: <T>(action: string, input: object) => Promise<T>
}>()
const emit = defineEmits<{ close: []; changed: [action: string]; connection: [] }>()
const { locale, t } = useI18n()
const tr = (zh: string, en: string) => locale.value === 'en' ? en : zh
const displayName = ref(props.selected?.displayName || '')
const identifier = ref(props.selected?.environment || '')
const confirming = ref(false)
const busy = ref(false)
const error = ref('')

async function submit(action: string, environment: Entry) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await props.api(action, {
      project: environment.project,
      environment: environment.environment,
      revision: environment.environmentRevision || 'none',
      ...(action === 'renameEnvironment' ? { displayName: displayName.value, newEnvironment: identifier.value } : {}),
      ...(action === 'removeEnvironment' ? { confirmed: true } : {}),
    })
    emit('changed', action)
  } catch (failure) {
    error.value = failure instanceof Error ? failure.message : String(failure)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <NModal :show="true" :mask-closable="false" :close-on-esc="!busy" @update:show="show => { if (!show && !busy) emit('close') }">
    <div class="dialog-surface" role="dialog" aria-modal="true" aria-labelledby="online-manage-environment">
      <h2 id="online-manage-environment">{{ selected ? tr('管理环境', 'Manage environment') : tr('已删除环境', 'Deleted environments') }}</h2>
      <template v-if="selected">
        <p><code>{{ selected.project }}/{{ selected.environment }}</code></p>
        <template v-if="confirming">
          <p>{{ tr('删除后，环境会从工作台和 Agent 的可用环境中移除。连接、制品与记录会保留，可从「已删除环境」恢复。','Delete this environment from the workbench and agent catalog. Its connection, releases and history are kept for restoration.') }}</p>
          <div class="dialog-actions">
            <button type="button" class="button" :disabled="busy" @click="confirming = false">{{ t('cancel') }}</button>
            <button type="button" class="button danger" :disabled="busy || selected.running" @click="submit('removeEnvironment', selected)">{{ tr('确认删除环境', 'Delete environment') }}</button>
          </div>
        </template>
        <form v-else @submit.prevent="submit('renameEnvironment', selected)">
          <label class="field">
            <span>{{ tr('环境标识', 'Environment ID') }}</span>
            <input v-model.trim="identifier" maxlength="64" pattern="[A-Za-z0-9][A-Za-z0-9_.\-]{0,63}" required :disabled="busy" />
            <small>{{ tr('新版 CLI 和 Agent 接入信息会使用新标识。已有链接和旧标识继续指向同一环境。', 'New CLI and agent setup uses the new ID. Existing links and IDs still point to this environment.') }}</small>
          </label>
          <label class="field">
            <span>{{ tr('显示名称', 'Display name') }}</span>
            <input v-model.trim="displayName" :placeholder="selected.environment" maxlength="80" :disabled="busy" />
            <small>{{ tr('名称显示在侧栏，可留空以使用环境标识。', 'Shown in the sidebar. Leave blank to use the environment ID.') }}</small>
          </label>
          <div class="dialog-actions">
            <button type="button" class="button danger" :disabled="busy || selected.running" @click="confirming = true">{{ tr('删除环境', 'Delete environment') }}</button>
            <button type="button" class="button" :disabled="busy" @click="emit('connection')">{{ tr('编辑连接与配置', 'Edit connection and settings') }}</button>
            <button type="button" class="button" :disabled="busy" @click="emit('close')">{{ t('cancel') }}</button>
            <button class="button primary" :disabled="busy || (!identifier || identifier === selected.environment && displayName === (selected.displayName || ''))">{{ tr('保存环境', 'Save environment') }}</button>
          </div>
          <p v-if="selected.running" class="muted">{{ tr('任务运行期间暂不能删除此环境。','Wait for the environment task to complete before deleting it.') }}</p>
        </form>
      </template>
      <ul v-else class="account-list">
        <li v-for="entry in removed" :key="entry.project + '/' + entry.environment" class="account-row">
          <span>{{ entry.displayName || entry.environment }}<small>{{ entry.project }}/{{ entry.environment }}</small></span>
          <button type="button" class="button compact" :disabled="busy" @click="submit('restoreEnvironment', entry)">{{ tr('恢复环境', 'Restore environment') }}</button>
        </li>
      </ul>
      <p v-if="!selected && !removed.length" class="muted">{{ tr('没有已删除的环境。','No deleted environments.') }}</p>
      <p v-if="error" role="alert" class="notice error">{{ error }}</p>
      <div v-if="!selected" class="dialog-actions"><button type="button" class="button" :disabled="busy" @click="emit('close')">{{ t('close') }}</button></div>
    </div>
  </NModal>
</template>

<style scoped>
.account-list { list-style: none; padding: 0; }
.account-row small { display: block; }
</style>
