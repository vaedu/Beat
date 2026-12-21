package com.beat.pay.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/** 业务规则参数（来自需求文档 10.17 定稿清单） */
@Data
@ConfigurationProperties(prefix = "beat.biz")
public class BizProperties {

    private Sync sync = new Sync();
    private Account account = new Account();
    private Timer timer = new Timer();
    private Migration migration = new Migration();
    private Idempotency idempotency = new Idempotency();
    private Consent consent = new Consent();
    private Exchange exchange = new Exchange();
    private Holiday holiday = new Holiday();
    private RateLimit rateLimit = new RateLimit();
    private Feedback feedback = new Feedback();

    @Data
    public static class Sync {
        private int maxChangesPerPush = 100;
        private int pullDefaultLimit = 200;
        private int pullMaxLimit = 500;
        /** 墓碑保留天数 */
        private int tombstoneRetentionDays = 90;
    }

    @Data
    public static class Account {
        /** 注销冷静期（自然日） */
        private int deletionCoolingDays = 7;
        /** 平台硬性上限：注销处理时限（工作日） */
        private int deletionDeadlineWorkingDays = 15;
    }

    @Data
    public static class Timer {
        /** 单条记录最大跨度（小时） */
        private int maxRecordSpanHours = 48;
        /** 允许领先服务端时间的容差（分钟） */
        private int futureToleranceMinutes = 5;
        /** 时长一致性容差（毫秒） */
        private int durationToleranceMs = 1000;
    }

    @Data
    public static class Migration {
        private int batchMaxItems = 200;
        private int taskTtlDays = 7;
    }

    @Data
    public static class Consent {
        /** 云同步同意对应的当前隐私政策版本；升级后用户需重新同意 */
        private String currentPolicyVersion = "1.0";
    }

    @Data
    public static class Idempotency {
        /** 幂等记录保留天数（≥7） */
        private int retentionDays = 7;
    }

    /**
     * 汇率换算功能的业务配置项集合。
     * 用于集中维护汇率数据源、缓存有效期、配额保护、币种过滤、金额限制、
     * 定时刷新与预热等相关参数。
     * 该配置作为 {@code beat.biz.exchange} 下的嵌套配置使用，供汇率表查询与
     * 汇率换算相关接口读取，以控制功能启停、默认基准币种和外部服务访问策略。
     */
    @Data
    public static class Exchange {
        private boolean enabled = true;
        private String baseCurrency = "CNY";
        private String frankfurterUrl;
        private String eraUrlTemplate;
        private String eraApiKey;
        private int tableTtlHours = 48;
        private int eraCacheTtlHours = 24;
        private int eraMonthlyQuota = 1500;
        private int eraQuotaGuard = 1300;
        private List<String> excludedCurrencies = new ArrayList<>();
        /** 最小换算金额（0 表示不限制） */
        private java.math.BigDecimal minAmount = java.math.BigDecimal.ZERO;
        private String refreshCron;
        private java.util.List<String> prewarmBases = new java.util.ArrayList<>();
    }

    /** 二期 CFG-003 节假日同步：holiday-cn → GitHub Actions → OBS → beat_holiday */
    @Data
    public static class Holiday {
        /** 同步任务总开关；业务实现完成前保持 false */
        private boolean syncEnabled = false;
        /** OBS 上节假日文件的对象键前缀，文件为 {前缀}{年}.json */
        private String obsKeyPrefix = "holiday/";
        /** 接口返回的 source */
        private String source = "holiday-cn";
    }

    /** 二期：免登录公开接口按 IP 限流（固定窗口，每分钟） */
    @Data
    public static class RateLimit {
        private boolean enabled = true;
        /** 节假日、汇率表：每 IP 每分钟次数 */
        private int configPerMinute = 60;
        /** 汇率换算：每 IP 每分钟次数 */
        private int exchangePerMinute = 30;
    }

    /** 反馈邮件配置；实际 SMTP 参数通过环境变量注入 */
    @Data
    public static class Feedback {
        /** SMTP 配置完成并验证前保持关闭 */
        private boolean mailEnabled = false;
        private Smtp smtp = new Smtp();
    }

    @Data
    public static class Smtp {
        private String host;
        private int port = 587;
        private String username;
        private String password;
        private String from;
        private String to;
        private boolean auth = true;
        private boolean starttlsEnabled = true;
        private int connectionTimeoutMs = 5000;
        private int readTimeoutMs = 10000;
        private int writeTimeoutMs = 10000;
    }
}
