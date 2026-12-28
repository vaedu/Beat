package com.beat.pay.service;

import com.beat.pay.dto.phase3.CheckInVO;
import com.beat.pay.dto.phase3.PointsOverviewVO;
import com.beat.pay.dto.phase3.RedeemRequest;
import com.beat.pay.dto.phase3.RedeemVO;
import com.beat.pay.dto.phase3.StoreProductVO;
import java.time.LocalDate;
import java.util.List;

public interface PointsService {

    /** TODO: 可用 = balance - frozen；流水按时间倒序分页；断签后 cycleDay 返回 0 */
    PointsOverviewVO overview(Long userId, int page, int size);

    /** TODO: 锁账户；服务端北京时间；当天重复返回原结果；基础5/会员6，第7、15、30天另加10、20、30 */
    CheckInVO checkIn(Long userId, LocalDate clientDate);

    /** TODO: 只返回启用且已定价的商品 */
    List<StoreProductVO> store();

    /** TODO: 锁账户；按 idempotencyKey 幂等；终身会员不可兑换会员商品；校验可用积分；扣分、记流水、发权益同一事务 */
    RedeemVO redeem(Long userId, RedeemRequest request);
}
