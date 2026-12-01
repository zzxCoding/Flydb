<script setup lang="ts">
import { computed, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import type { CommandResult } from '../types'
import Icon from './Icon.vue'
import Status from './Status.vue'
import Pagination from './Pagination.vue'
const props = defineProps<{ inspection?: CommandResult }>()
const migrationQuery = defineModel<string>('query', { default: '' })
const migrationPage = defineModel<number>('page', { default: 0 })
const migrationPageSize = 10
const { t, locale } = useI18n()
const migrations = computed(() => props.inspection?.migrations ?? [])
const matchingMigrations = computed(() => {
  const value = migrationQuery.value.trim().toLowerCase()
  return value
    ? migrations.value.filter((m) =>
        `${m.version ?? ''} ${m.script} ${m.description ?? ''}`.toLowerCase().includes(value),
      )
    : migrations.value
})
const visibleMigrations = computed(() =>
  matchingMigrations.value.slice(
    migrationPage.value * migrationPageSize,
    (migrationPage.value + 1) * migrationPageSize,
  ),
)
watch(migrationQuery, () => {
  migrationPage.value = 0
})
watch(
  () => matchingMigrations.value.length,
  (count) => {
    migrationPage.value = Math.min(migrationPage.value, Math.max(0, Math.ceil(count / migrationPageSize) - 1))
  },
)
const pending = computed(
  () =>
    migrations.value.filter((m) => ['PENDING', 'OUT_OF_ORDER', 'OUTDATED'].includes(m.state ?? '')).length,
)
const applied = computed(
  () =>
    migrations.value.filter((m) =>
      ['SUCCESS', 'BASELINE', 'MISSING', 'FUTURE', 'OUTDATED'].includes(m.state ?? ''),
    ).length,
)
</script>
<template>
  <div v-if="inspection" class="migration-summary">
    <div>
      <span>{{ t('databaseVersion') }}</span
      ><strong class="mono">{{ inspection.current ?? '—' }}</strong>
    </div>
    <div>
      <span>{{ t('pending') }}</span
      ><strong class="accent">{{ pending.toLocaleString(locale) }}</strong>
    </div>
    <div>
      <span>{{ t('applied') }}</span
      ><strong>{{ applied.toLocaleString(locale) }}</strong>
    </div>
  </div>
  <input
    v-if="migrations.length"
    v-model="migrationQuery"
    class="migration-search"
    type="search"
    :aria-label="t('searchMigrations')"
    :placeholder="t('searchMigrations')"
  /><Pagination
    v-if="migrations.length"
    v-model="migrationPage"
    :total="matchingMigrations.length"
    :size="migrationPageSize"
  />
  <div v-if="migrations.length" class="table-scroll">
    <table class="migration-table">
      <thead>
        <tr>
          <th>{{ t('version') }}</th>
          <th>{{ t('script') }}</th>
          <th>{{ t('state') }}</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="m in visibleMigrations" :key="`${m.script}-${m.state}`">
          <td>
            <span class="version-tag">{{ m.version ?? 'R' }}</span>
          </td>
          <td>
            <span class="script-name"
              ><Icon name="file" :size="16" /><code>{{ m.script }}</code></span
            ><small>{{
              ['MISSING', 'FUTURE'].includes(m.state ?? '') ? t('historyOnlyScript') : m.description
            }}</small>
          </td>
          <td><Status :value="m.state ?? 'UNKNOWN'" /></td>
        </tr>
      </tbody>
    </table>
  </div>
  <slot v-else />
  <Pagination
    v-if="migrations.length"
    v-model="migrationPage"
    :total="matchingMigrations.length"
    :size="migrationPageSize"
  />
</template>
