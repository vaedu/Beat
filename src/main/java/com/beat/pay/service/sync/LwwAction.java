package com.beat.pay.service.sync;

public enum LwwAction {
	INSERT,// 当前没有这一行，新建
	UPDATE,// 覆盖业务字段，版本+1
	RESTORE,// 墓碑被更新，版本+1
	SOFT_DELETE,//软删除
	NOOP, // 什么斗不做
	KEEP_SERVER// 保留服务端，不写库
}
