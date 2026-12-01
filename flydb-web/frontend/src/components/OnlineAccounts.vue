<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
interface User { username: string; disabled: boolean; manager: boolean; revision: string; grants: Record<string,string> }
interface List { users: User[]; scopes: string[] }
const props = defineProps<{ api: <T>(action: string, body?: object) => Promise<T> }>()
const { locale } = useI18n()
const tr = (zh: string, en: string) => locale.value === 'en' ? en : zh
const data = ref<List>(), editing = ref<User>(), busy = ref(false), error = ref(''), feedback = ref(''), filter = ref('')
async function load() {
  busy.value = true
  error.value = feedback.value = ''
  try { data.value = await props.api<List>('users'); editing.value = undefined }
  catch (e) { error.value = e instanceof Error ? e.message : String(e) }
  finally { busy.value = false }
}
function edit(user: User) {
  editing.value = { ...user, grants: { ...user.grants } }
  error.value = feedback.value = ''
}
async function save() {
  const user = editing.value
  if (!user || busy.value) return
  const original = data.value?.users.find(item => item.username === user.username)
  if (user.disabled && !original?.disabled && !window.confirm(tr('停用 ', 'Disable ') + user.username + tr('？该账号会退出登录，已创建的访问凭据将被撤销。', '? This signs the user out and revokes their issued tokens.'))) return
  busy.value = true
  error.value = ''
  try {
    const grants = Object.fromEntries(Object.entries(user.grants).filter(([, role]) => role))
    data.value = await props.api<List>('updateUser', { username: user.username, revision: user.revision, disabled: user.disabled, grants })
    feedback.value = tr('已保存 ', 'Saved ') + user.username
    editing.value = undefined
  } catch (e) { error.value = e instanceof Error ? e.message : String(e) }
  finally { busy.value = false }
}
onMounted(load)
</script>
<template>
  <section class="account-panel">
    <div class="section-heading"><h2>{{ tr('账号管理','Account management') }}</h2><button class="button compact" :disabled="busy || !!editing" @click="load">{{ tr('刷新列表','Refresh list') }}</button></div>
    <p class="muted">{{ tr('同事注册后会出现在这里。为账号分配环境权限，或停用离开团队的账号。','Registered colleagues appear here. Assign environment access or disable accounts that are no longer needed.') }}</p>
    <p v-if="error" class="notice error" role="alert">{{ error }}</p><p v-if="feedback" class="accent" role="status">{{ feedback }}</p>
    <form v-if="editing" @submit.prevent="save">
      <h3>{{ editing.username }}</h3>
      <label class="field">{{ tr('账号状态','Account status') }}<select v-model="editing.disabled"><option :value="false">{{ tr('启用','Active') }}</option><option :value="true">{{ tr('停用','Disabled') }}</option></select></label>
      <h3>{{ tr('环境权限','Environment access') }}</h3>
      <p class="small muted">{{ tr('沿用此环境权限的副本会同步生效。','Copies that inherit permissions from these environments follow the same grants.') }}</p>
      <label v-for="scope in data?.scopes" :key="scope" class="account-row">{{ scope }}
        <select :value="editing.grants[scope] || ''" @change="editing.grants[scope] = ($event.target as HTMLSelectElement).value">
          <option value="">{{ tr('无权限','No access') }}</option><option value="view">{{ tr('只读','View') }}</option><option value="execute">{{ tr('可执行','Execute') }}</option><option value="manage">{{ tr('环境管理员','Manage environment') }}</option>
        </select>
      </label>
      <div class="actions"><button class="button primary" :disabled="busy">{{ tr('保存账号','Save account') }}</button><button type="button" class="button" :disabled="busy" @click="editing = undefined; error = ''">{{ tr('取消','Cancel') }}</button></div>
    </form>
    <template v-else>
      <input v-model="filter" type="search" class="migration-search" :placeholder="tr('搜索账号','Search accounts')" :aria-label="tr('搜索账号','Search accounts')" />
      <div v-for="user in data?.users.filter(u => u.username.toLowerCase().includes(filter.trim().toLowerCase()))" :key="user.username" class="account-row">
        <div><strong>{{ user.username }}</strong><small class="muted">{{ user.manager ? tr('账号管理员 · 由部署清单管理','Account administrator · deployment-managed') : user.disabled ? tr('已停用','Disabled') : tr('已启用','Active') + ' · ' + Object.keys(user.grants).length + tr(' 个授权环境',' environments') }}</small></div>
        <button v-if="!user.manager" class="button compact" @click="edit(user)">{{ tr('管理权限','Manage access') }}</button>
      </div>
    </template>
  </section>
</template>
