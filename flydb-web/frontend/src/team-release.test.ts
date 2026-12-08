// @vitest-environment happy-dom
import { createApp, nextTick, type App } from 'vue'
import { afterEach, expect, it, vi } from 'vitest'
import TeamApp from './TeamApp.vue'
import OnlineSettings from './components/OnlineSettings.vue'
import OnlineCreateEnvironment from './components/OnlineCreateEnvironment.vue'
import TeamMcpPanel from './components/TeamMcpPanel.vue'
import { i18n } from './i18n'

vi.mock('./components/SqlPreview.vue', () => ({
  default: { props: ['text'], template: '<pre>{{ text }}</pre>' },
}))

let app: App
afterEach(() => {
  app?.unmount()
  document.body.replaceChildren()
  history.replaceState(null, '', '/')
  vi.unstubAllGlobals()
})

it('keeps focus in both environment identifier inputs', async () => {
  const root = document.createElement('div')
  document.body.append(root)
  app = createApp(OnlineCreateEnvironment, { environments: [], api: vi.fn() }).use(i18n)
  app.mount(root)
  await vi.waitFor(() => expect(document.querySelector('.environment-dialog')).not.toBeNull())
  for (const placeholder of ['orders', 'uat']) {
    const field = document.querySelector<HTMLInputElement>(`.environment-dialog input[placeholder="${placeholder}"]`)!
    field.focus()
    expect(document.activeElement).toBe(field)
  }
})

it.each([
  { personalToken: true, endpoint: 'http://192.0.2.10:8822/mcp', allowHttp: true },
  { personalToken: false, endpoint: 'http://127.0.0.1:8822/mcp', allowHttp: false },
])('shows connection fields for $endpoint', async ({ personalToken, endpoint, allowHttp }) => {
  const methods: string[] = []
  const request = async (path: string, init: RequestInit) => {
    expect(path).toBe('/mcp')
    const rpc = JSON.parse(String(init.body))
    methods.push(rpc.method)
    const headers = new Headers(init.headers)
    expect(headers.get('Accept')).toContain('text/event-stream')
    if (rpc.method !== 'initialize') expect(headers.get('MCP-Protocol-Version')).toBe('2025-11-25')
    if (rpc.method === 'notifications/initialized') return new Response(null, { status: 202 })
    const result = rpc.method === 'initialize' ? { protocolVersion: '2025-11-25' } : { tools: [] }
    return Response.json({ jsonrpc: '2.0', id: rpc.id, result })
  }
  const root = document.createElement('div')
  document.body.append(root)
  app = createApp(TeamMcpPanel, { endpoint, personalToken, user: 'reader', request }).use(i18n)
  app.mount(root)
  await vi.waitFor(() => expect(root.querySelector('[role=status]')?.textContent).toMatch(/reader.*2025-11-25/))
  expect(methods).toEqual(['initialize', 'notifications/initialized', 'tools/list'])
  expect(root.querySelector('.client-switch [aria-pressed=true]')?.textContent).toContain('Streamable HTTP')
  expect(root.textContent?.includes('Authorization: Bearer')).toBe(personalToken)
  const server = { type: 'http', url: endpoint }
  const readSnippet = () => JSON.parse(root.querySelector('.snippet code')!.textContent!)
  expect(readSnippet()).toEqual({
    mcpServers: { flydb: {
      ...server,
      ...(personalToken && { headers: { Authorization: 'Bearer ${FLYDB_TEAM_TOKEN}' } }),
    } },
  })
  const vscode = Array.from(root.querySelectorAll<HTMLButtonElement>('.client-switch button'))
    .find(button => button.textContent?.trim() === 'VS Code')!
  vscode.click()
  await nextTick()
  expect(readSnippet().servers.flydb).toEqual({
    ...server,
    ...(personalToken && { headers: { Authorization: 'Bearer ${input:flydb-token}' } }),
  })
  Array.from(root.querySelectorAll<HTMLButtonElement>('.client-switch button'))
    .find(button => button.textContent?.trim() === 'CLI')!.click()
  await nextTick()
  expect(root.querySelector('.snippet code')?.textContent)
    .toContain('remote ' + (allowHttp ? '--allow-http ' : '') + 'catalog')
})

