-- =====================================================================
-- Beat计薪 三期数据表（MySQL 8.0+）
-- 前置：已执行 sql/schema.sql 与 sql/schema-phase2.sql
-- 本脚本只创建三期新增表，不修改一期/二期表。
-- 所有时间点使用毫秒级 Unix 时间戳（UTC）；金额使用整数分；
-- 请在每个用户数据查询中同时限定 user_id。业务表不建外键，沿用现有仓库约定。
-- =====================================================================

USE beat_pay;

-- ---------------------------------------------------------------------
-- 会员权益与华为 IAP 订单
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS beat_membership (
  user_id          BIGINT       NOT NULL COMMENT '用户ID；一人一条当前权益',
  tier_code        VARCHAR(20)  NOT NULL COMMENT 'MONTHLY/ANNUAL/LIFETIME/PIONEER',
  status           VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/FROZEN/EXPIRED',
  effective_at     BIGINT       NOT NULL COMMENT '权益生效时间（毫秒）',
  expires_at       BIGINT       NULL COMMENT '到期时间；永久权益为 NULL',
  permanent        TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '是否永久权益',
  source_order_id  VARCHAR(64)  NULL COMMENT '最近一次生效的 IAP 订单ID',
  created_at       BIGINT       NOT NULL,
  updated_at       BIGINT       NOT NULL,
  PRIMARY KEY (user_id),
  KEY idx_status_expiry (status, expires_at)
) ENGINE=InnoDB COMMENT='用户当前会员权益（三期）';

CREATE TABLE IF NOT EXISTS beat_iap_order (
  id                  BIGINT        NOT NULL COMMENT '雪花ID',
  user_id             BIGINT        NOT NULL,
  purchase_token      VARCHAR(512)  NOT NULL COMMENT '华为购买Token；禁止写入普通日志',
  purchase_order_id   VARCHAR(256)  NULL COMMENT '华为购买订单号',
  product_id          VARCHAR(128)  NOT NULL COMMENT '华为商品ID',
  product_type        VARCHAR(32)   NOT NULL COMMENT 'MEMBERSHIP_MONTHLY/ANNUAL/LIFETIME/PIONEER/POINTS_ITEM',
  purchase_kind       VARCHAR(24)   NOT NULL COMMENT 'CONSUMABLE/NON_CONSUMABLE/SUBSCRIPTION',
  amount_cents        BIGINT        NOT NULL COMMENT '实付金额（分）',
  currency            CHAR(3)       NOT NULL DEFAULT 'CNY',
  order_status        VARCHAR(24)   NOT NULL COMMENT 'PENDING/PAID/DELIVERED/REFUND_PENDING/REFUNDED/FAILED',
  purchased_at        BIGINT        NULL,
  delivered_at        BIGINT        NULL,
  refund_requested_at BIGINT        NULL,
  refunded_at         BIGINT        NULL,
  created_at          BIGINT        NOT NULL,
  updated_at          BIGINT        NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_purchase_token (purchase_token),
  UNIQUE KEY uk_purchase_order (purchase_order_id),
  KEY idx_user_created (user_id, created_at),
  KEY idx_user_status (user_id, order_status)
) ENGINE=InnoDB COMMENT='华为 IAP 订单与发货状态（三期）';

CREATE TABLE IF NOT EXISTS beat_iap_notification (
  id               BIGINT       NOT NULL COMMENT '雪花ID',
  event_key        CHAR(64)     NOT NULL COMMENT '通知内容摘要，用于回调幂等去重',
  event_type       VARCHAR(64)  NULL COMMENT '华为通知事件类型',
  purchase_token   VARCHAR(512) NULL COMMENT '购买Token；禁止写入普通日志',
  process_status   VARCHAR(20)  NOT NULL DEFAULT 'RECEIVED' COMMENT 'RECEIVED/PROCESSING/SUCCEEDED/FAILED',
  retry_count      INT          NOT NULL DEFAULT 0,
  last_error_code  VARCHAR(64)  NULL,
  received_at      BIGINT       NOT NULL,
  processed_at     BIGINT       NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_event_key (event_key),
  KEY idx_status_received (process_status, received_at),
  KEY idx_purchase_token (purchase_token(128))
) ENGINE=InnoDB COMMENT='华为 IAP 回调幂等与处理状态（三期；不保存原始 JWS）';

-- ---------------------------------------------------------------------
-- 积分账户、流水、签到与兑换
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS beat_points_account (
  user_id          BIGINT NOT NULL,
  balance          BIGINT NOT NULL DEFAULT 0 COMMENT '可用积分；允许为负数以记录退款后的真实扣回结果',
  current_streak   INT    NOT NULL DEFAULT 0 COMMENT '当前连续签到天数（最多按30天一轮）',
  cycle_day        TINYINT NOT NULL DEFAULT 0 COMMENT '当前30天周期位置：0或1..30',
  last_checkin_date DATE  NULL,
  created_at       BIGINT NOT NULL,
  updated_at       BIGINT NOT NULL,
  PRIMARY KEY (user_id)
) ENGINE=InnoDB COMMENT='积分账户与签到周期状态（三期）';

