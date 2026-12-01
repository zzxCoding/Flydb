# 在线服务版（0.3.10）

在能连接目标数据库的服务器上运行 `flydb serve`。浏览器和 MCP 客户端通过同一个服务提交或查询任务。个人版在本机使用 `flydb web`。需要组织审批时，可由团队现有的发布平台处理。

## 启动服务

从空白开始时，执行机只需准备发行包、JDBC 驱动和账号清单。下面这份最小 `team.json` 允许维护人员首次登录后从网页新建项目和环境。

```json
{
  "users": {
    "admin": {"tokenEnv": "TEAM_ADMIN_KEY", "manageUsers": true, "editConfigFiles": true, "grants": {}}
  },
  "projects": {}
}
```

### 用部署清单预先登记环境

1. 在执行机准备 CLI 发行包、JDBC 驱动、可用的环境配置文件和凭据引用。服务账号需要读取这些文件。管理员可在 Web 上传脚本制品，CI 也可将制品放到执行机可读的目录。
2. 如果已有版本包，将完整迁移目录的内容打为 ZIP，保留版本化文件名及子目录。包含历史上已应用的脚本，以便 Flydb 校验历史。用 `shasum -a 256 releases/v2.zip`（Linux 可用 `sha256sum`）取得摘要。
   准备从 Web 上传的团队可以省略清单中的 `releases`，首次登录后再创建版本。
3. 在服务器创建如下 `team.json`。把摘要换成实际的 64 位小写十六进制值。路径相对于清单文件。示例中项目、环境、发布版本和配置别名可自由命名。

```json
{
  "publicOrigin": "https://flydb.example.internal",
  "users": {
    "qa-reader": {"tokenEnv": "TEAM_READER_KEY", "grants": {"orders/qa": "view"}},
    "release-bot": {"tokenEnv": "TEAM_RELEASE_KEY", "grants": {"orders/qa": "execute"}},
    "qa-admin": {"tokenEnv": "TEAM_ADMIN_KEY", "manageUsers": true, "grants": {"orders/qa": "manage"}}
  },
  "projects": {
    "orders": {
      "releases": {
        "v2": {"archive": "releases/v2.zip", "sha256": "<发布 ZIP 的 SHA-256>"}
      },
      "environments": {
        "qa": {
          "workingDirectory": "orders",
          "configs": {"default": "deploy/qa.conf", "next": "deploy/qa-next.conf"}
        }
      }
    }
  }
}
```

### 登录工作台

由凭据管理器向服务进程注入每个账号独立的随机访问密钥（至少 32 个字符）。这些密钥用于访问 Flydb。数据库密码继续由所选 `.conf` 的环境引用或密码文件提供。省略环境的 `driversDirectory` 时使用发行包的 `drivers/`。

```sh
bin/flydb serve --catalog /srv/flydb/team.json --state-dir /srv/flydb/team-state --port 8822
```

在服务器本机打开 `http://127.0.0.1:8822/`，点击「首次使用？注册账号」，自行设置账号与密码。注册成功后直接进入工作台，新账号的环境列表为空。管理员点击侧栏底部居中的账号名，打开「账号管理」，选择该账号，给所需环境分配只读、可执行或环境管理员权限。授权副本沿用其权限来源环境的设置。执行记录用 `@账号名` 标记自注册身份。

账号管理权限由部署清单的 `manageUsers: true` 明确指定。升级已有部署时，为负责管理账号的人设置此项并重启。清单中已有个人凭据的成员首次在注册页填写原账号与自选密码，再使用原凭据验证归属，即可用密码登录并沿用原执行记录与权限。只有网关身份的成员继续从公司统一入口进入。

同一浏览器刷新或打开新标签页会恢复登录。默认会话最长 12 小时；在自己的设备上可勾选「保持登录 7 天」。退出登录或服务重启后需重新登录。密码以每个账号独立加盐的 PBKDF2-HMAC-SHA256 校验值保存。请将服务状态目录中的 `accounts.json` 随权限、版本和历史一起备份。

