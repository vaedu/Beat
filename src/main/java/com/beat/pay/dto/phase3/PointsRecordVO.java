package com.beat.pay.dto.phase3;


public record PointsRecordVO(String changeType, long pointsDelta, long balanceAfter, String description, long createdAt) {}