CREATE TABLE IF NOT EXISTS beat_points_ledger (
  id             BIGINT       NOT NULL COMMENT '雪花ID',
  user_id        BIGINT       NOT NULL,
  change_type    VARCHAR(32)  NOT NULL COMMENT 'CHECK_IN/CONSECUTIVE_BONUS/PURCHASE/REDEMPTION/REFUND/ADMIN_ADJUSTMENT',
  points_delta   BIGINT       NOT NULL COMMENT '正数入账，负数扣减',
  balance_after  BIGINT       NOT NULL COMMENT '变更后余额，可为负数',
  business_key   VARCHAR(128) NOT NULL COMMENT '业务幂等键，例如订单ID或签到日期',
  description    VARCHAR(255) NULL,
  created_at     BIGINT       NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_business (user_id, change_type, business_key),
  KEY idx_user_created (user_id, created_at)
) ENGINE=InnoDB COMMENT='积分变更流水（三期）';

CREATE TABLE IF NOT EXISTS beat_points_checkin (
  id               BIGINT      NOT NULL COMMENT '雪花ID',
  user_id          BIGINT      NOT NULL,
  checkin_date     DATE        NOT NULL COMMENT '按用户设备本地日期记账',
  cycle_day        TINYINT     NOT NULL COMMENT '30天周期内第几天（1..30）',
  vip_at_checkin   TINYINT(1)  NOT NULL DEFAULT 0,
  daily_points     SMALLINT    NOT NULL DEFAULT 5 COMMENT '基础5分；会员基础签到加成20%后为6分',
  milestone_points SMALLINT    NOT NULL DEFAULT 0 COMMENT '第7/15/30天额外10/20/30分；不参与会员加成',
  total_points     SMALLINT    NOT NULL COMMENT '本次实际入账积分',
  created_at       BIGINT      NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_date (user_id, checkin_date),
  UNIQUE KEY uk_user_cycle_day (user_id, checkin_date, cycle_day),
  KEY idx_user_created (user_id, created_at)
) ENGINE=InnoDB COMMENT='每日签到记录（三期；不支持补签）';

CREATE TABLE IF NOT EXISTS beat_points_product (
  id               BIGINT        NOT NULL COMMENT '雪花ID',
  product_code     VARCHAR(64)   NOT NULL,
  product_type     VARCHAR(24)   NOT NULL COMMENT 'MEMBERSHIP_DURATION/UI_SKIN',
  name             VARCHAR(100)  NOT NULL,
  points_cost      INT           NULL COMMENT '积分价格；未定价商品为 NULL 且不可兑换',
  duration_days    SMALLINT      NULL COMMENT '会员时长：1或7；皮肤为空',
  skin_code        VARCHAR(64)   NULL COMMENT '皮肤标识；皮肤确定后填写',
  permanent        TINYINT(1)    NOT NULL DEFAULT 1 COMMENT '兑换的皮肤永久拥有',
  enabled          TINYINT(1)    NOT NULL DEFAULT 0,
  sort_order       INT           NOT NULL DEFAULT 0,
  created_at       BIGINT        NOT NULL,
  updated_at       BIGINT        NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_product_code (product_code),
  KEY idx_enabled_sort (enabled, sort_order)
) ENGINE=InnoDB COMMENT='积分商城商品（三期；皮肤积分价待定）';

CREATE TABLE IF NOT EXISTS beat_points_redemption (
  id                 BIGINT       NOT NULL COMMENT '雪花ID',
  user_id            BIGINT       NOT NULL,
  product_id         BIGINT       NOT NULL,
  product_code       VARCHAR(64)  NOT NULL,
  points_cost        INT          NOT NULL,
  status             VARCHAR(20)  NOT NULL COMMENT 'PENDING/SUCCEEDED/FAILED/CANCELLED',
  resulting_order_id BIGINT       NULL COMMENT '权益兑换生成的会员订单/发放记录ID',
  idempotency_key    VARCHAR(64)  NOT NULL,
  created_at         BIGINT       NOT NULL,
  completed_at       BIGINT       NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_idempotency (user_id, idempotency_key),
  KEY idx_user_created (user_id, created_at),
  KEY idx_status_created (status, created_at)
) ENGINE=InnoDB COMMENT='积分商城兑换记录（三期）';

-- ---------------------------------------------------------------------
-- 工具箱与计薪扩展
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS beat_leave_ledger (
  id                BIGINT       NOT NULL COMMENT '雪花ID',
  user_id           BIGINT       NOT NULL,
  leave_type        VARCHAR(24)  NOT NULL COMMENT 'COMPENSATORY/ANNUAL',
  entry_type        VARCHAR(24)  NOT NULL COMMENT 'GRANT/USE/ADJUST/EXPIRE',
  minutes_delta     INT          NOT NULL COMMENT '分钟；增加为正、使用或过期为负',
  occurred_at       BIGINT       NOT NULL COMMENT '用户选择的发生时间，精确到分钟',
  source_record_id  VARCHAR(64)  NULL COMMENT '关联加班记录、请假记录或导入记录',
  note              VARCHAR(500) NULL,
  created_at        BIGINT       NOT NULL,
  updated_at        BIGINT       NOT NULL,
  PRIMARY KEY (id),
  KEY idx_user_type_time (user_id, leave_type, occurred_at),
  KEY idx_user_source (user_id, source_record_id)
) ENGINE=InnoDB COMMENT='调休与年假台账流水（三期；两类接口共用账本）';

