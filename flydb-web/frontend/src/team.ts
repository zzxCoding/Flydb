import { createApp } from 'vue'
import TeamApp from './TeamApp.vue'
import { i18n } from './i18n'
import './style.css'
import './team.css'
createApp(TeamApp).use(i18n).mount('#app')
