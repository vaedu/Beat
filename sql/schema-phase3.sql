-- =====================================================================
-- Beat计薪 三期数据表（MySQL 8.0+）
-- 前置：已执行 sql/schema.sql 与 sql/schema-phase2.sql
-- 新建三期表；唯一改动旧表的是文件末尾给 beat_work_record 加一列。
-- 所有时间点使用毫秒级 Unix 时间戳（UTC）；金额使用整数分；
-- 请在每个用户数据查询中同时限定 user_id。业务表不建外键，沿用现有仓库约定。
-- =====================================================================

USE beat_pay;

-- 会员与 IAP
CREATE TABLE IF NOT EXISTS beat_membership_grant (
  id BIGINT NOT NULL COMMENT '雪花ID',
  user_id BIGINT NOT NULL,
  source_type VARCHAR(16) NOT NULL COMMENT 'IAP/POINTS/ADMIN',
  source_id VARCHAR(256) NOT NULL COMMENT '购买订单号/兑换ID/人工备注键',
  duration_unit VARCHAR(16) NOT NULL COMMENT 'MONTH/YEAR/DAY/PERMANENT',
  duration_value INT NOT NULL DEFAULT 0,
  granted_at BIGINT NOT NULL,
  revoked_at BIGINT NULL COMMENT '退款撤销时间',
  PRIMARY KEY (id),
  UNIQUE KEY uk_source (source_type, source_id),
  KEY idx_user_granted (user_id, granted_at)
) ENGINE=InnoDB COMMENT='会员权益发放记录（权益的唯一依据）';

CREATE TABLE IF NOT EXISTS beat_membership (
  user_id BIGINT NOT NULL,
  permanent TINYINT(1) NOT NULL DEFAULT 0,
  expires_at BIGINT NULL COMMENT '永久或从未开通时为 NULL',
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (user_id),
  KEY idx_expiry (expires_at)
) ENGINE=InnoDB COMMENT='由发放记录重算出的当前权益缓存';

CREATE TABLE IF NOT EXISTS beat_iap_order (
  id BIGINT NOT NULL COMMENT '雪花ID',
  user_id BIGINT NOT NULL,
  purchase_order_id VARCHAR(256) NOT NULL,
  purchase_token VARCHAR(512) NOT NULL COMMENT '禁止写入日志',
  product_id VARCHAR(128) NOT NULL,
  purchase_kind VARCHAR(24) NOT NULL COMMENT 'NON_CONSUMABLE/NON_RENEWING',
  environment VARCHAR(10) NOT NULL COMMENT 'NORMAL/SANDBOX',
  amount_cents BIGINT NOT NULL COMMENT '实付（分）',
  currency CHAR(3) NOT NULL DEFAULT 'CNY',
  order_status VARCHAR(16) NOT NULL COMMENT 'PAID/DELIVERED/REFUNDED',
  points_awarded BIGINT NOT NULL DEFAULT 0,
  points_frozen BIGINT NOT NULL DEFAULT 0,
  purchased_at BIGINT NOT NULL,
  delivered_at BIGINT NULL,
  refunded_at BIGINT NULL,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_purchase_order (purchase_order_id),
  UNIQUE KEY uk_purchase_token (purchase_token),
  KEY idx_user_created (user_id, created_at)
) ENGINE=InnoDB COMMENT='华为 IAP 订单';

CREATE TABLE IF NOT EXISTS beat_iap_refund (
  id BIGINT NOT NULL,
  refund_batch_no VARCHAR(128) NOT NULL,
  purchase_order_id VARCHAR(256) NOT NULL,
  user_id BIGINT NULL COMMENT '订单尚未上报时为空',
  status VARCHAR(16) NOT NULL COMMENT 'REQUESTED/REFUNDED/RELEASED（审核在华为侧）',
  reason VARCHAR(500) NULL,
  amount_cents BIGINT NULL,
  requested_at BIGINT NOT NULL,
  released_at BIGINT NULL COMMENT '确认未退款后解冻',
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_batch_order (refund_batch_no, purchase_order_id),
  KEY idx_order (purchase_order_id),
  KEY idx_status (status, requested_at)
) ENGINE=InnoDB COMMENT='退款申请与积分冻结';

