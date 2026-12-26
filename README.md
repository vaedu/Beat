<div align="center">

# Beat计薪

**打工人的实时工资计算器：每一分钟，都看得见值多少钱**

HarmonyOS 原生 App · 离线优先 · 多设备同步

📱 [前端仓库（HarmonyOS App）](https://github.com/vaedu/beat-app) · 🖥 后端仓库（本仓库）

![HarmonyOS](https://img.shields.io/badge/HarmonyOS-ArkTS-000000?logo=huawei&logoColor=white) ![Java](https://img.shields.io/badge/Server-Java%2017-ED8B00?logo=openjdk&logoColor=white) ![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F?logo=springboot&logoColor=white) ![MySQL](https://img.shields.io/badge/MySQL-8-4479A1?logo=mysql&logoColor=white) ![License](https://img.shields.io/badge/License-Apache%202.0-D22128?logo=apache&logoColor=white)

<p align="center">
  <img src="https://vaedu-obs.obs.cn-south-1.myhuaweicloud.com/timer.jpg" width="22%" />
  <img src="https://vaedu-obs.obs.cn-south-1.myhuaweicloud.com/profile.jpg" width="22%" />
  <img src="https://vaedu-obs.obs.cn-south-1.myhuaweicloud.com/tools.jpg" width="22%" />
</p>

</div>

## 它能做什么

- **实时计时算薪**：开始上班就开始计时，收入随时间实时增长；支持暂停、继续、结束，结束后自动生成工时记录
- **离线也能用**：没有网络时可先在本地开始计时，联网后自动上报；如果账号在另一台设备上已有进行中的计时，会让你选择保留哪个、合并进记录，或取消
- **工时与收入管理**：工时记录、目标、排班、工资台账、通知
- **工具箱**：加班工资、月薪反推时薪、工作日统计、工作性价比、到手工资
- **游客模式与数据迁移**：先不登录直接用，之后登录可把本地数据迁移到账号
- **云同步**：华为账号登录，多设备数据同步；云同步需要你单独同意，随时可撤回并清除云端数据

二期在此基础上补齐了以下能力：

- **统计汇总**：按日期区间（可选标签）汇总总工时、记录数、工作天数、总收入与加班时长
- **配置数据下发**：节假日与调休、城市薪资/生活成本基准，带数据版本号，未变化时返回 `304`
- **汇率工具**：Frankfurter 汇率表 + ExchangeRate-API 实时换算，公开接口按 IP 限流，上游不可用时降级为本地换算
- **意见反馈**：反馈附件上传至对象存储、反馈内容邮件发送

三期目前处于后端骨架与数据库准备阶段，规划范围包括会员与华为 IAP、积分签到与兑换、调休/年假台账、报销记录、绩效奖金计入收入及计薪方案保存。业务方法仍是 TODO，不能视为已上线功能。

## 整体架构

```mermaid
flowchart LR
    App["Beat计薪 App<br/>HarmonyOS / ArkTS"] -->|HTTPS| Nginx
    Nginx --> API["Spring Boot 后端<br/>/api/v1 · /api/v2"]
    API --> DB[("MySQL")]
    API --> REDIS[("Redis<br/>汇率缓存 / 限流计数")]
    API -->|授权码换 UnionID| Huawei["华为账号服务"]
    API -->|节假日 JSON / 反馈附件| OBS["华为云 OBS"]
    API -->|汇率表 / 实时换算| FX["Frankfurter / ExchangeRate-API"]
    API -->|反馈邮件| SMTP["SMTP 邮件服务"]
    Job["定时任务<br/>注销清理 / 同步清理 / 节假日同步 / 汇率刷新"] --> DB
    Job --> OBS
    Job --> FX
    Job --> REDIS
```

## 技术亮点

> 一个“离线优先 + 多设备”的 App，难点不在接口数量，而在数据一致性。下面是后端里最值得一看的几处设计。

**1. 同步冲突时不丢数据**
Push 采用基于版本号的乐观并发（`baseVersion` 必须等于服务端当前版本才直接接受）。工时记录版本不匹配时，不覆盖任何一方，而是生成带 `conflictOf` 标记的**冲突副本**交给用户处理；删除用墓碑表示，被删记录可以恢复；目标等次要实体按较新者生效。

**2. 计时互斥交给数据库保证**
`beat_timer_session` 用生成列 `active_flag`（仅 `RUNNING` / `PAUSED` 时为 1，否则为 NULL）加唯一索引 `(user_id, active_flag)`，让“同一账号同时只有一个进行中的计时”成为数据库层面的约束，并发请求也绕不过去。应用层捕获唯一键冲突后，查询占用会话并返回 `50001`，客户端据此让用户选择如何处理。

```mermaid
sequenceDiagram
    participant A as 设备 A
    participant S as 服务端
    participant B as 设备 B
    A->>S: 开始计时
    S-->>A: 成功（RUNNING）
    B->>S: 开始计时（离线时已在本地计时，联网后上报）
    S-->>B: 50001 + 占用中的会话
    B->>B: 由用户选择处理方式
```

**3. 并发 Push 不会让 Pull 漏数据**
同步游标是自增主键，并发事务可能乱序提交，导致晚提交的行落在游标之前而被漏掉。Push 在事务内对用户行执行 `SELECT ... FOR UPDATE`，把同一用户的写入串行化。

**4. 三级幂等**
请求级、变更级、迁移批次级的幂等记录统一落在 `beat_sync_receipt`，用 `receipt_type` 区分，弱网下客户端可以放心重试。

**5. 认证安全**
Refresh Token 只存 SHA-256 哈希，每次续期都轮换；旧令牌被重复使用会判定为重放，并吊销对应会话。账号以华为 UnionID 为唯一键；授权码一次性，失败不重试；日志不打印令牌、授权码和密钥。

**6. 越权与隐私合规**
用户 ID 只取自 Token，所有带 `user_id` 的查询强制附带用户条件，不信任请求参数。云同步需要用户单独同意并记录隐私政策版本，注销设有 7 天冷静期，并由定时任务在期限内完成数据清理。

**7. 金额不用浮点**
金额与费率一律用整数“分”，时长用毫秒，计价集中在 `PricingUtil`，并有单测覆盖需求文档里的示例。

**8. 公开接口的限流放在最前面**
节假日、汇率表、汇率换算免登录，因此不经过 JWT 校验，而是先由 `RateLimitInterceptor` 用 Redis 固定窗口按 IP 限流（默认节假日/汇率表 60 次/分、换算 30 次/分），超限返回 `429` + `Retry-After`；Redis 不可用时放行，避免限流本身影响可用性。

**9. 汇率有缓存、配额和降级**
汇率表由 Frankfurter 定时刷新，写入 Redis 并带 TTL；换算快照优先读缓存，未命中时调用 ExchangeRate-API，并用按月递增的计数键做配额保护，达到阈值后停止请求上游、返回 `70001`，由客户端降级为本地汇率。所有上游失败都只记录告警，不阻塞服务。

**10. 配置数据用内容版本号驱动 304**
节假日与城市基准下发都带 `dataVersion`。服务端以“日期|类型|名称”等字段计算内容指纹生成版本号，客户端带上 `knownVersion` 且一致时直接返回 `304`，既省流量，也避免无意义的数据覆盖。

**11. 附件上传先校验再落存储**
反馈附件只允许 `png/jpg/jpeg`，先校验文件名、后缀与大小，再由 `HuaweiOBSOperator` 上传到 OBS，失败统一转成业务异常，不把底层错误细节透给客户端。

## 关于本仓库

本仓库是 Beat计薪 的 **后端服务**：一个 Spring Boot 单体应用，已实现 39 个 REST 接口（一期 `/api/v1`，二期 `/api/v2`），并预留三期接口骨架（`/v3`）。

> 配套的 HarmonyOS 客户端（ArkTS）见 [vaedu/beat-app](https://github.com/vaedu/beat-app)，两个仓库共用同一套接口约定。

| 模块 | 说明 |
|---|---|
| 华为账号登录 | 授权码换取身份，以 **UnionID** 作为账号唯一键（OpenID 会随系统版本、包名、签名变化）；Access Token 30 分钟，Refresh Token 30 天滚动，轮换并检测重放 |
| 云端同步 | 工时记录、设置、目标、排班、台账、通知的增量同步；游标式 Pull；工时记录冲突时保留双方（生成冲突副本），目标等实体按较新者生效；墓碑保留 90 天 |
| 同步同意 | 隐私政策版本升级后需重新同意；支持撤回与清除云端数据 |
| 计时会话 | 开始 / 暂停 / 继续 / 结束 / 取消；同一账号同一时刻只允许一个进行中的计时，跨设备互斥 |
| 游客数据迁移 | 分批上传、校验、一次性提交到账号 |
| 账号注销 | 7 天冷静期，15 个工作日内完成数据清理（定时任务） |
| 工时统计（二期） | 按日期区间、可选标签汇总总工时、记录数、工作天数、总收入与按天计算的加班时长 |
| 节假日下发（二期） | 从 OBS 同步 holiday-cn 数据到 `beat_holiday`，按内容版本号增量更新；接口支持 `knownVersion` → `304` |
| 城市基准（二期） | 城市平均月薪与生活成本基准下发，支持 `knownVersion` → `304` |
| 汇率工具（二期） | Frankfurter 汇率表刷新与缓存、ExchangeRate-API 实时换算与预热；免登录 + IP 限流，上游异常时降级 |
| 意见反馈（二期） | 反馈附件上传至 OBS（限 png/jpg/jpeg），反馈内容通过 SMTP 邮件发送 |
| 会员与 IAP（三期骨架） | 会员权益、订单回调与发货流程接口已预留；IAP 客户端调用仍为 TODO |
| 积分与签到（三期骨架） | 30 天签到周期、积分流水、1 天/7 天会员兑换及皮肤商品表已准备；业务逻辑仍为 TODO |
| 工具箱扩展（三期骨架） | 调休/年假台账、报销记录、绩效奖金收入与计薪方案数据表已准备；业务逻辑仍为 TODO |

请求链路上的拦截器：
- 公开接口（节假日、汇率表、汇率换算）：`RequestIdFilter` → `RateLimitInterceptor`（按 IP 限流，超限 `429/60001`），不校验 JWT。
- 登录/刷新接口：`RequestIdFilter`，不校验 JWT。
- 登录态接口：`RequestIdFilter` → `AuthInterceptor`（JWT 校验）。
- 业务数据接口：`RequestIdFilter` → `AuthInterceptor` → `ConsentInterceptor`（校验同步同意，未同意返回 `20009`）。

### 技术栈

Java 17 · Spring Boot 4.2 · Jackson 3（`tools.jackson`，Boot 4 默认 JSON 栈，业务代码全面使用；MyBatis-Plus JSON 列走 `Jackson3TypeHandler`） · MyBatis-Plus 3.5 · MySQL 8 · Redis（汇率缓存、公开接口限流） · Spring Data Redis · Spring Mail（反馈邮件） · 华为云 OBS SDK（附件与节假日文件） · Spring RestClient（华为账号、汇率上游） · JJWT 0.13 · Hutool · Lombok · Maven

### 快速开始

**环境要求**：JDK 17+、Maven 3.9+、MySQL 8、Redis 6+（汇率缓存与限流）；如需节假日同步/反馈附件，还需华为云 OBS；如需反馈邮件，还需可用的 SMTP 账号。

```bash
# 1. 建库建表（一期 15 张 + 二期 3 张；三期执行独立脚本）
mysql -uroot -p < sql/schema.sql
mysql -uroot -p < sql/schema-phase2.sql
mysql -uroot -p < sql/schema-phase3.sql

# 2. 配置环境变量（常用变量见 .env.example）
export DB_PASSWORD=your_db_password
export JWT_SECRET=$(openssl rand -base64 48)   # 至少 32 字节
export HUAWEI_CLIENT_ID=...
export HUAWEI_CLIENT_SECRET=...
export HUAWEI_TOKEN_URL=...                     # 以华为官方文档为准
export HUAWEI_USERINFO_URL=...

# 二期：Redis、对象存储、汇率、反馈邮件
export REDIS_HOST=127.0.0.1
export HUAWEI_OBS_AK=...
export HUAWEI_OBS_SK=...
export ERA_API_KEY=...                          # ExchangeRate-API Key
export FEEDBACK_SMTP_HOST=...                   # 其余 SMTP_* 见 .env.example
export FEEDBACK_MAIL_TO=...

# 3. 启动，默认端口 8080
mvn spring-boot:run
```

> 二期配置说明：
> - `beat.biz.holiday.sync-enabled` 控制节假日同步任务，启动时与每天 05:30（北京时间）各同步一次；依赖 OBS 上 `holiday/{年份}.json`。
> - `beat.biz.exchange.*` 控制汇率功能、缓存 TTL、月度配额保护与预热币种。
> - `beat.biz.feedback.mail-enabled` 控制反馈邮件开关，SMTP 凭据只从环境变量读取。
> - `beat.biz.rate-limit.*` 控制免登录公开接口的按 IP 限流。

打包部署：

```bash
mvn clean package -DskipTests
java -jar target/app.jar
```

> 已有库升级：执行 `sql/upgrade-prv009.sql`（云同步同意相关字段），再执行 `sql/schema-phase2.sql` 创建二期表（`beat_holiday`、`beat_city_benchmark`、`beat_feedback_attachment`）。
> 二期接口依赖已有数据：节假日由同步任务从 OBS 导入；城市基准数据需要按业务数据导入 `beat_city_benchmark` 表；汇率数据由定时任务写入 Redis。
> 三期现有库升级：确认已有一期、二期结构后执行 `sql/schema-phase3.sql`。该脚本只创建三期新增表并初始化积分商城的 1 天/7 天会员商品；UI 皮肤商品保持关闭，待价格和款式确认后再启用。执行前应先备份数据库。
> 开发者联调会员权益：三期 SQL 末尾提供了注释状态的永久会员更新语句。接口文档和后端联调期间，开发者账号须为终身 VIP；确认开发者 `user_id` 后，可直接在数据库执行该更新语句对应的 SQL。

### 配置

敏感项全部走环境变量，**不要写进仓库**。

| 环境变量 | 说明 | 默认值 |
|---|---|---|
| `DB_HOST` / `DB_PORT` / `DB_NAME` | 数据库地址 | `127.0.0.1` / `3306` / `beat_pay` |
| `DB_USER` / `DB_PASSWORD` | 数据库账号 | `beat_app` / 空 |
| `DB_SSL` | 是否启用 SSL | `false` |
| `JWT_SECRET` | JWT 签名密钥，**必填**，≥ 32 字节 | — |
| `HUAWEI_CLIENT_ID` / `HUAWEI_CLIENT_SECRET` | 华为账号凭据 | — |
| `HUAWEI_TOKEN_URL` / `HUAWEI_USERINFO_URL` | 华为接口地址 | — |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` / `REDIS_DB` | Redis 地址（汇率缓存、公开接口限流） | `127.0.0.1` / `6379` / 空 / `0` |
| `HUAWEI_OBS_AK` / `HUAWEI_OBS_SK` | 华为云 OBS 凭据（节假日文件、反馈附件） | — |
| `ERA_API_KEY` | ExchangeRate-API Key | — |
| `FRANKFURTER_URL` / `ERA_URL` | 汇率上游接口地址 | 官方地址 |
| `FEEDBACK_SMTP_*` / `FEEDBACK_MAIL_TO` | 反馈邮件 SMTP 与收件人 | 见 `.env.example` |

业务参数（同步批量上限、冷静期天数、计时容差、幂等记录保留期、节假日同步、汇率缓存与配额、反馈邮件开关、公开接口限流等）在 `application.yml` 的 `beat.biz` 下。

### 接口概览

统一前缀 `/api`，版本段写在控制器上：一期为 `/api/v1`，二期为 `/api/v2`。统一返回 `Result`，错误码见 `ErrorCode`。

<details>
<summary>展开查看一期、二期 39 个已实现接口</summary>

**一期 `/api/v1`（32 个）**

| 模块 | 方法与路径 |
|---|---|
| 认证（4） | `POST /auth/huawei/login`、`POST /auth/token/refresh`、`POST /auth/logout`、`POST /auth/logout-all` |
| 用户（2） | `GET /users/me`、`DELETE /users/me` |
| 设备（3） | `PUT /devices/current`、`GET /devices`、`DELETE /devices/{deviceId}` |
| 同步（6） | `POST /sync/push`、`GET /sync/pull`、`GET /sync/status`、`GET /sync/consent`、`PUT /sync/consent`、`DELETE /sync/data` |
| 计时（6） | `GET /timer/sessions/current`、`POST /timer/sessions`，以及 `/timer/sessions/{id}/` 下的 `pause`、`resume`、`stop`、`cancel` |
| 迁移（4） | `POST /migrations`、`POST /migrations/{id}/batches`、`GET /migrations/{id}`、`POST /migrations/{id}/commit` |
| 只读查询（7） | `GET /settings`、`/work-records`、`/work-records/{recordId}`、`/goals`、`/schedules`、`/payrolls`、`/notifications` |

**二期 `/api/v2`（7 个）**

| 模块 | 方法与路径 | 鉴权 |
|---|---|---|
| 配置下发（3） | `GET /config/holidays`、`GET /config/city-benchmarks`、`GET /config/exchange-rates` | 节假日与汇率表免登录（限流）；城市基准需登录 |
| 汇率工具（1） | `GET /tools/exchange` | 免登录（限流） |
| 统计（1） | `GET /stats/summary` | 登录 + 同步同意 |
| 反馈（2） | `POST /feedback/attachments`（multipart）、`POST /feedback` | 登录 |

> `GET /config/holidays`、`GET /config/city-benchmarks` 支持 `knownVersion` 参数，数据未变化时返回 `304`。

</details>

**三期 `/v3`（11 个骨架接口，业务逻辑待实现）**

| 模块 | 方法与路径 |
|---|---|
| 会员与 IAP | `GET /membership`、`POST /membership/purchase-confirmations`、`POST /iap/notifications` |
| 积分 | `GET /points`、`POST /points/check-ins`、`GET /points/store`、`POST /points/redemptions` |
| 工具箱 | `GET /leave/compensatory`、`GET /leave/annual`、`GET /reimbursements`、`GET /salary-scenarios` |

> 上述 `/v3` 是当前骨架控制器的映射路径；正式接口版本前缀、请求响应结构和业务规则仍需按三期接口设计确认。

### 目录结构

```
sql/                   建表脚本（schema.sql 一期 / schema-phase2.sql 二期 / schema-phase3.sql 三期 / upgrade-*.sql 升级）
src/main/java/com/beat/pay/
├── common/            Result、ErrorCode、BizException、全局异常处理、RequestIdFilter
├── config/            MyBatis-Plus、WebMvc、JWT / 华为 / OBS / 业务参数配置
├── security/          JwtUtil、AuthInterceptor、ConsentInterceptor、RateLimitInterceptor、UserContext
├── client/            华为账号服务客户端、Frankfurter / ExchangeRate-API 汇率客户端
├── controller/        一期、二期业务控制器及三期骨架控制器
├── service/ + impl/   服务接口与实现（同步、计时、迁移是核心；二期为配置、汇率、统计、反馈）
├── entity/ mapper/    已实现表对应的实体与 Mapper；三期表结构已准备，实体与业务实现待开发
├── dto/ model/ enums/ 请求响应对象、JSON 列值对象、枚举
├── validator/         同步载荷校验
├── util/              PricingUtil（计价）、IdempotencyHelper、HuaweiOBSOperator 等
└── job/               注销清理、同步清理、节假日同步、汇率刷新（定时任务）
src/test/              PricingUtil、IdempotencyHelper、SyncPayloadValidator、MigrationServiceImpl、TimerServiceImpl 测试
```

## 开发约定

给后续改代码的人：以下约定是实现里反复踩过的坑，改动相关逻辑前请先读一遍。

1. **越权防护**：业务实体主键是客户端生成的 UUID，带 `user_id` 的实体**禁止**直接 `selectById / updateById / deleteById`，一律用 `LambdaQueryWrapper` 同时带 `user_id`；用户 ID 只取自 `UserContext.userId()`（来自 Token，不信任请求参数）。
2. **版本与删除**：不使用 MyBatis-Plus 的 `@Version` / `@TableLogic`，版本号和墓碑由同步服务显式控制。
3. **金额与时间**：金额、费率一律整数“分”，时长用毫秒，时间点用毫秒时间戳（UTC）；计价统一走 `PricingUtil`（四舍五入到分）。
4. **计时互斥**：由 `beat_timer_session` 的生成列 `active_flag` 加唯一索引 `(user_id, active_flag)` 保证。开始计时时捕获唯一键冲突，再查询占用会话并返回 `50001`。
5. **同步游标**：`beat_sync_change.id` 自增作为游标。并发事务可能乱序提交，Push 时在事务内对用户行加锁（`SELECT ... FOR UPDATE`）串行化，避免 Pull 漏数据。
6. **幂等**：请求级、变更级、迁移批次级统一落 `beat_sync_receipt`，用 `receipt_type` 区分。
7. **授权码一次性**：华为授权码换取失败即抛 `20006`，不重试；日志中不打印 Token、授权码、`client_secret`。
8. **公开接口**：只有节假日、汇率表、汇率换算免登录，必须同时在 `WebMvcConfig.PUBLIC_PATHS` 和限流拦截器中体现；新增公开接口前先评估限流与滥用风险。
9. **外部依赖降级**：汇率、OBS、SMTP 等外部调用失败时只记录告警并返回可理解的业务错误，不能让异常细节或第三方报文透给客户端；Redis 不可用时限流放行。
10. **二期数据版本**：节假日与城市基准下发必须带 `dataVersion`，客户端版本一致时返回 `304`；新增配置类接口时沿用该约定。

## 开发状态

- 一期 32 个接口（`/api/v1`）均已实现：登录、同步、计时、迁移、查询与注销/同步清理定时任务。
- 二期 7 个接口（`/api/v2`）已实现：节假日与城市基准下发、汇率表、汇率换算、工时统计汇总、反馈附件上传与反馈邮件；配套节假日同步与汇率刷新定时任务。
- 三期后端骨架已建立：11 个 `/v3` 路由、IAP 客户端接口与 TODO 实现，以及 `sql/schema-phase3.sql`；会员发放、积分规则、台账、报销与计薪方案业务逻辑尚未实现。
- 云备份导出未在本期范围，相关接口骨架已移除；`/v2/backup/**` 仅保留在同意拦截器路径配置中，待后续实现。
- 单元测试覆盖 `PricingUtil`、`IdempotencyHelper`、`SyncPayloadValidator`、`MigrationServiceImpl`、`TimerServiceImpl`；同步与计时的集成测试、二期接口测试待补充。

## 许可证

本项目代码基于 [Apache License 2.0](LICENSE) 开源。

名称"Beat计薪"、App 图标与截图不在授权范围内，保留所有权利。
