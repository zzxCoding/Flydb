<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import CopyAction from './CopyAction.vue'
interface Token { id: string; name: string; createdAt: string }
interface Result { tokens: Token[]; deploymentToken: boolean; secret?: string }
const props = defineProps<{ api: <T>(action: string, body?: object) => Promise<T> }>()
const emit = defineEmits<{ changed: [] }>()
const { locale } = useI18n()
const tr = (zh: string, en: string) => locale.value === 'en' ? en : zh
const data = ref<Result>(), name = ref(''), secret = ref(''), busy = ref(false), error = ref('')
async function run(action: 'myTokens' | 'createToken' | 'revokeToken', body: object = {}) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    const result = await props.api<Result>(action, body)
    secret.value = result.secret || ''
    data.value = { tokens: result.tokens, deploymentToken: result.deploymentToken }
    if (action === 'createToken') name.value = ''
    if (action !== 'myTokens') emit('changed')
  } catch (e) { error.value = e instanceof Error ? e.message : String(e) }
  finally { busy.value = false }
}
function revoke(token: Pick<Token, 'id' | 'name'>) {
  if (window.confirm(tr('撤销「', 'Revoke “') + token.name + tr('」？使用它的客户端将无法继续访问。', '”? Clients using it will lose access.')))
    void run('revokeToken', { id: token.id })
}
onMounted(() => run('myTokens'))
</script>
<template>
  <section class="account-panel">
    <h2>{{ tr('我的访问凭据', 'My access tokens') }}</h2>
    <p class="muted">{{ tr('为每个 Agent 或流水线单独创建一份凭据。它使用你当前的环境权限，可以单独撤销。', 'Give each agent or pipeline its own token. It uses your current environment permissions and can be revoked independently.') }}</p>
    <form class="account-form" @submit.prevent="run('createToken', {name: name.trim()})">
      <label class="field">{{ tr('凭据名称','Token name') }}<input v-model="name" required maxlength="80" :placeholder="tr('例如 测试环境发布流水线', 'e.g. QA release pipeline')" /></label>
      <button class="button primary" :disabled="busy || !name.trim() || !!secret">{{ tr('创建凭据','Create token') }}</button>
    </form>
    <div v-if="secret" class="account-secret">
      <label class="field">{{ tr('请复制保存，完整凭据仅显示这一次。','Copy and save this token. The full value is shown only once.') }}<input readonly :value="secret" spellcheck="false" /></label>
      <div class="actions"><CopyAction :label="tr('复制凭据','Copy token')" :text="secret" />
        <button class="button compact" @click="secret = ''">{{ tr('已保存，收起','Saved, hide token') }}</button></div>
    </div>
    <p v-if="error" class="notice error" role="alert">{{ error }}</p>
    <div v-for="item in data?.tokens" :key="item.id" class="account-row">
      <div><strong>{{ item.name }}</strong><small class="muted">{{ tr('创建于 ', 'Created ') + new Date(item.createdAt).toLocaleString(locale) }}</small></div>
      <button class="button compact danger" :disabled="busy || !!secret" @click="revoke(item)">{{ tr('撤销','Revoke') }}</button>
    </div>
    <p v-if="data && !data.tokens.length" class="muted">{{ tr('还没有在工作台创建的凭据。','No tokens created in the workbench yet.') }}</p>
    <div v-if="data?.deploymentToken" class="account-row">
      <div><strong>{{ tr('原部署凭据','Original deployment token') }}</strong><small class="muted">{{ tr('撤销前，请确认使用它的客户端已换用新凭据。','Switch clients to a new token before revoking this one.') }}</small></div>
      <button class="button compact danger" :disabled="busy || !!secret" @click="revoke({ id: 'deployment', name: tr('原部署凭据','original deployment token') })">{{ tr('撤销','Revoke') }}</button>
    </div>
  </section>
</template>