远程使用时将配置的 HTTPS 源反向代理到这个回环端口，传递原 Host 或使用上游回环 Host。服务接受与清单相符的浏览器 Origin。执行机防火墙和代理访问策略由内网维护者配置。每个状态目录仅可运行一个服务实例。

已有内网身份入口时，可在清单顶层填写 `gatewayTokenEnv`，指向**独立于个人密钥**的网关密钥。网关先认证用户，丢弃客户端传入的 `X-Flydb-User`、`X-Flydb-Gateway`，再分别设置受信账号 ID 和网关密钥。通过网关使用的账号可省略 `tokenEnv`。工作台自动读取网关身份。项目与环境的授权始终由 Flydb 校验。使用个人 Bearer 时，网关应透传 Authorization。

### 为 Agent 或流水线创建访问凭据

1. 用账号密码登录，点击侧栏底部居中的账号名，选择「我的访问凭据」，或在「Agent / MCP / CLI 接入」点「管理访问凭据」。
2. 按用途命名并点「创建凭据」，例如「订单测试发布流水线」。完整值只在创建后显示一次。将它保存到客户端的密钥管理器，用作 `FLYDB_TEAM_TOKEN` 或 MCP 的 Bearer 凭据。
3. 轮换时先创建新凭据，更新客户端并确认能读取环境列表，再在同一页面撤销旧凭据。每份凭据使用所属账号当前的权限。停用账号会结束该账号的浏览器会话，并撤销它在网页上创建的全部凭据。

已设置登录密码的账号可在同一页撤销「原部署凭据」。服务记住被撤销值的指纹，原值在重启后仍然失效。运维者通过部署环境变量换入全新密钥后可恢复该入口。仅使用身份网关的账号沿用网关接入。

## 从网页新建环境

1. 在左栏「项目与环境」旁点「新建环境」。如果已有能管理的环境，默认打开「复制已有配置」，选中当前环境正在使用的连接别名。可切换到其他已登记的环境、连接别名或「从空白创建」。选择已有项目或「新建项目…」，填写环境标识，例如 `uat`。已有项目还需选择一个自己能管理的环境，新环境跟随它的访问权限。创建新项目时，初始只有创建人可见；部署者随后可在其他人的 `grants` 中为该项目的首个环境分配角色。
2. 选择数据库类型，填写 Flydb **服务器**能访问的主机、端口、数据库名和用户名，也可切换到完整 JDBC 地址。数据库密码支持直接输入或引用服务进程中已有的环境变量。直接输入的密码保存在受限的独立文件中，生成的配置只包含相对文件引用。
3. 复制时只填差异。例如保留主机、端口和凭据，只换库名。默认生成独立副本；勾选「跟随源配置文件」会生成引用源文件的配置，之后源文件的变更影响未覆盖项。原来的导入、驱动目录、占位符和密码文件引用继续生效。源环境的在线发布覆盖值取创建时的快照。展开「查看和调整发布配置」可搜索键名、查看来源和说明、修改本环境的覆盖项或已有 SQL 占位符。底部显示改动项数。版本文件和任务历史从空白开始。
4. 点「创建环境」后进入新环境的「连接与配置」。每个新环境拥有独立的 `flydb.conf`、空的版本列表和执行历史。可在此打开原文件核对连接，再到「版本文件」上传第一份 ZIP 或在线编写 SQL。创建过程只写入服务状态目录，数据库写入从预演后的确认执行开始。

新建需要账号具备 `"editConfigFiles": true`。同一项目内，被选为权限来源的环境还要求 `manage`。新环境和凭据随 `--state-dir` 一起备份。Web 接口是 `POST /team/createEnvironment`，参数为 `project`、`environment`、`url` 及可选的 `user`、`password` 或 `passwordEnv`。已有项目还需 `accessFrom`（同项目的环境标识）。复制时用 `environmentTemplate` 传入来源的 `project`、`environment` 与 `config` 读取脱敏快照。创建请求的 `template` 指定这三个标识、快照的 `revision` 与可选的 `inherit`。只需提交要变更的连接字段，发布参数及占位符差异放入 `optionEdits`。来源已变更时会收到 409。成功后，获授权的同事在 Web 与 MCP 环境列表中都能看到它。

