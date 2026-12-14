package com.beat.pay.service.impl;

import com.beat.pay.service.HolidaySyncService;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class HolidaySyncServiceImpl implements HolidaySyncService {

    @Override
    public List<Integer> syncFromObs() {
        // TODO: CFG-003 节假日同步（流程见 HolidaySyncService 的 Javadoc）
        throw new UnsupportedOperationException("TODO: holiday sync");
    }
}
