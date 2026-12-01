# Flydb 路线图

本路线图描述 Flydb 的演进方向、各阶段边界与当前进度。它代表当前规划方向，不构成交付时间或功能承诺；阶段与版本号并非一一对应，详细任务以仓库 Issue 为准。

## 阶段一：可靠的迁移运行时

让迁移引擎本身值得信任。这是后续一切能力的基础——模型再强，也无法替代事务、锁、版本排序、迁移历史与故障恢复的确定性。

- [x] 版本化 `V`、可重复 `R`、撤销 `U` 迁移；递归发现与严格命名校验，不静默跳过
- [x] `init` / `migrate` / `info` / `validate` / `baseline` / `repair` / `undo` / `clean` / `version` CLI 命令
- [x] 按方言选择并发锁（advisory lock、锁表、DBMS_LOCK）、DDL 事务差异、失败记录阻断与 repair 恢复
- [x] OceanBase-Oracle 真实迁移加固：锁表行锁、纯 DML 单脚本事务、按目标 schema 清理序列，以及 batch 失败的可信定位边界
- [x] checksum 校验与修改检测、migrate/undo 的 `--dry-run`
- [x] 占位符、回调、UTF-8 Properties、环境变量、密码文件等配置体系；稳定退出码与错误码
- [x] MySQL、PostgreSQL、Oracle、达梦 DM8、KingbaseES、openGauss、OceanBase、TiDB 内置方言与 `DatabaseType` SPI
- [x] Spring Boot 2 / 3 starter 与可运行示例
- [x] `flydb-cli` Agent Skill 与评测用例
- [x] `v0.2.0` GitHub Release 与 CLI 发行包
- [x] Maven Central 发布渠道与兼容性矩阵公开化（brew 等包管理器渠道见阶段二）

## 阶段二：开发体验与机器契约

让任何程序（CI、IDE、外部宿主、Agent）都能稳定调用 Flydb。投资集中在机器契约上——它是阶段三 MCP 适配与阶段五协议的直接前置。

- [x] `--json` 机器可读输出：稳定 schema、stdout/stderr 分离
- [x] 命令、配置、错误码契约的版本化承诺（protocolVersion），与 `--json` 同批交付
- [x] CI 接入文档：GitHub Actions 与 Jenkins 的官方示例与片段
- [x] `flydb-skills` 成为合法的 Agent Plugins 1.0.0 插件包（`plugin.json`；`mcp.json` 随阶段三交付）

### 按需启动

以下便利项不设排期，出现真实用户需求后再启动：

- [ ] brew / SDKMAN / scoop 安装渠道（前置：发行包增加 tar.gz 格式）
- [ ] 官方 Docker 镜像（信创环境多为内网，外部镜像可达性有限）

## 阶段三：Agent 分发（当前阶段）

让主流 Agent 都能安全调用 Flydb；Flydb 不绑定任何模型或平台，适配层保持薄。

- [x] 基于稳定 CLI 契约的 MCP 适配（TypeScript Adapter，只映射 Flydb 领域命令，不提供通用 `execute_sql`；写入工具默认不注册、`FLYDB_MCP_ENABLE_WRITES=true` 显式开启，永不暴露 `clean`）
- [x] Plan Artifact v1：迁移计划的结构化表示，供人、CI 与 Agent 消费同一份计划（dry-run 信封携带 `plan.id` 确定性摘要）
- [ ] npm 包 `flydb-mcp` 正式发布与 Agent Plugin 分发验证（随下一个 Release 交付，名称已在 registry 预检）

## 近期版本：0.3.4 长迁移执行遥测

`0.3.4` 是在 `v0.3.3` OceanBase 实库加固基础上的非破坏性小版本，聚焦长迁移期间的可观测性与失败定位；不改变迁移排序、事务、锁、历史记录或自动恢复语义。

- [x] 语句级周期进度：向诊断通道报告当前脚本、已确认完成数、总语句数、耗时与速率；保持 `--json` stdout 单行契约不变
- [x] 失败执行快照：区分事务模式、已确认成功、已回滚和驱动无法可靠定位的批次范围，不把推算值或未知数据库状态描述成已提交事实
- [x] 补齐 OceanBase-Oracle 实测限制：组合 `MODIFY` 应拆分类型与可空性变更；登录用户与 `CURRENT_SCHEMA` 不同时说明 `USER_*` 字典视图风险及 `ALL_* + owner` 写法

