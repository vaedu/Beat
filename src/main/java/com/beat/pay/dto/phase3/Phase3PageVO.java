package com.beat.pay.dto.phase3;

import java.util.List;
import lombok.Data;

/** Generic placeholder until each phase-three response contract is finalized. */
@Data
public class Phase3PageVO {
    /* 当前页数据列表 */
    private List<Object> items;
    /* 当前页码，从 1 开始 */
    private long page;
    /* 每页条数 */
    private long size;
    /* 总记录数 */
    private long total;
    /* 是否存在下一页 */
    private boolean hasNext;
}
