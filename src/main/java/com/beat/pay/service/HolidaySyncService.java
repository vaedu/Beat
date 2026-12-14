package com.beat.pay.service;

import java.util.List;

public interface HolidaySyncService {

    /**
     * CFG-003：从 OBS 同步节假日数据到 beat_holiday（数据链路：holiday-cn → GitHub Actions → OBS → 本服务）。
     * 幂等：数据没有变化时不写库。返回本次更新了数据的年份，没有变化返回空列表。
     *
     * <p>流程：
     * <ol>
     *   <li>今年 Y 与明年 Y+1（北京时间），对象键 = beat.biz.holiday.obs-key-prefix + 年 + ".json"，
     *       用 HuaweiOBSOperator.getObject 读取；明年的文件在官方公布前不存在，跳过属正常；今年缺失记 warn。</li>
     *   <li>用 ObjectMapper 解析为 HolidayCnFile 并校验：year 与文件名一致、days 非空、date 可解析、
     *       name 非空、isOffDay 非 null；任一文件校验失败则本次整体放弃，不动库。</li>
     *   <li>按"日期所属年份"归并：目标年份 T 的数据 = 文件 T 与文件 T+1 中、date 的年份等于 T 的条目
     *       （12 月的日期会出现在下一年的文件里）；T 取 Y 和 Y+1，Y+1 暂时只有自己的文件，等后年文件公布后自动补齐。</li>
     *   <li>类型转换：isOffDay=true → HOLIDAY；false → MAKEUP_WORKDAY；name 取 Day.name。</li>
     *   <li>数据版本 dataVersion：对该年全部条目按日期排序后的 "date|type|name" 文本算 SHA-256，取前 12 位十六进制；
     *       由内容决定，与文件排版无关。与库中该年现有的 data_version 相同则跳过。</li>
     *   <li>有变化时在同一个事务（@Transactional）里：先删除该年全部记录，再插入新记录；
     *       beat_holiday.year 取日期所属年份，holiday_date 唯一；该年所有行 data_version 相同。</li>
     * </ol>
     * 依赖：HuaweiOBSOperator、BeatHolidayMapper（MyBatis-Plus 条件删除/查询 + 逐条或批量插入）、ObjectMapper、BizProperties。
     */
    List<Integer> syncFromObs();
}
