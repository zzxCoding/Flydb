// @vitest-environment happy-dom
import { afterEach, expect, it, vi } from 'vitest'
import { createApp, type App } from 'vue'
import OnlineConfigFile from './components/OnlineConfigFile.vue'
import { i18n } from './i18n'
import { ApiError } from './api'

vi.mock('./components/ConfigTextEditor.vue', () => ({ default: {
  props: ['modelValue', 'readonly'],
  emits: ['update:modelValue', 'save'],
  template: '<textarea :readonly="readonly" :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />',
} }))
let app: App
afterEach(() => { app?.unmount(); document.body.replaceChildren() })

it('keeps the raw draft after a conflict and rebases only after the maintainer chooses it', async () => {
  i18n.global.locale.value = 'zh-CN'
  const first = { fileName: 'qa.conf', config: 'default', revision: 'r1', references: ['orders/qa · default'], content: '# original\nflydb.user=qa\n' }
  const changed = { ...first, revision: 'r2', content: '# by another user\nflydb.user=qa\n' }
  const api = vi.fn().mockResolvedValueOnce(first)
    .mockRejectedValueOnce(new ApiError('CONFIG_CONFLICT', '并发修改', 409))
    .mockResolvedValueOnce(changed)
    .mockResolvedValueOnce({ ...first, revision: 'r3', content: '# mine\nflydb.user=candidate\n' })
  const root = document.createElement('div')
  document.body.append(root)
  app = createApp(OnlineConfigFile, { project: 'orders', environment: 'qa', alias: 'default', knownKeys: [], api }).use(i18n)
  app.mount(root)
  await vi.waitFor(() => expect(root.querySelector('textarea')?.value).toBe(first.content))
  const draft = '# mine\nflydb.user=candidate\n'
  const input = root.querySelector('textarea')!
  input.value = draft
  input.dispatchEvent(new Event('input'))
  const button = (label: string) => Array.from(root.querySelectorAll('button')).find(b => b.textContent.trim() === label)!
  await vi.waitFor(() => expect(button('保存原文件').disabled).toBe(false))
  button('保存原文件').click()
  await vi.waitFor(() => expect(root.querySelector('[role=alert]')).toBeTruthy())
  expect(input.value).toBe(draft)
  expect(button('保存原文件').disabled).toBe(true)
  button('核对外部修改').click()
  await vi.waitFor(() => expect(root.querySelector('textarea[readonly]')).toBeTruthy())
  button(i18n.global.t('keepSourceDraft')).click()
  await vi.waitFor(() => expect(button('保存原文件').disabled).toBe(false))
  button('保存原文件').click()
  await vi.waitFor(() => expect(root.querySelector('[role=status]')?.textContent).toContain('已保存到服务器原文件'))
  expect(api).toHaveBeenLastCalledWith('saveConfigFile', {
    project: 'orders', environment: 'qa', expectedConfig: 'default', revision: 'r2', content: draft,
  })
})
