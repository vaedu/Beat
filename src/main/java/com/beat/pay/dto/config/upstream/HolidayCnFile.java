package com.beat.pay.dto.config.upstream;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * holiday-cn 的年度文件（OBS 上的 holiday/{年}.json，由 GitHub Actions 从上游同步）。
 * 只列出用到的字段，其余忽略。注意文件年份是国务院文件的年份，12 月的日期可能出现在下一年的文件里。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record HolidayCnFile(Integer year, List<Day> days) {

    /** isOffDay=true：放假；false：调休上班（补班）。name 为对应的节日名 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Day(String name, String date, @JsonProperty("isOffDay") Boolean isOffDay) {
    }
}
