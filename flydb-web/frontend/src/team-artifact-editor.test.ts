// @vitest-environment happy-dom
import { createApp, nextTick, type App } from 'vue'
import { afterEach, expect, it, vi } from 'vitest'
import TeamArtifacts from './components/TeamArtifacts.vue'
import { i18n } from './i18n'
import { downloadZip } from 'client-zip'

vi.mock('client-zip', () => ({ downloadZip: vi.fn(() => new Response('zip')) }))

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
  const request = vi.fn(async (_path: string, _init: RequestInit) => new Response(JSON.stringify({
    revision: 'r1', base: 'v1', files: [...files, { path: 'mysql/V1__orders.sql', size: 600000 }],
  })))
  app = createApp(TeamArtifacts, { project: 'orders', environment: 'qa', releases: ['v1'], release: 'v1', manage, api, request }).use(i18n)
  app.mount(root)
  await vi.waitFor(() => expect(root.querySelector('textarea')).toBeTruthy())
  const save = () => root.querySelector<HTMLButtonElement>('.editor-toolbar button')!.click()
  const change = async (input: HTMLInputElement | HTMLTextAreaElement, value: string) => {
    input.value = value
    input.dispatchEvent(new Event('input'))
    await nextTick()
  }
  return { root, api, change, save, request }
}
async function chooseFolder(root: HTMLElement, paths: string[]) {
  const input = root.querySelector<HTMLInputElement>('input[webkitdirectory]')!
  const files = paths.map(path => Object.defineProperty(new File(['SELECT 1;'], path.split('/').pop()!), 'webkitRelativePath', { value: path }))
  Object.defineProperty(input, 'files', { value: files, configurable: true })
  input.dispatchEvent(new Event('change'))
  await vi.waitFor(() => expect(document.querySelector('.sql-directory')).toBeTruthy())
  return document.querySelector<HTMLElement>('.sql-directory')!
}
it.each([false, true])('imports a folder once, preserving subpaths and replacing conflicts only by choice (%s)', async overwrite => {
  const { root, request } = await mount()
  const modal = await chooseFolder(root, ['release/V1__orders.sql', 'release/mysql/V1__orders.sql', 'release/中文/test.SQL', 'release/conf.txt'])
  expect(modal.textContent).toContain('跳过')
  expect(modal.textContent).toContain('中文/test.SQL')
  expect(modal.textContent).not.toContain('conf.txt')
  expect(request).not.toHaveBeenCalled()
  if (overwrite) modal.querySelector<HTMLInputElement>('[type=checkbox]')!.click()
  await nextTick()
  modal.querySelector<HTMLButtonElement>('.primary')!.click()
  await vi.waitFor(() => expect(request).toHaveBeenCalledTimes(1))
  const sent = vi.mocked(downloadZip).mock.lastCall![0] as { name: string }[]
  expect(sent.map(item => item.name).sort()).toEqual([...(overwrite ? ['V1__orders.sql'] : []), 'mysql/V1__orders.sql', '中文/test.SQL'])
  expect(request.mock.calls[0][0]).toBe('/team/importSql/orders/qa')
  expect(request.mock.calls[0][1].headers).toEqual({ 'Content-Type': 'application/zip', 'X-Flydb-Draft-Revision': 'none',
    'X-Flydb-Base': 'v1', ...(overwrite ? { 'X-Flydb-Overwrite': 'true' } : {}) })
})
it('keeps unsaved edits when the selected directory contains no SQL or the user cancels', async () => {
  const { root, request, change } = await mount()
  await change(root.querySelector('textarea')!, 'SELECT 42;')
  const modal = await chooseFolder(root, ['empty/notes.txt'])
  expect(modal.textContent).toContain('没有 .sql 文件')
  expect(modal.querySelector<HTMLButtonElement>('.primary')!.disabled).toBe(true)
  modal.querySelector<HTMLButtonElement>('.dialog-actions button')!.click()
  await nextTick()
  expect(root.querySelector('textarea')!.value).toBe('SELECT 42;')
  expect(request).not.toHaveBeenCalled()
})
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
  expect(root.querySelector('input[webkitdirectory]')).toBeNull()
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