CREATE TABLE IF NOT EXISTS beat_iap_notification (
  id BIGINT NOT NULL,
  event_key CHAR(64) NOT NULL COMMENT '通知内容 SHA-256，幂等去重',
  notification_type VARCHAR(64) NULL,
  notification_subtype VARCHAR(64) NULL,
  environment VARCHAR(10) NULL,
  purchase_order_id VARCHAR(256) NULL,
  process_status VARCHAR(16) NOT NULL COMMENT 'RECEIVED/SUCCEEDED/FAILED/IGNORED',
  retry_count INT NOT NULL DEFAULT 0,
  last_error_code VARCHAR(64) NULL,
  payload TEXT NULL COMMENT '验签通过的原文，处理成功后清空，供失败重试',
  received_at BIGINT NOT NULL,
  processed_at BIGINT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_event_key (event_key),
  KEY idx_status (process_status, received_at)
) ENGINE=InnoDB COMMENT='IAP 回调收件箱';

CREATE TABLE IF NOT EXISTS beat_membership_product (
  product_id     VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'AGC 商品ID，区分大小写',
  kind           VARCHAR(24)  NOT NULL COMMENT 'NON_RENEWING/NON_CONSUMABLE',
  duration_unit  VARCHAR(16)  NOT NULL COMMENT 'MONTH/YEAR/DAY/PERMANENT',
  duration_value INT          NOT NULL DEFAULT 0,
  sort_order     INT          NOT NULL DEFAULT 0,
  enabled        TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '是否在售；停用不影响已付款订单发货（VIP_TEST 除外）',
  sale_end_at    BIGINT       NULL COMMENT '停售时间（毫秒）',
  created_at     BIGINT       NOT NULL,
  updated_at     BIGINT       NOT NULL,
  PRIMARY KEY (product_id)
) ENGINE=InnoDB COMMENT='会员商品（价格由华为返回，不存库）';

INSERT INTO beat_membership_product
  (product_id,kind,duration_unit,duration_value,sort_order,enabled,sale_end_at,created_at,updated_at)
VALUES
  ('VIP_1M','NON_RENEWING','MONTH',1,10,1,NULL,UNIX_TIMESTAMP()*1000,UNIX_TIMESTAMP()*1000),
  ('VIP_1Y','NON_RENEWING','YEAR',1,20,1,NULL,UNIX_TIMESTAMP()*1000,UNIX_TIMESTAMP()*1000),
  ('VIP_Per','NON_CONSUMABLE','PERMANENT',0,30,1,NULL,UNIX_TIMESTAMP()*1000,UNIX_TIMESTAMP()*1000),
  ('VIP_XF','NON_CONSUMABLE','PERMANENT',0,40,0,NULL,UNIX_TIMESTAMP()*1000,UNIX_TIMESTAMP()*1000),
  ('VIP_TEST','NON_RENEWING','DAY',1,90,0,NULL,UNIX_TIMESTAMP()*1000,UNIX_TIMESTAMP()*1000)
ON DUPLICATE KEY UPDATE product_id=product_id;

-- 积分
CREATE TABLE IF NOT EXISTS beat_points_account (
  user_id BIGINT NOT NULL,
  balance BIGINT NOT NULL DEFAULT 0 COMMENT '总余额，退款扣回后可为负',
  frozen BIGINT NOT NULL DEFAULT 0 COMMENT '退款审核中冻结；可用=balance-frozen',
  cycle_day TINYINT NOT NULL DEFAULT 0 COMMENT '0 或 1..30',
  last_checkin_date DATE NULL COMMENT '服务端北京时间',
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (user_id)
) ENGINE=InnoDB COMMENT='积分账户';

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
  id BIGINT NOT NULL COMMENT '雪花ID',
  user_id BIGINT NOT NULL,
  checkin_date DATE NOT NULL COMMENT '服务端北京时间',
  client_date DATE NULL COMMENT '客户端上报，仅排查用',
  cycle_day TINYINT NOT NULL,
  vip_at_checkin TINYINT(1) NOT NULL DEFAULT 0,
  daily_points SMALLINT NOT NULL,
  milestone_points SMALLINT NOT NULL DEFAULT 0,
  total_points SMALLINT NOT NULL,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_date (user_id, checkin_date)
) ENGINE=InnoDB COMMENT='签到记录';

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
  grant_id           BIGINT       NULL COMMENT '会员权益发放记录ID',
  idempotency_key    VARCHAR(64)  NOT NULL,
  created_at         BIGINT       NOT NULL,
  completed_at       BIGINT       NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_idempotency (user_id, idempotency_key),
  KEY idx_user_created (user_id, created_at),
  KEY idx_status_created (status, created_at)
) ENGINE=InnoDB COMMENT='积分商城兑换记录（三期）';