it.each([false, true])('opens a shared MCP preview when its environment is deleted (%s)', async deleted => {
  const task = {
    id: 'shared-preview',
    actor: 'publisher',
    project: 'orders',
    environment: 'qa',
    release: 'v2',
    status: 'SUCCEEDED',
    command: 'plan',
    target: 'jdbc:example:qa',
    plan: { id: 'plan-id', migrationCount: 1, statementCount: 1 },
    migrations: [{ script: 'V1__example.sql', statements: [{ lineNumber: 1, sql: 'SELECT 1' }] }],
  }
  const catalog = {
    user: 'reader',
    environments: [
      { project: 'orders', environment: 'dev', role: 'view', releases: ['v1'], config: 'default' },
      ...(!deleted ? [{ project: 'orders', environment: 'qa', role: 'view', releases: ['v1', 'v2'], config: 'default' }] : []),
    ],
  }
  vi.stubGlobal(
    'fetch',
    vi.fn(async (path: string) => {
      const data =
        path === '/team/catalog'
          ? catalog
          : path === '/team/task'
            ? task
            : path === '/team/settings'
              ? { config: 'default' }
              : { tasks: [] }
      return new Response(JSON.stringify(data))
    }),
  )
  history.replaceState(null, '', '/#task=shared-preview')
  const root = document.createElement('div')
  document.body.append(root)
  app = createApp(TeamApp).use(i18n)
  app.mount(root)
  await vi.waitFor(() => expect(root.textContent).toContain('jdbc:example:qa'))
  if (deleted) {
    expect(root.querySelector('.task-detail')?.textContent).toContain('orders/qa')
    expect(root.querySelector('.profile-heading')).toBeNull()
  } else {
    expect(root.querySelector('.profile-row[aria-current]')?.textContent).toContain('qa')
  }
  expect(root.textContent).toContain('V1__example.sql')
  await vi.waitFor(() => expect(root.textContent).toContain('SELECT 1'))
  expect(root.querySelector('input[type=checkbox]')).toBeNull()
  root.querySelector<HTMLButtonElement>('.profile-row')?.click()
  await nextTick()
  expect(root.textContent).not.toContain('jdbc:example:qa')
})


it.each([true, false])('keeps server-managed keys read-only and saves only modified overrides (%s)', async manage => {
  const save = vi.fn()
  const root = document.createElement('div')
  document.body.append(root)
  app = createApp(OnlineSettings, {
    snapshot: { revision: 'a', values: {}, effective: { 'flydb.url': 'jdbc:example:qa', 'flydb.table': 'db_history' },
      sources: { 'flydb.url': 'FILE', 'flydb.table': 'FILE' }, secretKeys: [] },
    knownKeys: ['flydb.url', 'flydb.table'], editableKeys: ['flydb.table'], defaults: {}, manage, busy: false, onSave: save,
  }).use(i18n)
  app.mount(root)
  expect(root.querySelector('input[aria-label="flydb.url"]')).toBeNull()
  const field = root.querySelector<HTMLInputElement>('input[aria-label="flydb.table"]')
  if (manage) {
    expect(field).toBeTruthy()
    field!.value = 'other_history'
    field!.dispatchEvent(new Event('input'))
    await nextTick()
    root.querySelector<HTMLButtonElement>('button.primary')!.click()
    expect(save).toHaveBeenCalledWith({ 'flydb.table': 'other_history' })
  } else {
    expect(field).toBeNull()
    expect(root.querySelector('button.primary')).toBeNull()
    expect(root.textContent).toContain('db_history')
  }
})

it('keeps a cross-environment history search when returning from a task', async () => {
  const task = { id: 'handoff', project: 'billing', environment: 'qa', actor: 'sam', client: 'MCP',
    command: 'migrate', release: 'v2', status: 'SUCCEEDED', verification: 'PASSED' }
  const catalog = { user: 'history-viewer', environments: [
    { project: 'billing', environment: 'qa', role: 'view', releases: ['v2'], config: 'default' },
  ] }
  vi.stubGlobal('fetch', vi.fn(async (path: string) => Response.json(
    path === '/team/catalog' ? catalog : path === '/team/task' ? task : path === '/team/settings'
      ? { config: 'default' } : { tasks: path === '/team/history' ? [task] : [] },
  )))
  history.replaceState(null, '', '/#allRuns')
  const root = document.createElement('div')
  document.body.append(root)
  app = createApp(TeamApp).use(i18n)
  app.mount(root)
  await vi.waitFor(() => expect(root.querySelector('.online-history .team-task-row')).toBeTruthy())
  const search = root.querySelector<HTMLInputElement>('.online-history input')!
  search.value = 'billing/qa'
  search.dispatchEvent(new Event('input'))
  await nextTick()
  await vi.waitFor(() => expect(root.querySelector('.online-history .team-task-row')).toBeTruthy())
  root.querySelector<HTMLButtonElement>('.online-history .team-task-row')!.click()
  await vi.waitFor(() => expect(root.querySelector('.run-panel')).toBeTruthy())
  root.querySelector<HTMLButtonElement>('.task-detail .text-button')!.click()
  await nextTick()
  expect(root.querySelector<HTMLInputElement>('.online-history input')!.value).toBe('billing/qa')
  expect(location.hash).toBe('#allRuns')
})
