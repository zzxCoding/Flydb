<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import Icon from './Icon.vue'

const props = defineProps<{
  user: string; personalToken: boolean; canManageUsers?: boolean; canSignOut: boolean; busy: boolean; section: string
}>()
const emit = defineEmits<{ navigate: [page: 'tokens' | 'users']; signOut: [] }>()
const { locale } = useI18n()
const tr = (zh: string, en: string) => locale.value === 'en' ? en : zh
const menu = ref<HTMLDetailsElement>()
const trigger = ref<HTMLElement>()

function close(restoreFocus = false) {
  if (!menu.value?.open) return
  menu.value.open = false
  if (restoreFocus) trigger.value?.focus()
}
function outside(event: Event) {
  if (event.target instanceof Node && !menu.value?.contains(event.target)) close()
}
function choose(action: 'tokens' | 'users' | 'logout') {
  close(true)
  if (action === 'logout') emit('signOut')
  else emit('navigate', action)
}
onMounted(() => {
  document.addEventListener('pointerdown', outside, true)
  document.addEventListener('focusin', outside)
})
onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', outside, true)
  document.removeEventListener('focusin', outside)
})
</script>
<template>
  <details v-if="props.personalToken || props.canManageUsers || props.canSignOut" ref="menu" class="online-account-menu" @keydown.esc.stop.prevent="close(true)">
    <summary ref="trigger" class="account-trigger" :class="{ active: section === 'users' || section === 'tokens' }" :aria-label="tr('账号菜单','Account menu') + ' · ' + user" :title="tr('账号菜单','Account menu') + ' · ' + user">
      <Icon name="user" :size="17" /><span>{{ user }}</span><Icon name="up" :size="13" />
    </summary>
    <div class="account-options">
      <button v-if="personalToken" :aria-current="section === 'tokens' ? 'page' : undefined" @click="choose('tokens')"><Icon name="key" :size="16" />{{ tr('我的访问凭据','My access tokens') }}</button>
      <button v-if="canManageUsers" :aria-current="section === 'users' ? 'page' : undefined" @click="choose('users')"><Icon name="settings" :size="16" />{{ tr('账号管理','Account management') }}</button>
      <button v-if="canSignOut" class="account-signout" :disabled="busy" @click="choose('logout')"><Icon name="logout" :size="16" />{{ tr('退出登录','Sign out') }}</button>
    </div>
  </details>
  <span v-else class="account-trigger" :title="user"><Icon name="user" :size="17" /><span>{{ user }}</span></span>
</template>
