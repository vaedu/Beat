package com.beat.pay.dto.phase3;

import java.util.List;
import lombok.Data;

/** Generic placeholder until each phase-three response contract is finalized. */
@Data
public class Phase3PageVO {
    private List<Object> items;
    private long page;
    private long size;
    private long total;
    private boolean hasNext;
}