## 复制项目与整理环境

选中一个环境，在页面标题右侧点「复制环境」。填写新环境标识，选择已登记的连接配置。需要整套开发、测试等环境时点「复制项目」，确认列表后一次建立新项目。成功后会打开副本的「连接与配置」，可以核对数据库目标、调整发布参数。复制环境需要该环境的管理权限，复制整个项目需要源项目所有环境的管理权限。

副本复用原环境的服务器连接和实时权限。指向同一连接时，两个环境看到同一个数据库。各配置别名的在线覆盖值和已发布版本按复制时的状态带入；后续修改配置、编辑草稿、发布版本和执行历史均分别保存在各自环境内。复制不会创建数据库、生成新凭据或复制未发布的草稿。副本信息随服务状态目录备份。

左栏可新建、重命名、排序和删除分组。拖动环境或点击环境行的文件夹按钮移动归属。删除分组会把其中的环境移到「未分组」。这些整理操作随账号保存在服务端，环境所属项目和同事视图不受影响。浏览器为每个账号记住上次选择的环境和折叠状态。

「全部执行记录」可按项目、环境、版本、发起人、来源或任务编号搜索该账号有权查看的所有历史。每页 25 条，可翻阅较早记录。打开任务后能查看执行和核验、复制链接，并返回原来的历史入口。

## Web 发布

### 准备版本文件

进入项目与环境的「版本文件」即可看到文件列表，页面自动打开第一个可以在线读取的 SQL。管理员可直接编辑，只读账号可浏览已发布内容。存在基于当前版本的草稿时，页面会接着打开草稿，可通过版本选择框查看原版。

1. 从左侧点选文件，在右侧编辑 SQL 或修改「文件名或相对路径」。例如把 `V2__add_index.sql` 改为 `mysql/V2__add_index.sql` 即可移动到子目录。选择「保存到草稿」会一起保存文件名和内容。只改名会保留原始字节，同名文件会提示冲突。首次保存自动从当前版本建立环境共享草稿。
2. 「新建 SQL」后可填写变更说明并点「生成文件名」，或直接填写完整相对路径。自动命名沿用 `flydb new` 的规则，支持指定版本和子目录，生成的名称可在保存前修改。「导入 SQL」「上传版本 ZIP」都在同一页。单个在线编辑的 SQL 上限为 512 KiB，读取和保存使用环境配置的脚本编码。其他文件也能改名或移除。ZIP 和解包后的总大小分别限制为 512 MiB，最多 20,000 个条目。
3. 点文件旁的删除按钮，核对路径后仅从草稿移除。环境已有其他来源的草稿时，替换前会再次核对。别人先保存时，过期修改会收到冲突提示，当前输入可复制出来再重新加载。已执行过的迁移脚本应保留原名与内容，方便后续校验历史。
4. 在「新版本名」输入未使用的名字，点击「发布为新版本」。旧版仍可查看。新版本随后可在「迁移」或 MCP 中预演，按原流程确认数据库执行。
5. 要移除整份发布包，在页面顶部的版本选择框选中版本，点旁边的「移除版本」，核对环境和版本名后确认。同一位置也可以「从此版本建草稿」或「建立空草稿」。在草稿中，顶部可直接发布新版本。

移除版本仅对所选环境生效。此环境不能再用它发起任务，之前生成但尚未提交的预演也会失效。已提交的任务继续运行，执行记录、核验结果和共享草稿保留。服务器保留制品供已有引用使用，同环境再次发布需换一个版本名。管理权限账号也可使用 `bin/flydb remote --scope orders/qa remove-release v2 --confirm`。

