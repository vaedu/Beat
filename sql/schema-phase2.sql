-- =====================================================================
-- 二批预留表（本期不要执行）
-- =====================================================================
USE beat_pay;

-- 对应接口 API-CFG-01（节假日兜底/下发）；本期使用 App 内置 JSON，不需要此表
CREATE TABLE IF NOT EXISTS beat_holiday (
  id           BIGINT       NOT NULL AUTO_INCREMENT,
  year         SMALLINT     NOT NULL,
  holiday_date DATE         NOT NULL,
  type         VARCHAR(20)  NOT NULL COMMENT 'HOLIDAY / MAKEUP_WORKDAY',
  name         VARCHAR(50)  NULL,
  data_version VARCHAR(32)  NOT NULL,
  created_at   BIGINT       NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_date (holiday_date),
  KEY idx_year (year)
) ENGINE=InnoDB COMMENT='节假日与调休（二批）';

-- 对应 API-CFG-02（工作性价比城市参考数据下发，CFG-002）
CREATE TABLE IF NOT EXISTS beat_city_benchmark (
  id                       BIGINT      NOT NULL AUTO_INCREMENT,
  city_code                VARCHAR(32) NOT NULL,
  city_name                VARCHAR(50) NOT NULL,
  avg_monthly_salary_cents BIGINT      NOT NULL COMMENT '城市平均月薪（分）',
  living_cost_cents        BIGINT      NOT NULL COMMENT '月生活开销（分）',
  commute_cost_cents       BIGINT      NOT NULL COMMENT '月通勤开销（分）',
  data_version             VARCHAR(32) NOT NULL,
  created_at               BIGINT      NOT NULL,
  updated_at               BIGINT      NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_city (city_code)
) ENGINE=InnoDB COMMENT='城市参考数据（二批）；数值以主规格附录 E.3 为准（元→分）';

-- 对应 API-FBK-01（反馈截图上传，EXP-009）；存对象存储/本地路径，数据库只存元数据
CREATE TABLE IF NOT EXISTS beat_feedback_attachment (
  id            BIGINT       NOT NULL,
  user_id       BIGINT       NOT NULL,
  feedback_id   VARCHAR(64)  NULL COMMENT '客户端生成的反馈ID（可空）',
  storage_key   VARCHAR(255) NOT NULL,
  content_type  VARCHAR(50)  NOT NULL,
  size_bytes    INT          NOT NULL,
  sha256        CHAR(64)     NOT NULL,
  created_at    BIGINT       NOT NULL,
  PRIMARY KEY (id),
  KEY idx_user (user_id, created_at)
) ENGINE=InnoDB COMMENT='反馈附件元数据（二批）；需随隐私政策声明保留期限并定期清理';
