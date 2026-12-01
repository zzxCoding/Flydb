// @vitest-environment happy-dom
import { afterEach, expect, it, vi } from 'vitest'
import { createApp, type App as VueApp } from 'vue'
import { createI18n } from 'vue-i18n'
import App from './App.vue'
import { en } from './i18n'

const fixture = vi.hoisted(() => ({ done: false, requested: [] as string[] }))
vi.mock('./api', () => ({ connect: vi.fn().mockResolvedValue(undefined), ApiError: class extends Error {}, api: vi.fn(async (path: string) => {
  if (path === '/bootstrap?compact=true') return {
    profiles: ['a', 'b', 'c'].map(id => ({ id, name: `Project ${id}`, configPath: `/tmp/${id}.conf` })),
    knownKeys: [],
    runs: [{ id: 'newer-check', profileId: 'a', command: 'validate', status: 'SUCCEEDED', releaseDirectory: '/tmp/release-42' }],
    latestMigrations: {
      a: { id: 'old-a', status: fixture.done ? 'SUCCEEDED' : 'RUNNING', startedAt: '2026-11-30T00:00:00Z' },
      b: { id: 'old-b', status: fixture.done ? 'UNKNOWN' : 'RUNNING', startedAt: '2026-11-30T00:00:00Z' },
    },
  }
  if (path.endsWith('/config')) return { values: {}, effective: {}, sources: {}, secretKeys: [] }
  if (path === '/runs/old-a') {
    fixture.requested.push(path)
    return { id: 'old-a', profileName: 'Project a', command: 'migrate', status: 'SUCCEEDED',
      releaseDirectory: '/tmp/release-41', verification: 'NOT_RUN' }
  }
  throw new Error(path)
}) }))
let app: VueApp
afterEach(() => { app?.unmount(); document.body.replaceChildren(); vi.useRealTimers() })

it('shows background migrations per profile, persists after remount, and opens their exact reports', async () => {
  vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
  fixture.done = false; fixture.requested.length = 0; localStorage.clear()
  localStorage.setItem('flydb.selected', 'c')
  const root = document.createElement('div'); document.body.append(root)
  const mount = () => {
    app = createApp(App).use(createI18n({ legacy: false, locale: 'en', messages: { en } }))
    app.mount(root)
  }
  const indicator = (id: string) => Array.from(root.querySelectorAll<HTMLButtonElement>('.profile-migration'))
    .find(button => button.getAttribute('aria-label')?.startsWith(`Open last migration for Project ${id}:`))
  const state = (id: string) => indicator(id)?.querySelector('.status')?.getAttribute('data-state')
  mount()
  await vi.waitFor(() => expect(state('a')).toBe('RUNNING'))
  expect(state('b')).toBe('RUNNING')
  expect(indicator('c')).toBeUndefined()
  expect(root.querySelector('.profile-heading h1')?.textContent).toBe('Project c')
  fixture.done = true
  await vi.advanceTimersByTimeAsync(5000)
  await vi.waitFor(() => expect(state('a')).toBe('SUCCEEDED'))
  expect(state('b')).toBe('UNKNOWN')
  app.unmount()
  mount()
  await vi.waitFor(() => expect(state('a')).toBe('SUCCEEDED'))
  expect(state('b')).toBe('UNKNOWN')
  indicator('a')!.click()
  await vi.waitFor(() => expect(document.querySelector('.run-panel')?.textContent).toContain('/tmp/release-41'))
  expect(document.querySelector('.run-panel')?.textContent).not.toContain('/tmp/release-42')
  expect(document.querySelector('.run-outcomes [data-state="NOT_RUN"]')).not.toBeNull()
  expect(fixture.requested).toEqual(['/runs/old-a'])
  expect(root.querySelector('.profile-heading h1')?.textContent).toBe('Project c')
})