上传、编辑和发布只需要当前环境的管理权限。已发布版本对同环境的全部角色可读，可以查看文件、SQL 内容和 SHA-256。通过网页发布的版本也会显示发布人和发布时间。通过清单登记的版本适用于项目内各环境，Web 发布的版本属于所选环境。每种方式取得的版本均由摘要固定。执行机首次读取清单制品时验证摘要，已缓存的制品可在原挂载下线后继续使用。

| 环境角色 | Web 可用操作 |
|---|---|
| `view` | 查看制品与 SQL、查配置及来源、刷新状态、校验、预演和查看环境任务与核验结果 |
| `execute` | 上述操作，并可确认执行自己的预演 |
| `manage` | 上述操作，以及上传、编辑草稿、发布版本、切换连接配置、编辑环境发布参数和执行高级维护 |

### 连接与配置

选择环境后打开「连接与配置」，按键名或用途搜索。每项列出填写说明、当前生效值、值的来源以及本环境的覆盖值。「优先核对」汇总会影响发布的开关。服务器管理连接、凭据和驱动，脚本目录取自本次选择的发布制品。

管理员可一次保存多项修改，例如脚本编码、版本范围、命名、路径过滤、批次大小。覆盖值按项目、环境和连接配置名分别保存，优先于服务器的文件和环境变量。移除覆盖后恢复继承。新任务读取最新值，旧计划对应的配置发生变更后需要重新预演。两个人同时编辑时，后保存的一方会收到冲突提示，可以保留自己的修改再重新加载。备份服务的 `--state-dir` 时应包含环境配置、草稿、版本包和任务记录，并限制备份的读取权限。

#### 编辑服务器登记的原始 .conf

在「连接与配置」选择连接别名，点「编辑原始 .conf」。编辑器打开该别名登记的 UTF-8 Properties 文件，显示实际文件名和直接引用它的环境及别名。可以直接改 JDBC 地址、用户名、注释或凭据引用，按「保存原文件」或 Ctrl/⌘ S 写回磁盘。服务从原文件重新加载配置，环境覆盖项仍优先生效。其他文件通过 `flydb.config-import` 间接继承它时，也会读到新值。

部署者在 `team.json` 的维护人员账号下设置布尔值 `"editConfigFiles": true`，重启服务后生效。此项默认为关闭。只授予可信任维护执行机连接文件的人，他们能查看原文中已有的明文凭据，也能改变数据库目标、驱动及导入配置。此账号还需拥有直接引用该文件的全部环境的 `manage` 权限，包括通过另一个别名引用的环境。普通账号可以继续查看脱敏配置。

保存前检查 Properties 语法、Flydb 配置值和导入链。其他人先改了文件时，页面保留草稿，点「核对外部修改」可对照磁盘版本，选择采用它或保留自己的文本继续编辑。切换连接后需要重新打开对应原文件。打开、编辑或保存原文件均不连接数据库。

### 高级操作

选择发布版本后点「校验发布版本」，可核对历史与制品并解析待执行的 SQL。管理员可预览撤销 SQL 并确认执行，也可按需登记存量库基线、修复历史或清空数据库。维护操作先显示实际数据库目标、数据库账号、历史表及版本。核对后五分钟内由本人确认。清空将删除当前 schema 中的对象和数据，默认由服务器配置禁止。显式允许清空的环境还需要勾选确认并输入 `CLEAN`。操作进入同一份执行记录，可按任务编号查看结果和写入后的核验。

共享预演强制执行内建迁移校验，只读取数据库，跳过项目的 validate 回调。共享执行使用相同的内建校验。执行后的核验会调用项目配置的 validate 回调。在线服务版只加载执行机上已有的驱动。

预演会显示实际数据库目标、脚本数、语句数、计划 ID 与制品摘要。确认后获得执行任务编号，关闭浏览器或 MCP 客户端后可从另一位有该环境权限的同事账号继续查看。运行成功与执行后核验分别显示。进程异常终止留下的非终态记录标为 UNKNOWN，需要核对数据库现场。

