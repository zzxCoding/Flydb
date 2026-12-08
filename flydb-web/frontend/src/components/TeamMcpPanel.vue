<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import CopyAction from './CopyAction.vue'
import Icon from './Icon.vue'

interface Tool {
  name: string
  description: string
  annotations?: { readOnlyHint?: boolean }
  inputSchema: { required?: string[] }
}
const props = defineProps<{
  endpoint: string
  scope?: string
  release?: string
  personalToken: boolean
  user: string
  request: (path: string, init: RequestInit) => Promise<Response>
}>()
const { locale } = useI18n()
defineEmits<{ tokens: [] }>()
const tr = (zh: string, en: string) => (locale.value === 'en' ? en : zh)
const client = ref('Streamable HTTP'),
  checking = ref(false),
  error = ref(''),
  version = ref(''),
  tools = ref<Tool[]>([])
const address = computed(() => new URL(props.endpoint))
const local = computed(() => ['127.0.0.1', 'localhost', '[::1]'].includes(address.value.hostname))
const snippet = computed(() => {
  if (client.value === 'CLI') {
    const lines = ['export FLYDB_SERVER_URL=' + address.value.origin]
    const remote = address.value.protocol === 'http:' && !local.value
      ? 'bin/flydb --json remote --allow-http'
      : 'bin/flydb --json remote'
    if (props.scope) lines.push('export FLYDB_REMOTE_SCOPE=' + props.scope)
    lines.push(remote + ' catalog')
    if (props.scope && props.release) lines.push(remote + ' preview ' + props.release)
    return lines.join('\n')
  }
  if (client.value === 'Codex')
    return (
      'codex mcp add flydb --url ' +
      props.endpoint +
      (props.personalToken ? ' --bearer-token-env-var FLYDB_TEAM_TOKEN' : '')
    )
  const server = {
    type: 'http',
    url: props.endpoint,
    ...(props.personalToken && {
      headers: {
        Authorization: client.value === 'VS Code' ? 'Bearer ${input:flydb-token}' : 'Bearer ${FLYDB_TEAM_TOKEN}',
      },
    }),
  }
  if (client.value === 'Streamable HTTP') return JSON.stringify({ mcpServers: { flydb: server } }, null, 2)
  const inputs = [
    {
      id: 'flydb-token',
      type: 'promptString',
      description: tr('Flydb 个人访问凭据', 'Flydb personal access token'),
      password: true,
    },
  ]
  return JSON.stringify({ servers: { flydb: server }, ...(props.personalToken && { inputs }) }, null, 2)
})
async function check() {
  if (checking.value) return
  checking.value = true
  error.value = ''
  tools.value = []
  version.value = ''
  let requestId = 0
  async function rpc(method: string, params?: object, notification = false) {
    const id = ++requestId
    const response = await props.request('/mcp', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Accept: 'application/json, text/event-stream',
        ...(method !== 'initialize' && { 'MCP-Protocol-Version': version.value }),
      },
      body: JSON.stringify({ jsonrpc: '2.0', ...(!notification && { id }), method, params }),
    })
    if (!response.ok) throw new Error('HTTP ' + response.status)
    if (notification) return
    const result = await response.json()
    if (result.error || result.id !== id || !result.result)
      throw new Error(result.error?.message || tr('服务响应无效', 'Invalid server response'))
    return result.result
  }
  try {
    const hello = await rpc('initialize', {
      protocolVersion: '2025-11-25',
      clientInfo: { name: 'flydb-workbench', version: '1' },
      capabilities: {},
    })
    version.value = hello.protocolVersion
    await rpc('notifications/initialized', undefined, true)
    const list = await rpc('tools/list')
    tools.value = list.tools
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    checking.value = false
  }
}
onMounted(check)
</script>
<template>
  <section class="mcp-panel">
    <div class="section-heading">
      <div>
        <h2>{{ tr('远程 MCP 接入', 'Remote MCP connection') }}</h2>
        <p class="muted">
          {{
            tr(
              '让 Agent 使用服务器上的制品、连接和任务记录。',
              'Connect your agent to the releases, connections and tasks on the team server.',
            )
          }}
        </p>
      </div>
      <button v-if="personalToken" class="button compact" @click="$emit('tokens')">{{ tr('管理访问凭据','Manage access tokens') }}</button>
    </div>
    <div class="mcp-endpoint">
      <div>
        <span class="field-label">{{ tr('服务地址', 'Server URL') }} · Streamable HTTP</span
        ><code>{{ endpoint }}</code>
      </div>
      <CopyAction :label="tr('复制地址', 'Copy URL')" :text="endpoint" />
    </div>
    <p v-if="local" class="muted small">
      {{
        tr(
          '这个地址供同机客户端使用。其他机器上的 Agent 需要服务器的内网直连地址或 HTTPS 地址。',
          'This address works on this machine. Agents on other hosts need the server’s LAN address or HTTPS endpoint.',
        )
      }}
    </p>
    <section class="team-section">
      <div class="section-heading">
        <h3>{{ tr('客户端配置', 'Client setup') }}</h3>
        <div class="client-switch">
          <button
            v-for="name in ['Streamable HTTP', 'Codex', 'VS Code', 'CLI']"
            :key="name"
            :aria-pressed="client === name"
            @click="client = name"
          >
            {{ name }}
          </button>
        </div>
      </div>
      <template v-if="client === 'Streamable HTTP'">
        <h4>{{ tr('JSON 接入', 'JSON setup') }}</h4>
        <p class="muted">
          {{ tr('以 Claude Code 为例，将以下配置合并到项目根目录的 .mcp.json。', 'For Claude Code, merge this configuration into .mcp.json at the project root.') }}
          {{ personalToken
            ? tr('启动客户端前，将环境变量 FLYDB_TEAM_TOKEN 设为自己的 Flydb 个人访问凭据。', 'Before starting the client, set FLYDB_TEAM_TOKEN to your personal Flydb access token.')
            : tr('从已认证的团队网关连接。', 'Connect through your authenticated team gateway.') }}
        </p>
      </template>
      <p v-else-if="client === 'CLI'" class="muted">{{ tr('在执行机或 CI 安装 Flydb CLI 发行包，由密钥管理器注入服务账号的 FLYDB_TEAM_TOKEN。以下命令只查询和预演。','Install the Flydb CLI on your runner and inject FLYDB_TEAM_TOKEN from its secret store. These commands only read and preview.') }}</p>
      <p v-else-if="client === 'Codex'" class="muted">
        {{
          personalToken
            ? tr(
                '将个人访问凭据设为 Codex 进程的环境变量 FLYDB_TEAM_TOKEN，再在终端运行下面的命令。',
                'Set FLYDB_TEAM_TOKEN in the Codex process environment to your personal access token, then run this command.',
              )
            : tr(
                '从能通过团队身份网关的环境运行下面的命令。',
                'Run the command in an environment authenticated by the team gateway.',
              )
        }}
      </p>
      <p v-else class="muted">
        {{
          personalToken
            ? tr(
                '将配置合并到 .vscode/mcp.json，首次启动这个服务时输入个人访问凭据。',
                'Merge this into .vscode/mcp.json. Enter your token when VS Code first starts this server.',
              )
            : tr(
                '将配置合并到 .vscode/mcp.json，并从已认证的团队网关连接。',
                'Merge this into .vscode/mcp.json and connect through your authenticated gateway.',
              )
        }}
      </p>
      <pre class="snippet"><code>{{ snippet }}</code></pre>
      <CopyAction :label="client === 'Streamable HTTP' ? tr('复制 JSON', 'Copy JSON') : tr('复制配置', 'Copy configuration')" :text="snippet" />
      <dl v-if="client === 'Streamable HTTP'" class="team-facts">
        <dt>{{ tr('传输类型', 'Transport') }}</dt><dd>Streamable HTTP</dd>
        <dt>{{ tr('认证方式', 'Authentication') }}</dt>
        <dd>{{ personalToken ? tr('Bearer Token，填写自己的 Flydb 个人访问凭据。', 'Bearer Token. Enter your personal Flydb access token.') : tr('团队身份网关', 'Team identity gateway') }}</dd>
        <template v-if="personalToken">
          <dt>{{ tr('使用自定义请求头时', 'For clients with custom headers') }}</dt>
          <dd><code>Authorization: Bearer &lt;{{ tr('个人访问凭据', 'your access token') }}&gt;</code></dd>
        </template>
      </dl>
    </section>
    <section class="team-section">
      <div class="section-heading">
        <h3>
          {{ tr('当前账号的工具', 'Tools for this account') }}
          <span v-if="tools.length" class="tab-count">{{ tools.length }}</span>
        </h3>
        <button class="button compact" :disabled="checking" @click="check">
          <Icon name="refresh" :size="15" />{{ tr('测试连接', 'Test connection') }}
        </button>
      </div>
      <p role="status" :class="error ? 'notice error' : 'muted small'">
        {{
          checking
            ? tr('正在握手并读取工具…', 'Connecting and listing tools…')
            : error || user + ' · ' + tr('已连接', 'Connected') + ' · ' + version
        }}
      </p>
      <ul v-if="tools.length" class="mcp-tools">
        <li v-for="tool in tools" :key="tool.name">
          <div>
            <code>{{ tool.name }}</code
            ><small>{{ tool.inputSchema.required?.join(' · ') }}</small>
          </div>
          <span>{{ tool.description }}</span
          ><span class="role-pill">{{
            tool.annotations?.readOnlyHint ? tr('只读', 'Read') : tr('执行迁移', 'Execute')
          }}</span>
        </li>
      </ul>
    </section>
  </section>
</template>
