package com.beat.pay.dto.phase3;

import java.time.LocalDate;

/** clientDate 仅作排查用，签到日期以服务端为准 */
public record CheckInRequest(LocalDate clientDate) {}