CREATE TABLE IF NOT EXISTS beat_user_skin (
  user_id BIGINT NOT NULL,
  skin_code VARCHAR(64) NOT NULL,
  redemption_id BIGINT NOT NULL,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (user_id, skin_code)
) ENGINE=InnoDB COMMENT='已兑换皮肤';

-- 以下为云同步实体（经 /v1/sync/push、pull 读写），列与一期同步表一致
CREATE TABLE IF NOT EXISTS beat_leave_grant (
  id CHAR(36) NOT NULL,
  user_id BIGINT NOT NULL,
  version INT NOT NULL DEFAULT 1,
  deleted TINYINT(1) NOT NULL DEFAULT 0,
  client_updated_at BIGINT NULL,
  origin_device_id VARCHAR(64) NULL,
  leave_type VARCHAR(16) NOT NULL COMMENT 'COMPENSATORY/ANNUAL',
  quantity INT NOT NULL COMMENT '调休=分钟；年假=半天数',
  granted_on DATE NOT NULL,
  expires_on DATE NULL,
  source_record_id CHAR(36) NULL COMMENT '来源加班记录',
  note VARCHAR(500) NULL,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (id),
  KEY idx_user_type (user_id, leave_type, expires_on)
) ENGINE=InnoDB COMMENT='调休/年假额度';

CREATE TABLE IF NOT EXISTS beat_leave_usage (
  id CHAR(36) NOT NULL,
  user_id BIGINT NOT NULL,
  version INT NOT NULL DEFAULT 1,
  deleted TINYINT(1) NOT NULL DEFAULT 0,
  client_updated_at BIGINT NULL,
  origin_device_id VARCHAR(64) NULL,
  leave_type VARCHAR(16) NOT NULL,
  quantity INT NOT NULL,
  start_at BIGINT NOT NULL,
  end_at BIGINT NOT NULL,
  allocations JSON NOT NULL COMMENT '[{grantId,quantity}]，撤销时原路退回',
  revoked TINYINT(1) NOT NULL DEFAULT 0,
  note VARCHAR(500) NULL,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (id),
  KEY idx_user_type (user_id, leave_type, start_at)
) ENGINE=InnoDB COMMENT='假期使用记录';

CREATE TABLE IF NOT EXISTS beat_reimbursement (
  id CHAR(36) NOT NULL,
  user_id BIGINT NOT NULL,
  version INT NOT NULL DEFAULT 1,
  deleted TINYINT(1) NOT NULL DEFAULT 0,
  client_updated_at BIGINT NULL,
  origin_device_id VARCHAR(64) NULL,
  category VARCHAR(64) NOT NULL,
  amount_cents BIGINT NOT NULL,
  expense_date DATE NOT NULL,
  status VARCHAR(16) NOT NULL COMMENT 'PENDING/IN_PROGRESS/PARTIAL/RECEIVED/CANCELLED',
  receipts JSON NULL COMMENT '分笔到账 [{date,amountCents}]',
  description VARCHAR(500) NULL,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (id),
  KEY idx_user_date (user_id, expense_date)
) ENGINE=InnoDB COMMENT='报销';

CREATE TABLE IF NOT EXISTS beat_salary_item (
  id CHAR(36) NOT NULL,
  user_id BIGINT NOT NULL,
  version INT NOT NULL DEFAULT 1,
  deleted TINYINT(1) NOT NULL DEFAULT 0,
  client_updated_at BIGINT NULL,
  origin_device_id VARCHAR(64) NULL,
  item_type VARCHAR(24) NOT NULL COMMENT 'PERFORMANCE/BONUS/CUSTOM_INCOME/LATE/EARLY_LEAVE/LEAVE/OTHER_DEDUCTION/CUSTOM_DEDUCTION',
  item_name VARCHAR(100) NOT NULL,
  amount_cents BIGINT NOT NULL COMMENT '恒为正，方向由 item_type 决定',
  occurred_on DATE NOT NULL COMMENT '发放日或扣款日',
  note VARCHAR(500) NULL,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (id),
  KEY idx_user_date (user_id, occurred_on)
) ENGINE=InnoDB COMMENT='奖金与扣款';

