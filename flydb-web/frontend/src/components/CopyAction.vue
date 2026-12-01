<script setup lang="ts">
import { ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import Icon from './Icon.vue'
const props = defineProps<{ text: string; label: string }>()
const { t } = useI18n()
const copied = ref(false),
  manual = ref(false)
watch(
  () => props.text,
  () => {
    copied.value = false
    manual.value = false
  },
)
async function copy() {
  try {
    await navigator.clipboard.writeText(props.text)
    copied.value = true
    manual.value = false
  } catch {
    manual.value = true
  }
}
</script>
<template>
  <span class="team-copy"
    ><button type="button" class="button compact" @click="copy">
      <Icon :name="copied ? 'check' : 'copy'" :size="15" />{{ copied ? t('copied') : label }}
    </button>
    <label v-if="manual" class="field"
      ><small>{{ t('agentCopyFallback') }}</small
      ><textarea
        readonly
        :aria-label="label"
        :value="text"
        @focus="($event.target as HTMLTextAreaElement).select()"
      />
    </label>
  </span>
</template>