### 0.3.4 非目标

- 不修改历史表 schema，也不让 `info` 持久化展示语句级失败详情
- 不新增自动 `undo --partial`、跨进程 `flydb progress` 或单脚本 DDL 并行执行
- 不在该版本引入通用 SQL 兼容性引擎、`CleanReport` 或全对象“空 schema”断言

## 0.3.5：本机图形工作台（已完成用户验收）

通过 `flydb web` 打开可离线使用的图形界面，管理一套或多套现有配置，完成检查、
预览和迁移，并查看 Web / 同机 CLI 的执行记录。人和 Agent 共用原有配置文件，
没有模型时也能完整操作。易用性优先，视觉沿用 Flydb 官网，支持中英文切换。

这是单纯的本机 GUI：不做账户、登录页、角色权限、团队或审批管理。设计、范围和
验收记录见 [Web 工作台设计](docs/design/12-web-workbench.md)。用户验收通过，纳入 0.3.5 发布。

## 0.3.10 在线服务版

合并原 0.3.10 的共享执行机与原 0.3.11 的远程 MCP。Web 和 Agent 按项目、环境、固定制品使用同一份预演、任务和执行后核验。管理员可通过在线服务版 Web 上传 ZIP、维护环境草稿和发布固定版本；同事可看 SQL 和运行记录，并在 Agent 接入页连接远程 MCP。组织审批由团队已有的外部平台负责。见[内网部署与工具清单](docs/getting-started/team-service.md)。

2026-11-27 本机 Docker MySQL 只读实测使用 0.3.10 发行包和 Java 8。对同一环境、驱动及制品，CLI `preflight` 和已连接的远程 MCP `flydb_preview` 返回相同计划 ID（4 个脚本、2 条 SQL）。预热后交替测量三次，中位数分别为 1565 ms 和 293 ms。耗时覆盖本机工具请求至收到结果，未计入模型思考及内网代理往返。服务重启后，另一账号仍能从浏览器打开原预演并查看逐脚本 SQL。

同日用独立的 Docker MySQL 8.4.4 临时空库验证了真实写入。在 `handoff/qa` 发布 `v1` 前，发行包的 `validate` 和 `--dry-run migrate` 均返回 0。脚本创建验收表，再等待 12 秒，便于从浏览器观察交接。15:13:13（新加坡时间）发布者通过 MCP 提交后立即断开并退出进程。15:13:15，独立只读账号在 Web 上打开同一编号的任务并看到「执行中」。15:13:27，页面自动显示「成功」和「执行后核验：通过」。直接查询数据库确认验收表存在，迁移历史仅一条 V1 成功记录。写后 `info`、`validate` 和 `--dry-run migrate` 均返回 0，待执行脚本为 0。

## 0.3.9 开发体验（本地验证）

- [x] 0.3.9 开发版提供离线 `flydb new` 命令，按项目已有的迁移目录和命名规则创建版本化 SQL 文件。能推算时建议下一版本，存在歧义时支持显式指定，创建前检查版本冲突。

- [x] 允许环境文件导入项目配置，Web 复制时直接填写差异，也可选择跟随源配置的后续改动。
- [x] 每次发布可选解压后的 SQL 目录，执行引用预演所用目录，无需修改环境文件。
- [x] Agent 可用一次 `preflight` 或 `flydb_preflight` 获得内置校验结果、计划摘要与完整详情路径。

2026-11-26 使用本机 Docker MySQL 8.4.4 验证。开发库与测试库共用账号及密码文件，切环境仅覆盖 JDBC URL。测试库先后应用包含 V1、V1+V2 的两个发布目录，配置文件修订号一致。单脚本预演以相同工作目录、驱动、目标和脚本对照，预热后取三次中位数，0.3.8 两个 CLI 进程合计 0.90 秒，0.3.9 一个进程 0.48 秒。该计时范围为本机 CLI，未包含内网时延或模型响应时间。