## 用 CLI 从执行机或 CI 发布

CI 只需安装 0.3.10 发行包并能访问服务。由 CI 密钥管理器设置 `FLYDB_TEAM_TOKEN` 为发布账号的个人访问凭据。工作台「Agent / MCP / CLI 接入」的 CLI 标签可复制当前服务、项目和环境。以下示例使用 `jq` 读取 CLI 的单行 JSON。

```bash
set -eu
export FLYDB_SERVER_URL=https://flydb.example.internal
export FLYDB_REMOTE_SCOPE=orders/qa
bin/flydb --json remote catalog
revision=$(bin/flydb --json remote upload release.zip | jq -er '.remote.revision')
bin/flydb --json remote publish v3 --revision "$revision"
bin/flydb --json remote validate v3
bin/flydb --json remote preview v3 > preview.json
jq '.remote | {target,artifactSha256,plan,reference}' preview.json
```

也可以从 CLI 按同样规则建立环境。下面从 `orders/dev/default` 复制连接配置到 `orders/uat`，沿用 dev 的人员权限，仅修改数据库地址。省略 `--jdbc-url` 会沿用源地址。

```bash
bin/flydb remote --scope orders/uat create-environment --from orders/dev/default --access-from dev --jdbc-url jdbc:mysql://db.internal/orders_uat
```

在流水线已有的放行步骤核对目标、制品摘要和计划后，用同一账号提交并等待结果。服务器接受执行后，CLI 可断开；重新运行 `wait` 只查询原任务。

```bash
reference=$(jq -er '.remote.reference' preview.json)
task=$(bin/flydb --json remote apply "$reference" --confirm | jq -er '.remote.id')
bin/flydb --json remote wait "$task" --timeout 900
```

已有草稿时 `upload` 默认返回冲突。先用 `remote draft` 核对当前作者、基版、文件和修订号，确定要替换后再传 `--revision`。也可用 `remote settings` 读取脱敏后的连接和发布配置，用 `remote tasks` 或 `remote task 编号` 查执行记录。任务的来源显示为 CLI。

## 远程 MCP

在工作台左侧打开「Agent / MCP / CLI 接入」，复制服务地址。在 MCP 客户端添加远程服务器，传输类型选择 **Streamable HTTP**，URL 填入刚复制的完整地址（含 `/mcp`）。使用个人凭据时，选择 **Bearer Token** 并填写自己的 Flydb 凭据。只有自定义请求头输入框的客户端可填写 `Authorization: Bearer <个人访问凭据>`。使用团队身份网关的账号通过已认证的网关连接。