CREATE TABLE IF NOT EXISTS beat_reimbursement (
  id             BIGINT        NOT NULL COMMENT '雪花ID',
  user_id        BIGINT        NOT NULL,
  category       VARCHAR(64)   NOT NULL,
  amount_cents   BIGINT        NOT NULL COMMENT '报销金额（分）',
  expense_date   DATE          NOT NULL,
  status         VARCHAR(20)   NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/SUBMITTED/APPROVED/REJECTED/PAID/CANCELLED',
  description    VARCHAR(500)  NULL,
  attachment_key VARCHAR(512)  NULL COMMENT '可选凭证存储标识；无附件时为空',
  created_at     BIGINT        NOT NULL,
  updated_at     BIGINT        NOT NULL,
  PRIMARY KEY (id),
  KEY idx_user_expense (user_id, expense_date),
  KEY idx_user_status (user_id, status)
) ENGINE=InnoDB COMMENT='报销记录（三期）';

CREATE TABLE IF NOT EXISTS beat_salary_income_item (
  id               BIGINT        NOT NULL COMMENT '雪花ID',
  user_id          BIGINT        NOT NULL,
  item_type        VARCHAR(24)   NOT NULL COMMENT 'PERFORMANCE/BONUS',
  item_name        VARCHAR(100)  NOT NULL COMMENT '默认奖项或用户自定义名称',
  income_month     DATE          NOT NULL COMMENT '归属月份，统一存该月1日；年终奖归属实际计入月份',
  amount_cents     BIGINT        NOT NULL COMMENT '收入金额（分）',
  paid_at          BIGINT        NULL COMMENT '实际到账时间（可空）',
  note             VARCHAR(500)  NULL,
  created_at       BIGINT        NOT NULL,
  updated_at       BIGINT        NOT NULL,
  PRIMARY KEY (id),
  KEY idx_user_month (user_id, income_month),
  KEY idx_user_type (user_id, item_type)
) ENGINE=InnoDB COMMENT='绩效与奖金收入（三期；参与当月及全年收入统计）';

CREATE TABLE IF NOT EXISTS beat_salary_scenario (
  id             BIGINT        NOT NULL COMMENT '雪花ID',
  user_id        BIGINT        NOT NULL,
  scenario_name  VARCHAR(100)  NOT NULL,
  inputs_json    JSON          NOT NULL COMMENT '前端计算场景输入快照',
  result_json    JSON          NULL COMMENT '计算结果快照，可由服务端重算后写入',
  created_at     BIGINT        NOT NULL,
  updated_at     BIGINT        NOT NULL,
  PRIMARY KEY (id),
  KEY idx_user_updated (user_id, updated_at)
) ENGINE=InnoDB COMMENT='计薪工具方案保存（三期）';

-- ---------------------------------------------------------------------
-- 初始化已确认的积分商城商品。UI 皮肤商品先保持关闭，价格与皮肤款式确认后再启用。
-- points_cost = 300/700 分别对应 1 天/7 天会员；商品 ID 由后端部署时生成。
-- ---------------------------------------------------------------------
INSERT INTO beat_points_product
  (id, product_code, product_type, name, points_cost, duration_days, skin_code, permanent, enabled, sort_order, created_at, updated_at)
VALUES
  (900300001, 'MEMBERSHIP_1_DAY', 'MEMBERSHIP_DURATION', '会员1天', 300, 1, NULL, 0, 1, 10, UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000, UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000),
  (900300002, 'MEMBERSHIP_7_DAYS', 'MEMBERSHIP_DURATION', '会员7天', 700, 7, NULL, 0, 1, 20, UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000, UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000),
  (900300003, 'UI_SKIN_TBD', 'UI_SKIN', 'UI皮肤（待定）', NULL, NULL, NULL, 1, 0, 30, UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000, UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000)
ON DUPLICATE KEY UPDATE product_code = VALUES(product_code);

-- 开发联调：正式确定开发者 user_id 后，执行以下语句授予终身 VIP。
-- INSERT INTO beat_membership
--   (user_id, tier_code, status, effective_at, expires_at, permanent, source_order_id, created_at, updated_at)
-- VALUES
--   (123456789, 'LIFETIME', 'ACTIVE', UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000,
--    NULL, 1, NULL, UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000, UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000)
-- ON DUPLICATE KEY UPDATE
--   tier_code = 'LIFETIME', status = 'ACTIVE', permanent = 1,
--   expires_at = NULL, updated_at = UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000;
