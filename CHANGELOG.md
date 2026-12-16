# Changelog

Flydb 的重要变更记录在本文件中。版本遵循语义化版本；正式发行包与发布说明见
[GitHub Releases](https://github.com/zzxCoding/Flydb/releases)。

## [Unreleased]

## [0.3.12] - 2026-12-16

在线服务版现在可以直接导入整个 SQL 目录，跨项目复制环境时也能更清楚地确认访问权限。

### 版本文件

- 点击「导入 SQL 目录」，选择本机文件夹。浏览器会递归扫描所有子目录，只上传 SQL 文件，保留相对路径、编码和换行。
- 导入前可预览新增和跳过的文件。相同路径默认跳过，勾选后才覆盖。文件整批合并到共享草稿，其他文件及已发布版本保持原样。若同事已更新草稿，系统会提示重新加载。

### 新建环境

- 修复复制配置时把已有项目当作新项目提交后出现 `accessFrom` 报错的问题。点击「使用已有项目」即可保留已填内容，并从目标项目选择权限来源。
- 对于已删除环境占用的项目标识或当前账号权限不足的情况，页面会提示恢复环境、更换标识或联系管理员。

升级时请保留原清单、状态目录和 JDBC 驱动。详见[在线服务版升级指南](https://github.com/zzxCoding/Flydb/blob/v0.3.12/docs/getting-started/team-service.md#升级已有服务)。

## [0.3.11] - 2026-12-08

在线服务版新增 Linux 后台启停和内网直连，完善环境管理，并修复配置更新和任务结果展示的问题。

### 部署与环境管理

- 服务可监听服务器网卡的 IPv4 地址，供同事从内网访问。Linux 发行包提供 `bin/flydb-service.sh`，支持启动、停止、查看状态和日志。远程 CLI 可用 `--allow-http` 连接内网 HTTP 服务。
- Web 和远程 CLI 支持修改环境标识和显示名称、删除及恢复环境。变更标识后，原权限、版本和执行记录仍归属同一环境。
- 修复新建环境弹窗的焦点问题，项目和环境标识可正常输入。启动时的凭据错误会指出清单中的具体配置项。

### 配置与发布结果

- 校验、预演和执行读取最新连接文件。当前文件声明的驱动下载策略和离线开关优先，页面显示生效值及来源。
- 修复任务记录误遮盖项目或环境标识，导致管理员刷新状态或打开预演结果时被拒绝的问题。

已有服务使用原清单和状态目录启动新版本，即可继续使用原账号、环境、制品和任务。遇到旧版误报无权限的刷新或预演记录，可在升级后重新刷新或预演。见[在线服务版部署与升级指南](https://github.com/zzxCoding/Flydb/blob/v0.3.11/docs/getting-started/team-service.md)。

## [0.3.10] - 2026-12-01

- 本机工作台侧栏按配置显示最近一次迁移的执行状态和时间，可直接打开该次报告。检查或预演不会覆盖迁移状态；报告保留该次执行选用的 SQL 目录。([#33](https://github.com/zzxCoding/Flydb/issues/33))

- 在线服务版支持自行注册、账号密码登录和记住设备。「账号管理」可启停账号、分配环境权限；「我的访问凭据」可为 MCP 和 CLI 创建或撤销独立凭据。

- 在线新建环境支持选择已有配置、仅改差异、复用凭据和跟随源文件。弹窗标题和输入提示随深浅主题显示。
- 新增 `flydb remote`，支持流水线上传 ZIP、发布、预演、确认执行和等待核验，Web 与远程 CLI 共用任务编号。

- 在线服务版可从左栏新建项目和环境，填写数据库连接后由服务器生成独立的配置文件；已有项目可沿用同项目环境的人员权限。

- 在线服务版的「连接与配置」可直接编辑已登记的服务器原始 `.conf`。维护人员可核对共用环境、修改连接与注释，在外部改动冲突时保留并比较草稿。

- 在线服务版支持复制项目和环境、按账号管理左栏分组、按权限搜索全部执行记录。版本编辑器可按变更说明推断脚本名，迁移页提示当前版本缺少的已执行脚本。

- 新增独立的 `flydb serve`。在线服务版 Web 与远程 MCP 共享固定制品、按环境授权的发布计划、后台任务及执行后核验。
- 在线服务版新增服务器版本库，可上传 ZIP、在线编写或导入 SQL、保存共享草稿并发布不可覆盖的环境版本。Agent 接入页可复制客户端配置、测试握手、查看当前账号的工具。
- 「版本文件」直接显示文件列表和编辑器。保存时可同时改名、移动和修改 SQL，也可从草稿移除文件，再发布新版本。环境管理员可移除当前环境的整份发布版本，已有执行记录仍可查看。
- 在线服务版的「连接与配置」支持按用途查询来源和批量保存环境覆盖值。「高级操作」可校验制品，并按环境管理权限预览撤销、设置基线、修复历史或清空目标。

- MCP 开发依赖 `cross-spawn` 更新至 7.1.2，修复 Windows 命令注入告警 [CVE-2026-137199](https://github.com/advisories/GHSA-ghv9-86vm-4v8m)。

## [0.3.9] - 2026-11-26

### 新增与改进

- 工作台支持按用途或键名检索全部配置，集中查看已指定项、实际生效值及其来源，并汇总环境变量覆盖和影响执行的迁移开关。可批量编辑后保存，复制环境只需填写差异。
- 配置表单提供填写说明和示例，开关和发布模式可按选项含义选择。直接编辑配置文件时，光标所在行也会显示对应说明。
- 在工作台的「迁移」页点击「新建 SQL 脚本」，或使用 `flydb new`，都可根据已有脚本创建下一份版本化 SQL，支持显式指定版本和目录。文件系统和 classpath 的脚本发现均采用配置中的前缀、分隔符和后缀。
- `flydb preflight` 和 MCP 的 `flydb_preflight` 在一次只读检查中返回校验结果、目标、脚本和语句数、计划 ID 和本机详情路径。MCP Adapter 0.2.0 按 CLI 握手版本注册新工具。
- CLI 和本机 Web 支持环境文件导入共享配置。Web 复制时可填写差异、选择跟随源文件，预演时可选择本次发布的 SQL 目录。

## [0.3.8] - 2026-10-21

### 修复

- 修复达梦 DM8 重复执行迁移时因历史表或锁表已存在而报 `FLYDB-2010` 的问题。DM8 8.1.3.62 返回的“对象已存在”错误码为 `-2124`，此前仅识别 Oracle `955`；现在由 `SchemaHistoryDdl.isTableAlreadyExists(SQLException)` 交给方言判定，达梦额外识别该错误码，其他建表错误仍阻断迁移。
- 历史表 DDL 新增 Java 8 默认方法，保留既有 SPI 的错误处理行为；CLI 命令、配置和 JSON 协议不变，不需要修改已有迁移脚本或执行 `repair`。

### 验证与文档

- 在授权本地 DM8 8.1.3.62、大小写不敏感模式完成连接、validate、dry-run、中文数据与 PL/SQL 块迁移、视图查询和重复迁移验证；记录实测边界与旧版本复现，不扩大为厂商认证或并发锁竞争验证。
- 新增达梦历史表/锁表重复初始化回归，覆盖大小写敏感与不敏感的离线分支、其他 SQLState 相同的建表错误不被忽略，以及 Oracle 原有行为；同步达梦指南、设计说明和中英文数据库验证矩阵。

### 发行说明

- 产品、CLI、随包插件与工作台版本同步为 `0.3.8`；MCP Adapter 独立版本仍为 `0.1.0`。
- 纳入上个正式版本以来 main 已合并的依赖更新，包括 Jackson Databind `2.21.7`、MCP SDK `1.31.0` 和 Vite `8.3.5`，以及对应锁文件更新。

## [0.3.7] - 2026-09-08

本次重点完善本机工作台的日常使用：大变更预览更流畅，多配置更易整理，问题上下文可直接交给 Agent；修复大记录读取与迁移状态显示问题。

### 新增

- Web 配置名称旁新增“复制给 Agent”：整理脱敏配置、迁移状态与最近执行摘要，标明过期状态、未保存草稿和截断范围；剪贴板不可用时提供手动复制。
- Web 侧边栏支持分组折叠、新建、重命名、删除、拖拽排序及跨组移动配置，提供无需拖拽的移动入口；分组目录与顺序持久化，删除组只移入未分组。
- Web 迁移列表、当前项目执行记录和全部执行记录每页 10 条，顶部与底部均支持翻页、直接输入页码，后台刷新保留当前页。
- Web 高级操作支持 clean：显示生效目标和当前 schema 删除范围，要求风险勾选、输入 `CLEAN` 与最终确认；后端以五分钟单次引用绑定配置和目标，单次解除禁用保护，复用 Core clean 和执行记录，不修改配置文件。
- 随包提供独立 `flydb-analysis` Skill preview，支持离线材料的方言预检、结构漂移、依赖和引用分析；这是独立技能工作流，不代表迁移内核已交付完整影响分析引擎。

### 修复

- 修复分组新建、重命名和配置移动弹窗因内容根节点与焦点管理不兼容，导致输入框或选择框无法获得键盘焦点的问题。
- clean 确认弹窗不再因周期刷新返回内容相同的配置对象而清空输入和风险勾选；仅在配置、目标或凭据实际变化、或主动重新确认时重置。
- 大迁移预览改用只读虚拟滚动编辑器，支持全文查找、长行横向滚动和完整 SQL 下载；脚本列表分页，原始报告详情按需渲染。Web 轮询使用不含 SQL 正文的摘要，完整记录仅在打开时加载，避免反复传输和渲染大结果。
- Web 遇到 `MISSING` / `FUTURE` 时直接解释历史与本地脚本不匹配，提供连接配置入口，并明确修复历史、基线及临时测试重新开始的边界。
- 修复大迁移预览记录写入成功后因超过 8 MiB 而无法读取的问题；Run 采用文件流读取完整记录，配置登记文件继续保留大小限制。
- 修复 GUI 将 `OUT_OF_ORDER` 误标为“乱序已执行”并计入已执行数量的问题，按状态区分待执行与成功历史；当前版本包含本地缺失的成功历史，不再因 `FUTURE` / `MISSING` 而遗漏。
- 执行失败面板直接展示脱敏后的具体错误详情，无需展开原始 JSON 才能看到脚本与原因。
- Web 正确显示无法读取的执行记录：缺失的核验结果显示“未知”，缺失或无效时间的耗时显示“—”，修复中英文界面及导出报告中的 `undefined`、`NaN:NaN`；明确区分本地记录读取失败与数据库执行失败。

### 使用与升级

- 停止旧的 `flydb web`，解压新版 ZIP，保留原配置和驱动位置后用新版启动。工作台登记兼容既有 profiles.json，新增 groups 保存空分组及顺序；执行记录不迁移或自动删除。
- 执行记录列表覆盖最近 200 条，分页不代表全量历史查询；预览 SQL 完整保留，Agent 交接内容使用有界摘要。
- 版本同步为 0.3.7，MCP Adapter 独立版本仍为 0.1.0，CLI JSON 协议不变。README 更新为 GUI、CLI 与 Agent 使用场景，并保留数据库验证矩阵。
- 本轮 clean 的新增确认入口由隔离测试验证，未在用户数据库执行清理，也不新增厂商数据库认证声明。

## [0.3.6] - 2026-09-06

### 安全修复

- 将 `flydb-runtime` 的 `jackson-databind` 从 2.21.4 升级至 2.21.5，随 CLI/Web 发行包交付。该上游补丁修复对象反序列化中属性忽略、视图约束和 `InetAddress` DNS 解析相关问题，详见 [Jackson 2.21.5 发布说明](https://github.com/FasterXML/jackson/wiki/Jackson-Release-2.21.5)。
- 当前 Flydb 使用 JSON 树读取配置登记与执行记录，未使用上述对象绑定路径。本次不改变 CLI 命令、GUI 操作、迁移语义或数据库支持范围。

### 发行说明

- 产品与随包插件版本同步为 0.3.6；Skill 操作说明不变，Web 最低版本仍为 0.3.5。MCP Adapter 独立版本保持 0.1.0。
- 已发布的 0.3.5 产物保持原样；使用新版 CLI ZIP 或升级 Maven 依赖版本以获得修复。

## [0.3.5] - 2026-09-06

### 新增

- `flydb web` 本机图形工作台：一条 CLI 命令启动，支持中英文、明暗主题、多配置导入/发现/复制/分组，以及迁移检查、预览、执行进度和结果报告；无需账号、角色体系或大模型，离线发行包运行只需 Java 8+。
- 配置表单与完整文件编辑共用同一份原文件，支持 Oracle 服务名/SID、CodeMirror 行号/高亮/补全/查找替换、快捷保存、格式检查、外部修改对照和草稿保护。新建项目共用 `flydb init` 的完整模板与初始化逻辑，明确展示配置、V1 示例和驱动说明，创建本身不执行 SQL。
- Web 与同机 CLI 共用执行记录；记录脚本进度、JDBC 确认数、事务结果及执行后核验。CLI `--json` 仍保持单行信封，记录与诊断不进入 stdout。
- Core 提供可选执行观察器与已准备计划执行入口，Web 在执行边界校验配置、脚本与预览计划，复用原迁移引擎和状态规则。

### 修复与实现

- Safari 等新浏览器打开普通本机地址时自动建立同源连接，保留回环地址、Origin 和临时会话校验。
- 修复关闭执行详情、迁移预览或高级操作后遗留页面滚动锁的问题；嵌套弹窗全部关闭后恢复滚动。
- CLI 共用配置、驱动、脚手架和结果渲染下沉到 Java 8 的 `flydb-runtime`，图形界面位于独立 `flydb-web`；Core 保持 Java 8 与零第三方运行时依赖。源码完整构建新增 Node.js 22.12+ 要求，发行包不需要 Node.js。
- 随包 Agent Skill 补充 Web 版本要求、启动与共用配置流程、隐私及数据库写入边界；新增对应评测用例，插件版本同步为 0.3.5。MCP Adapter 独立版本保持 0.1.0，工具协议不变。
- 更新 MCP 间接依赖 `qs` 至 6.16.0，修复依赖审计发现的拒绝服务漏洞。

### 验证边界

- GUI 在授权的临时 MySQL 环境完成配置、预览、迁移、撤销、基线、修复及执行记录验收；Oracle 本轮仅覆盖连接表单和配置文件行为，不代表新增 Oracle 实库认证。
- 文件编辑与初始化经过原文件读回、非法保存阻断、外部冲突、断连恢复、双语/主题和窄屏验收；滚动问题通过真实浏览器与 App/NModal 回归验证。
- Web 不提供 clean；GUI 启动和配置保存不扩大数据库写入授权。执行过程跨进程中断后保留未知/中断状态，不能据此自动重放 SQL。

## [0.3.4] - 2026-09-04

### 新增

- 长迁移语句级遥测：单脚本每 10 秒或从脚本开头每连续确认成功 1000 条 JDBC 语句向诊断通道报告当前脚本、`confirmed/total`、耗时与平均速率；单条 SQL 或 batch 尚未返回时仍按时间报告存活进度但不增加确认数，短脚本未达到阈值时不增加日志，已产生周期日志的脚本在结束时补最终计数。CLI `--json` stdout 仍保持单行信封，starter 继续通过 SLF4J 接收日志。
- 迁移失败执行快照：事务模板完成回滚尝试后报告失败阶段、事务模式、JDBC 已确认执行数、精确/推算/批次范围定位及事务结果。快照不把 JDBC 成功返回等同于已提交；回滚失败与提交响应丢失明确保留“数据库状态未知”，且提交失败后不会因随后 `rollback()` 返回成功而宣称服务端未提交。
- batch 计数按证据强度处理：`EXECUTE_FAILED` 标记可确认具体失败项，`confirmed` 只统计首个明确失败之前的连续成功前缀，不采信失败后的返回项；遇错即停的短 `updateCounts` 只把失败前已返回的成功项计入确认数，失败位置明确标成推算；无可靠标记时不采信当前批次为已成功，只给候选范围。

### 文档

- 补充 OceanBase 4.2.1.2 Oracle 模式实测限制：同一 `MODIFY` 中组合类型/长度与可空性变更应拆句；登录用户与 `CURRENT_SCHEMA` 不同时，`USER_*` 视图可能查不到目标 schema 对象，应使用 `ALL_*` 并显式约束 `OWNER`。
- 命令、错误码、JSON 通道、事务设计与 Agent Skill 同步说明进度和失败快照边界；语句遥测仅驻留当前进程，不修改历史表 schema，不提供自动重放、partial undo 或跨进程 progress。

### 验证边界

- 本地 JDK 17 全 reactor、JDK 8 兼容 reactor、core 80% JaCoCo 门禁和 Java 8/17 字节码检查通过；core 共 350 个测试通过。MCP Adapter 58 个测试及真实 0.3.4 CLI 发行包端到端 7 个用例通过，另有 5 个需数据库 profile 的写入用例按预期跳过。
- 本地 Maven deploy 演练及 JAR、sources、javadoc、CLI ZIP 发行产物门禁通过。获授权 OceanBase 4.2.1.2 Oracle 模式 BJ_POC 测试 schema 完成 4 脚本预发布验证，覆盖 1201 条批量 DML 长迁移、逐条 DML、DDL、失败即停、失败记录阻断、事务回滚及库内实态探针；实测发现的非事务 batch 首条失败时 `confirmed` 虚增问题已用执行器单测和事务/非事务命令层对照用例修复，修复候选包经复验后确认可发布。

## [0.3.3] - 2026-08-27

### 修复

- Oracle 家族 `clean` 改为按当前 schema 查询 `all_sequences`，修复当前 schema 与登录用户不一致、以及 OceanBase 4.2.1 Oracle 模式实测中 `user_sequences` 未返回待清理序列时的漏删问题。
- Oracle 家族锁表行锁使用包含当前 schema 的全限定表名，避免独立锁连接的会话 schema 与迁移连接不一致时锁到错误对象；OceanBase Oracle `clean` 同时识别直接 `-4007` 与 vendor code `600` 的 `ORA-00600 arguments: -4007`，等待 `all_tab_columns` 列数稳定后有限重试，并跳过在线 DDL 暴露的 `_...hidden...` 中间表，其他错误仍立即失败。
- JDBC batch 失败优先读取 `BatchUpdateException.updateCounts` 中的 `EXECUTE_FAILED` 标记；遇错即停驱动继续按失败前计数定位，驱动未提供可靠标记时只报告批次范围，不再伪造具体语句序号和行号。

### 文档

- 长时间 CLI 迁移推荐用 `nohup` 与前台 Agent/终端会话解耦，同时持久化日志、PID 和退出码完成标记；Agent Skill 同步要求工具超时时保留现有迁移，待进程真正结束后再执行 `info`/`validate`。
- 补充 OceanBase 4.2.x Oracle 模式的 `MODIFY` scale 限制、`ORA-01451`/`ORA-00955` 幂等边界、序列 clean 与 batch 错误定位差异。

### 验证边界

- 本地回归测试、JDK 17 全 reactor、JDK 8 兼容 reactor 和 Java 8/17 字节码门禁通过；OceanBase 4.2.1 Oracle 模式已实测当前 schema 序列清理、双 schema 锁隔离及 batch 错误定位边界。根据预发布包实测补充的 `ORA-00600 arguments: -4007` 重试和 `_...hidden...` 中间表过滤，仍需用正式 0.3.3 包在获授权测试 schema 复验。

## [0.3.2] - 2026-08-26

### 修复

- 修复带前导表头注释的纯 DML 脚本被误判为非事务脚本：事务判定现在会线性跳过任意数量的前导空白、`--`、`/* ... */`，MySQL 家族同时识别 `#` 注释，再对第一个可执行 token 应用 `INSERT`/`UPDATE`/`DELETE`/`MERGE` 严格允许列表。
- 判定过程不改写实际交给 JDBC 的 SQL，保留注释、脚本行号和错误定位；只有注释而没有 DML 的输入不会被误判为事务化数据脚本。

### 验证边界

- 回归测试从公开 `MigrateCommand` 契约覆盖多行 `--` 表头注释、块注释、失败整体回滚及历史无痕。真实 OceanBase 吞吐仍需在获授权实例上用 0.3.2 发行包复验。

## [0.3.1] - 2026-08-26

### 修复

- MySQL/Oracle 家族在脚本仅包含 `INSERT`、`UPDATE`、`DELETE`、`MERGE` 时，改为整份脚本与成功历史记录同事务、末尾一次提交。DDL、PL/SQL、显式事务控制、`WITH` 和未知语句继续保守使用非事务路径，避免动态 SQL 或隐式提交破坏原有失败语义。
- 纯 DML 迁移失败或 JDBC 连接中断时整体回滚且不写 `success=false`，连接恢复后可由历史记录安全判断是否重跑；Flydb 不在迁移内部自动重连或自动重放，避免提交结果不确定时重复写入。
- 逐条 SQL 执行失败时保留原始 `SQLException` cause，使 `--debug` 可继续追踪 SQLState、厂商异常类型与网络断线错误链。
- 固化 OceanBase-Oracle 的 schema 内锁表语义：同一租户、不同当前 schema 使用各自的 `flydb_schema_lock`，可并行迁移；同一 schema 仍全程互斥。不会回退到实例级、仅含历史表名的 `DBMS_LOCK` 锁键。

### 验证边界

- 回归测试覆盖非事务 DDL 方言上的四类 DML、失败整体回滚、安全重跑、混合 DDL 原语义和 JDBC 原始异常链。发布流水线继续执行 Java 8/17、全 reactor、MCP Adapter、字节码、签名与发行包门禁。
- 本次未在仓库内保存 OceanBase 凭据或厂商驱动；真实 OceanBase 吞吐与断线恢复需在获授权实例上复验，不能由单元测试替代。

## [0.3.0] - 2026-08-26

路线图阶段三：Agent 分发（MCP 适配 + Plan Artifact v1）。Java 8 字节码与依赖边界不变；Node 只进入可选的 MCP 分发层，普通 CLI/starter 用户不需要安装。

### 新增

- MCP Adapter（`flydb-skills/mcp/`，npm 包名 `flydb-mcp`，独立 SemVer `0.1.0`）：TypeScript + 官方 MCP SDK，stdio 对外提供 9 个领域工具——默认注册 5 个只读工具（`flydb_version`/`flydb_info`/`flydb_validate`/`flydb_plan_migrate`/`flydb_plan_undo`），写入工具（`flydb_migrate`/`flydb_baseline`/`flydb_repair`/`flydb_undo`）默认不注册、由操作者设置 `FLYDB_MCP_ENABLE_WRITES=true` 显式开启（fail closed）。每次调用以无 shell 子进程执行 `bin/flydb --json`，校验信封（`protocolVersion=1`、退出码一致）后映射到 MCP `structuredContent`/`content`/`isError`；CLI 缺失、超时、取消、stdout 非法等进程层失败返回 `FLYDB_MCP-xxxx` Adapter 诊断，不伪造领域错误码。永不暴露 `clean`/`init`/`execute_sql`；数据库工具只接收绝对 `workingDirectory`+`configPath` 白名单字段并固定追加 `--driver-download never`；启动时执行 `--json version` 握手（要求 CLI ≥ 0.3.0）。事实来源为 `docs/reference/mcp-tools.md` 与 `docs/getting-started/mcp-adapter.md`。
- `flydb-skills/mcp.json`：Agent Plugins 1.0.0 MCP 配置（stdio，入口 `${PLUGIN_ROOT}/mcp/dist/server.mjs`），插件宿主可直接装载；`dist` 为单文件 bundle，宿主无需 `npm install`。
- Plan Artifact v1（`docs/design/11-plan-artifact.md` 契约）：`--json --dry-run migrate|undo` 信封新增 `plan` 摘要对象（`algorithm: flydb-plan-v1`、`direction`、`id`、`targetVersion`、`migrationCount`、`statementCount`）与 `migrations[]` 标识字段（`version`、`description`、`checksum`、`statementCount`）。`plan.id` 是规范文本的 SHA-256，确定性语义覆盖脚本集合、顺序、checksum、语句切分及占位符替换后的逐条实际 SQL，任一变化都会产生不同 id；文本 dry-run（包括 `--quiet`）同步打印计划标识。实现位于 `flydb-core` `PlanArtifact`（零第三方依赖），`protocolVersion` 保持 `1`（追加字段）。

### 验证

- TypeScript 单元测试 58 例（信封校验、脱敏、CLI 定位、CliRunner 真实子进程、工具白名单、结果映射、server 行为、插件结构）。
- 跨运行时端到端：真实 `flydb-cli` 发行包 + 官方 MCP client 驱动 `initialize`/`tools/list`/`tools/call`（含版本握手拒绝、写入工具默认不注册与开启态注册）。
- 写入路径一次性测试库验证（Docker PostgreSQL 16）：默认态写入工具不可见且直接调用返回未知工具错误；开启态完成 `flydb_plan_migrate` → `flydb_migrate` → `flydb_info` → `flydb_validate` 闭环，`flydb_baseline`/`flydb_repair`/`flydb_undo` 各自 fixture 通过。未在生产或授权共享库上执行。

### 阶段二：开发体验与机器契约

路线图阶段二：开发体验与机器契约。让任何程序（CI、IDE、外部宿主、Agent）都能稳定消费 Flydb CLI 的结果，为阶段三 MCP 适配打地基。命令语义、锁行为与退出码不变。

### 新增

- `--json` 全局选项：所有命令在 stdout 输出恰好一行紧凑 JSON 信封（`protocolVersion`、`command`、`status`、`exitCode` + 命令载荷），stderr 仅保留人类诊断；错误信封携带 `error.code`（Flydb 错误码）、脱敏 `detail` 与校验 `problems` 清单。`--json` 模式零交互：密码、`clean`、`init` 的交互提示一律按非交互规则报错。设计契约为 `docs/design/10-machine-contract.md`，schema 参考为 `docs/reference/json-output.md`。
- `protocolVersion`（当前 `1`）契约版本化承诺：同一版本内只新增字段、消费者必须忽略未知字段；契约覆盖命令集、全局选项、配置键、错误码、退出码与 JSON schema。
- CI 接入文档（`docs/getting-started/ci-integration.md`）：GitHub Actions 与 Jenkins 官方示例——secrets 注入 `FLYDB_PASSWORD`、`--json` + `jq` 提取、退出码/错误码分流（锁冲突重试、校验失败阻断）、dry-run 制品留档与审批门。
- `flydb-skills` 成为合法的 Agent Plugins 1.0.0 插件包：根目录新增 `plugin.json`（`name: flydb`，版本随发布对齐），支持该规范的宿主（ChatGPT、Codex、Cursor、Copilot、VS Code 等）可直接装载；`mcp.json` 留待阶段三。

### 变更

- CLI 默认以 UTF-8 包装 `System.out`/`System.err`：JDK 18+ 行为不变（JEP 400）；旧 JDK 且控制台为 GBK 等本地编码时，中文文本输出由平台编码改为 UTF-8。机器输出契约要求 UTF-8。
- 密码/URL 凭据脱敏逻辑移至 `com.flydb.cli.output.SecretRedactor`（行为不变），文本表格、dry-run 与 JSON 输出共用。

### 修复

- OceanBase 4.2.1.2 Oracle 模式不再调用不可用的 `DBMS_LOCK.REQUEST/RELEASE`，回落 Oracle 家族锁表行锁；`DbmsLockMigrationLock` 保留为未启用的可选实现。

## [0.2.1] - 2026-08-15

### 变更

- Maven 坐标 groupId 由 `com.flydb` 调整为 `io.github.zzxcoding`（Sonatype Central Portal 经 GitHub 验证的 namespace）；Java 包名保持 `com.flydb.*` 不变。`0.2.0` 及更早版本未发布到任何 Maven 仓库，无迁移影响。

### 新增

- Maven Central 发布链路：根 POM 新增 `central` 发布 profile（GPG 签名 + central-publishing-maven-plugin），tag 触发的 release workflow（`.github/workflows/release.yml`）一次完成全量 verify、签名、发布 Central 与 GitHub Release 附件；发布范围为 parent、core、CLI（jar）、两个 starter，examples 与 integration-tests 不发布。本版本即首个经该链路发布到 Maven Central 的版本。
- 兼容性矩阵参考文档（`docs/reference/compatibility.md`）：模块与 Java/Spring Boot 运行环境、数据库方言与驱动、验证层级。
- `scripts/check-release-artifacts.sh` 新增 `--signatures` 模式，发布前校验每个产物均有 GPG 签名且验证通过。

## [0.2.0] - 2026-08-14

首个正式公开版本，提供可用于本地开发、CI 和应用启动阶段的 Schema 迁移运行时。

### 新增

- Java 8 零第三方运行时依赖的迁移内核，以及 Java 8 CLI。
- `migrate`、`info`、`validate`、`baseline`、`repair`、`undo`、`clean` 和 `version` 命令。
- MySQL、PostgreSQL、Oracle、达梦 DM8、KingbaseES、openGauss、OceanBase、TiDB 方言或兼容家族。
- Spring Boot 2.7 与 Spring Boot 3 starter。
- 递归迁移发现、精确/范围/版本族选择、目录版本、glob/regex 路径过滤。
- 外置 JDBC 驱动、Maven 私服解析、离线模式及 `DatabaseType` SPI。
- 发行包内置版本匹配的文档、`AGENTS.md` 与 `flydb-cli` Agent Skill。

### 安全与可靠性

- 并发迁移锁、DDL 事务差异、失败记录阻断与恢复。
- checksum 校验、`migrate`/`undo` dry-run、稳定退出码与错误码。
- `clean` 默认禁用并要求双重确认；密码支持环境变量和密码文件。

### 当前边界

- GitHub Release 提供 CLI ZIP；Maven Central 和包管理器分发尚未开放。
- Flydb 不自动把任意厂商 SQL 转换为其他数据库语法。
- 达梦、KingbaseES、openGauss 的公开证据为方言和驱动元数据契约测试，真实环境认证仍待补充。

[0.3.4]: https://github.com/zzxCoding/Flydb/releases/tag/v0.3.4
[0.3.3]: https://github.com/zzxCoding/Flydb/releases/tag/v0.3.3
[0.3.2]: https://github.com/zzxCoding/Flydb/releases/tag/v0.3.2
[0.3.1]: https://github.com/zzxCoding/Flydb/releases/tag/v0.3.1
[0.3.0]: https://github.com/zzxCoding/Flydb/releases/tag/v0.3.0
[0.2.1]: https://github.com/zzxCoding/Flydb/releases/tag/v0.2.1
[0.2.0]: https://github.com/zzxCoding/Flydb/releases/tag/v0.2.0