页面用当前账号实际完成握手和工具发现，展示该账号可调用的工具。也可切换到 Codex 或 VS Code 标签复制专用配置。Codex 使用环境变量引用个人密钥，VS Code 首次连接时提示输入。[VS Code 配置参考](https://code.visualstudio.com/docs/agents/reference/mcp-configuration)

需要 JSON 时，在「Streamable HTTP」标签点「复制 JSON」。以 Claude Code 为例，将配置合并到项目根目录的 `.mcp.json`，在启动客户端的环境中将 `FLYDB_TEAM_TOKEN` 设为自己的 Flydb 访问凭据。页面会填入当前服务地址，使用团队网关凭据的账号会得到省略 `headers` 的配置。[Claude Code 项目配置与变量展开](https://code.claude.com/docs/en/mcp#environment-variable-expansion-in-mcpjson)

```json
{
  "mcpServers": {
    "flydb": {
      "type": "http",
      "url": "https://flydb.example.internal/mcp",
      "headers": {
        "Authorization": "Bearer ${FLYDB_TEAM_TOKEN}"
      }
    }
  }
}
```

使用支持 Streamable HTTP 的 MCP 客户端连接 `https://flydb.example.internal/mcp`，由宿主注入个人 `Authorization: Bearer …` 或通过已认证的团队网关。此入口支持 2025-11-25 版协议，部署不需要启动 Node 适配器。命令行配套的 stdio Adapter 继续用于本机文件工作流。

本机直连地址为 `http://127.0.0.1:<服务端口>/mcp`。此实现采用无会话模式，POST 请求返回 JSON，已接受的通知返回 202。客户端尝试用 GET 打开独立 SSE 流时会收到 405。长任务通过 `flydb_task` 查询进度和结果。[Streamable HTTP 传输规范](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports#streamable-http)

| 工具 | 参数 | 返回 |
|---|---|---|
| `flydb_catalog` | 无 | 当前账号可见的环境、角色和发布版本 |
| `flydb_preview` | `project, environment, release` | 预演记录、脱敏目标、计划摘要和确认引用。超过 30 秒先返回运行中的任务编号 |
| `flydb_task` | `taskId` | 状态、实际进度、完整计划或核验结果 |
| `flydb_apply` | 成功预演的 `reference`、布尔值 `confirmed: true` | 该预演唯一的执行任务。仅具有执行权限的预演发起者可提交 |
| `flydb_tasks` | `project, environment` | 该环境最近 50 条任务 |

原文由 Web 的 `configFile` 按项目、环境与当前连接别名 `expectedConfig` 读取。`saveConfigFile` 另接收原文版本 `revision` 与完整 `content`。文件路径由服务端解析。这两个操作仅在明确打开或保存原文时使用。

Web 使用同名动作的 JSON 接口 `POST /team/<动作>`（例如 `/team/preview`），另有管理员的 `/team/configure`，入参为 project、environment、config 和 expectedConfig。用 `settings` 读取配置快照，管理员用 `saveSettings` 提交快照版本和变动的键（null 表示恢复继承）。配置发生并发变化时返回 409。Web 的 `validate` 执行发布校验，`undoPreview` 和 `undoApply` 对应撤销预演及确认。管理员通过 `prepareMaintenance` 核对目标，再以返回的确认编号调用 `runMaintenance`；同一确认编号重试会取回同一个任务。客户端使用项目、环境和版本标识，服务器解析文件路径及数据库连接。

制品界面通过 `releaseFiles`、`releaseFile` 读取文件清单和 SQL，通过 `draft`、`beginDraft`、`draftFile`、`saveFile`、`deleteFile` 与 `publish` 管理当前环境的共享草稿。`POST /team/removeRelease` 接受 `project`、`environment`、`release`，需要该环境的管理权限。重复移除同一版本返回相同结果。上传使用 `POST /team/upload/<project>/<environment>`，请求正文为 ZIP，类型为 `application/zip`，请求头 `X-Flydb-Draft-Revision` 为读取到的草稿修订号，空草稿使用 `none`。草稿写入需要当前修订号，过期返回 409。

外部平台可用自己的受限服务身份预演并保存目标、制品 SHA-256、计划摘要与引用。外部流程满足放行条件后，再以同一身份确认该引用。重试同一引用会取回原执行编号，服务重启后也可查询已提交任务。未提交的确认引用随服务重启失效，并沿用工作台 30 分钟有效期。收到计划变化或过期提示时，重新核对新预演。

文件操作使用当前草稿的 `revision`。首次保存或删除时可附 `base`（版本名或空字符串）以同时建立草稿。已有草稿时，替换还需传 `replaceDraft: true`。`saveFile` 的 `path` 为目标路径，改名时附 `originalPath`。纯改名可省略 `text`，也可同时提交 SQL 内容。

工作台调用 `duplicateProject` 或 `duplicateEnvironment` 时传入源 `project`、`environment` 和新标识 `name`；后者可附已登记的 `config`。返回新环境坐标。`organize` 接受从目录读取的 `groupRevision` 作为 `revision`，过期后需重新加载目录。`history` 支持可选环境坐标、搜索词 `search` 和上一页返回的游标（以 `before` 传入）。`suggestScript` 根据当前草稿或指定版本内的文件名返回建议，不产生草稿写入。