CREATE TABLE IF NOT EXISTS beat_subsidy_rule (
  id CHAR(36) NOT NULL,
  user_id BIGINT NOT NULL,
  version INT NOT NULL DEFAULT 1,
  deleted TINYINT(1) NOT NULL DEFAULT 0,
  client_updated_at BIGINT NULL,
  origin_device_id VARCHAR(64) NULL,
  group_id CHAR(36) NOT NULL COMMENT '同一补贴的多个生效版本',
  name VARCHAR(100) NOT NULL,
  method VARCHAR(16) NOT NULL COMMENT 'MANUAL/MONTHLY/WORKDAY/SHIFT/HOURLY',
  amount_cents BIGINT NOT NULL,
  effective_from DATE NOT NULL,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (id),
  KEY idx_user_group (user_id, group_id, effective_from)
) ENGINE=InnoDB COMMENT='补贴规则';

CREATE TABLE IF NOT EXISTS beat_payslip (
  id CHAR(36) NOT NULL,
  user_id BIGINT NOT NULL,
  version INT NOT NULL DEFAULT 1,
  deleted TINYINT(1) NOT NULL DEFAULT 0,
  client_updated_at BIGINT NULL,
  origin_device_id VARCHAR(64) NULL,
  work_month CHAR(7) NOT NULL COMMENT '工资所属月份',
  paid_date DATE NULL,
  actual_net_cents BIGINT NOT NULL,
  expected_net_cents BIGINT NULL COMMENT '核对时的预计值快照',
  items JSON NOT NULL COMMENT '[{key,name,actualCents,expectedCents}]',
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (id),
  KEY idx_user_month (user_id, work_month)
) ENGINE=InnoDB COMMENT='工资条核对';

CREATE TABLE IF NOT EXISTS beat_pay_preference (
  id CHAR(36) NOT NULL,
  user_id BIGINT NOT NULL,
  version INT NOT NULL DEFAULT 1,
  deleted TINYINT(1) NOT NULL DEFAULT 0,
  client_updated_at BIGINT NULL,
  origin_device_id VARCHAR(64) NULL,
  payday TINYINT NULL COMMENT '1..31，短月取月末',
  remind_time CHAR(5) NOT NULL DEFAULT '09:00',
  settle_day TINYINT NULL COMMENT 'NULL=自然月',
  settle_effective_from DATE NULL,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (id),
  KEY idx_user (user_id)
) ENGINE=InnoDB COMMENT='发薪日与结算周期（每用户一条）';

CREATE TABLE IF NOT EXISTS beat_salary_scenario (
  id CHAR(36) NOT NULL,
  user_id BIGINT NOT NULL,
  version INT NOT NULL DEFAULT 1,
  deleted TINYINT(1) NOT NULL DEFAULT 0,
  client_updated_at BIGINT NULL,
  origin_device_id VARCHAR(64) NULL,
  scenario_name VARCHAR(100) NOT NULL,
  inputs_json JSON NOT NULL,
  result_json JSON NULL,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (id),
  KEY idx_user_updated (user_id, updated_at)
) ENGINE=InnoDB COMMENT='薪资方案';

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

-- 按班次补贴的逐条选择（本句只能执行一次）
ALTER TABLE beat_work_record ADD COLUMN subsidy_json JSON NULL COMMENT '[{groupId,amountCents}]';

-- 开发者终身 VIP：把 123456789 换成实际 user_id 后执行
-- INSERT INTO beat_membership_grant (id,user_id,source_type,source_id,duration_unit,granted_at)
--   VALUES (900400001,123456789,'ADMIN','developer','PERMANENT',UNIX_TIMESTAMP()*1000);
-- INSERT INTO beat_membership (user_id,permanent,expires_at,updated_at)
--   VALUES (123456789,1,NULL,UNIX_TIMESTAMP()*1000)
--   ON DUPLICATE KEY UPDATE permanent=1, expires_at=NULL;
