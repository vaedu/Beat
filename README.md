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

## 整体架构

```mermaid
flowchart LR
    App["Beat计薪 App<br/>HarmonyOS / ArkTS"] -->|HTTPS| Nginx
    Nginx --> API["Spring Boot 后端<br/>/api/v1"]
    API --> DB[("MySQL")]
    API -->|授权码换 UnionID| Huawei["华为账号服务"]
    Job["定时任务<br/>注销清理 / 同步清理"] --> DB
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

## 关于本仓库

本仓库是 Beat计薪 的 **后端服务**：一个 Spring Boot 单体应用，提供 **32 个 REST 接口**（前缀 `/api/v1`）。

\> 配套的 HarmonyOS 客户端（ArkTS）见 [vaedu/beat-app](https://github.com/vaedu/beat-app)，两个仓库共用 `/api/v1` 这套接口约定。

| 模块 | 说明 |
|---|---|
| 华为账号登录 | 授权码换取身份，以 **UnionID** 作为账号唯一键（OpenID 会随系统版本、包名、签名变化）；Access Token 30 分钟，Refresh Token 30 天滚动，轮换并检测重放 |
| 云端同步 | 工时记录、设置、目标、排班、台账、通知的增量同步；游标式 Pull；工时记录冲突时保留双方（生成冲突副本），目标等实体按较新者生效；墓碑保留 90 天 |
| 同步同意 | 隐私政策版本升级后需重新同意；支持撤回与清除云端数据 |
| 计时会话 | 开始 / 暂停 / 继续 / 结束 / 取消；同一账号同一时刻只允许一个进行中的计时，跨设备互斥 |
| 游客数据迁移 | 分批上传、校验、一次性提交到账号 |
| 账号注销 | 7 天冷静期，15 个工作日内完成数据清理（定时任务） |

请求链路上的拦截器：`RequestIdFilter`（链路 ID）→ `AuthInterceptor`（JWT 校验）→ `ConsentInterceptor`（业务数据接口校验同步同意，未同意返回 `20009`）。

### 技术栈

Java 17 · Spring Boot 4.2 · Jackson 3（`tools.jackson`，Boot 4 默认 JSON 栈，业务代码全面使用；MyBatis-Plus JSON 列走 `Jackson3TypeHandler`） · MyBatis-Plus 3.5 · MySQL 8 · JJWT 0.13 · Hutool · Lombok · Maven

### 快速开始

**环境要求**：JDK 17+、Maven 3.9+、MySQL 8

```bash
# 1. 建库建表（本期 15 张表）
mysql -uroot -p < sql/schema.sql

# 2. 配置环境变量（完整列表见 .env.example）
export DB_PASSWORD=your_db_password
export JWT_SECRET=$(openssl rand -base64 48)   # 至少 32 字节
export HUAWEI_CLIENT_ID=...
export HUAWEI_CLIENT_SECRET=...
export HUAWEI_TOKEN_URL=...                     # 以华为官方文档为准
export HUAWEI_USERINFO_URL=...

# 3. 启动，默认端口 8080
mvn spring-boot:run
```

打包部署：

```bash
mvn clean package -DskipTests
java -jar target/app.jar
```

> 已有库升级：执行 `sql/upgrade-prv009.sql`（云同步同意相关字段）。
> `sql/schema-phase2.sql` 是二批功能的表，本期**不要执行**。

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

业务参数（同步批量上限、冷静期天数、计时容差、幂等记录保留期等）在 `application.yml` 的 `beat.biz` 下。

### 接口概览

统一前缀 `/api/v1`，统一返回 `Result`，错误码见 `ErrorCode`。

<details>
<summary>展开查看 32 个接口</summary>

| 模块 | 方法与路径 |
|---|---|
| 认证（4） | `POST /auth/huawei/login`、`POST /auth/token/refresh`、`POST /auth/logout`、`POST /auth/logout-all` |
| 用户（2） | `GET /users/me`、`DELETE /users/me` |
| 设备（3） | `PUT /devices/current`、`GET /devices`、`DELETE /devices/{deviceId}` |
| 同步（6） | `POST /sync/push`、`GET /sync/pull`、`GET /sync/status`、`GET /sync/consent`、`PUT /sync/consent`、`DELETE /sync/data` |
| 计时（6） | `GET /timer/sessions/current`、`POST /timer/sessions`，以及 `/timer/sessions/{id}/` 下的 `pause`、`resume`、`stop`、`cancel` |
| 迁移（4） | `POST /migrations`、`POST /migrations/{id}/batches`、`GET /migrations/{id}`、`POST /migrations/{id}/commit` |
| 只读查询（7） | `GET /settings`、`/work-records`、`/work-records/{recordId}`、`/goals`、`/schedules`、`/payrolls`、`/notifications` |

</details>

### 目录结构

```
sql/                   建表脚本（schema.sql 本期 / schema-phase2.sql 二批 / upgrade-*.sql 升级）
src/main/java/com/beat/pay/
├── common/            Result、ErrorCode、BizException、全局异常处理、RequestIdFilter
├── config/            MyBatis-Plus、WebMvc、JWT / 华为 / 业务参数配置
├── security/          JwtUtil、AuthInterceptor、ConsentInterceptor、UserContext
├── client/            华为账号服务客户端
├── controller/        7 个控制器
├── service/ + impl/   服务接口与实现（同步、计时、迁移是核心）
├── entity/ mapper/    15 个实体与 Mapper，与建表脚本逐字段对应
├── dto/ model/ enums/ 请求响应对象、JSON 列值对象、枚举
├── validator/         同步载荷校验
├── util/              PricingUtil（计价）、IdempotencyHelper 等
└── job/               注销清理、同步清理（定时任务）
src/test/              PricingUtilTest、MigrationServiceImplTest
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

## 开发状态

- 后端本期 32 个接口均已实现，包含登录、同步、计时、迁移、查询与定时任务。
- 单元测试目前覆盖计价与迁移；同步与计时的集成测试待补充。
- 二批功能（统计对账、备份导出、节假日下发、城市数据、反馈附件）尚未开始。
- ## 许可证

本项目代码基于 [Apache License 2.0](LICENSE) 开源。

名称"Beat计薪"、App 图标与截图不在授权范围内，保留所有权利。