实测入口为解压发行包的 `flydb-cli-0.3.9/bin/flydb`，目标为回环地址上的临时库 `flydb_dev` 与 `flydb_qa`。先执行 `--json version`、`-c <环境文件> validate` 和 `-c <环境文件> --dry-run migrate`。开发库执行 CLI `migrate`，测试库通过 Web 的 planId 确认执行，两库写后校验通过。成功 CLI 命令均返回 0。开发库写后第一次复查遇到短暂连接失败，重新读取确认已执行 V1，未重放写入。单独修改已执行脚本后，`preflight` 返回非零及校验问题列表；恢复脚本后，随包 MCP 读取到通过的校验结果和零待执行脚本。

## 阶段四：存量变更智能（0.4.0 起）

回答“改这个字段，究竟会伤到什么”。针对运行多年、依赖散落在数据库对象与应用代码里的存量系统。

独立试用入口：[flydb-analysis Skill](flydb-skills/docs/flydb-analysis.md)（0.2.0 preview）。已提供方言预检、快照与漂移、数据库依赖、应用引用和综合影响分析的基础工作流，支持离线材料；分析报告独立于 CLI/JAR 发布。当前范围与样例证据见 [验证记录](flydb-skills/evals/flydb-analysis/VALIDATION.md)。以下正式阶段条目仍按各自契约和验证范围验收，Skill 预览版不等同于 CLI 原生诊断或完整数据库覆盖。

### 0.4.0：方言兼容性预检

`0.4.0` 启动阶段四，但不一次交付整个存量分析体系。首个纵向切片是在现有 dry-run 计划上增加可解释、可机器消费的方言诊断，让已知兼容性风险在执行前暴露。

- [ ] 对 dry-run 已解析语句输出诊断码、严重级别、脚本/行号、适用数据库家族与版本证据；保持 `flydb-plan-v1` 的确定性摘要语义不变
- [ ] 首批覆盖 OceanBase 4.2.1.x Oracle 模式实证规则：组合 `MODIFY`、scale 变更，以及登录用户与 `CURRENT_SCHEMA` 不同时使用 `USER_*` 字典视图的风险
- [ ] 诊断默认只告警，不自动改写 SQL，也不把启发式判断包装成必然失败；数据库状态相关结论明确标注是否完成实时核验

### 后续 0.4.x

- [ ] Schema 快照与漂移（drift）检测
- [ ] 数据库对象依赖分析：View / Procedure / Trigger / Index
- [ ] 应用引用扫描：MyBatis Mapper、JPA Entity、JDBC、SQL 文件
- [ ] 影响报告与覆盖率：明确标注未知项，而不是假装依赖不存在

## 阶段五：Agent 安全变更运行时

把数据库变更变成确定性协议：Plan → Validate → Risk → Apply → Verify → Record。

- [ ] 风险评级与外部平台可消费的核验依据
- [ ] 验证证据（Verification Artifact）：在“SQL 执行成功”之外，核对 schema 状态、约束与迁移历史
- [ ] `CleanReport` 与清理后验证：只断言 Flydb 明确支持清理的对象类型及记账表，不把存储过程、类型等范围外对象误报为 clean 失败
- [ ] 失败恢复证据：把执行快照升级为可持久化、可机器消费的 Recovery Artifact，保留“已确认/已回滚/未知”边界
- [ ] 回滚分类：按变更类型区分可逆、有条件可逆与仅前向修复

## 不做的事

以下方向明确不做，以保持专注；宿主已经擅长的事情交给宿主：

- 通用数据库 GUI / SQL IDE（本机 Flydb 配置与迁移 GUI 见上述 0.3.x 范围）
- ORM 或应用开发框架
- 通用数据库 MCP（`execute_sql` / `list_tables` 已高度通用化）
- 完整企业治理平台（RBAC、SSO、审批中心）
- 根据非事务 DDL 的半执行状态自动推导并执行逆 SQL；恢复必须来自显式 `U` 迁移、经评审的前向修复或人工处置计划
- 绑定特定 AI 模型或厂商
