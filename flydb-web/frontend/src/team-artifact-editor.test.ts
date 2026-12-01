// @vitest-environment happy-dom
import { createApp, nextTick, type App } from 'vue'
import { afterEach, expect, it, vi } from 'vitest'
import TeamArtifacts from './components/TeamArtifacts.vue'
import { i18n } from './i18n'

vi.mock('./components/SqlPreview.vue', () => ({
  default: { props: ['text', 'editable'], emits: ['update:text'], template: '<textarea :value="text" :readonly="!editable" @input="$emit(\'update:text\', $event.target.value)" />' },
}))
let app: App
afterEach(() => { app.unmount(); document.body.replaceChildren(); vi.unstubAllGlobals() })

async function mount(manage = true) {
  i18n.global.locale.value = 'zh-CN'
  const root = document.createElement('div')
  document.body.append(root)
  const files = [{ path: 'V1__orders.sql', size: 9 }, { path: 'notes.txt', size: 8 }]
  const api = vi.fn(async (action: string, args?: Record<string, unknown>) => {
    switch (action) {
      case 'draft': return { revision: 'none', files: [] }
      case 'releaseFiles': return { files, sha256: 'abcdef' }
      case 'releaseFile': return { text: 'SELECT 1;', revision: 'none' }
      case 'removeRelease': return { release: args?.release, removed: true }
      case 'saveFile':
        if (args?.path === 'notes.txt') throw new Error('文件已存在')
        return { revision: 'r2', base: 'v1', files: [{ path: args?.path, size: 9 }, files[1]] }
      case 'deleteFile': return { revision: 'r3', base: 'v1', files: [files[0]] }
      default: throw new Error(action)
    }
  })
  app = createApp(TeamArtifacts, { project: 'orders', environment: 'qa', releases: ['v1'], release: 'v1', manage, api, request: vi.fn() }).use(i18n)
  app.mount(root)
  await vi.waitFor(() => expect(root.querySelector('textarea')).toBeTruthy())
  const save = () => root.querySelector<HTMLButtonElement>('.editor-toolbar button')!.click()
  const change = async (input: HTMLInputElement | HTMLTextAreaElement, value: string) => {
    input.value = value
    input.dispatchEvent(new Event('input'))
    await nextTick()
  }
  return { root, api, change, save }
}
it('opens SQL immediately and saves a move and the new content in one revision', async () => {
  const { root, api, change, save } = await mount()
  expect(api.mock.calls.map(call => call[0])).toEqual(['draft', 'releaseFiles', 'releaseFile'])
  await change(root.querySelector('.file-path input')!, 'mysql/V1__orders.sql')
  await change(root.querySelector('textarea')!, 'SELECT 2;')
  save()
  await vi.waitFor(() => expect(root.textContent).toContain('已在草稿中更名'))
  expect(api).toHaveBeenCalledWith('saveFile', expect.objectContaining({
    base: 'v1', revision: 'none', originalPath: 'V1__orders.sql', path: 'mysql/V1__orders.sql', text: 'SELECT 2;',
  }))
})
it('preserves edits on name conflicts and on cancellation, including a cancelled delete', async () => {
  const { root, api, change, save } = await mount()
  const path = root.querySelector<HTMLInputElement>('.file-path input')!
  await change(path, 'notes.txt')
  save()
  await vi.waitFor(() => expect(root.querySelector('[role=alert]')?.textContent).toContain('文件已存在'))
  const confirm = vi.fn(() => false)
  vi.stubGlobal('confirm', confirm)
  root.querySelector<HTMLButtonElement>('.file-select[title="notes.txt"]')!.click()
  root.querySelector<HTMLButtonElement>('.file-remove')!.click()
  expect(confirm).toHaveBeenCalledTimes(2)
  expect(path.value).toBe('notes.txt')
  expect(api.mock.calls.some(([action]) => action === 'deleteFile')).toBe(false)
})
it('reads published files without requesting drafts or displaying file mutations for a viewer', async () => {
  const { root, api } = await mount(false)
  expect(root.querySelector('textarea')!.readOnly).toBe(true)
  expect(root.querySelector('.file-toolbar button, .file-remove, .file-path input, .editor-toolbar button')).toBeNull()
  expect(api.mock.calls.map(call => call[0])).toEqual(['releaseFiles', 'releaseFile'])
})
it('places whole-release and draft actions next to the version selector and confirms the scope before removal', async () => {
  const { root, api } = await mount()
  const toolbar = root.querySelector('.file-toolbar')!
  expect(toolbar.closest('details')).toBeNull()
  expect(toolbar.textContent).toContain('从此版本建草稿')
  expect(toolbar.textContent).toContain('建立空草稿')
  const remove = Array.from(toolbar.querySelectorAll('button')).find(button => button.textContent?.includes('移除版本'))!
  const confirm = vi.fn(() => false)
  vi.stubGlobal('confirm', confirm)
  remove.click()
  expect(confirm).toHaveBeenCalledWith(expect.stringMatching(/orders\/qa.*v1/))
  expect(api.mock.calls.some(([action]) => action === 'removeRelease')).toBe(false)
  confirm.mockReturnValue(true)
  remove.click()
  await vi.waitFor(() => expect(api).toHaveBeenCalledWith('removeRelease', { project: 'orders', environment: 'qa', release: 'v1' }))
})
