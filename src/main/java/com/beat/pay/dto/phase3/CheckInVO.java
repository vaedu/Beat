package com.beat.pay.dto.phase3;

import java.time.LocalDate;

public record CheckInVO(LocalDate checkinDate, int cycleDay, int dailyPoints, int milestonePoints, int totalPoints,
                        long balance) {}
