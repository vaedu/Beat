package com.beat.pay.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.common.PageResult;
import com.beat.pay.dto.phase3.*;
import com.beat.pay.entity.*;
import com.beat.pay.enums.*;
import com.beat.pay.mapper.*;
import com.beat.pay.service.MembershipService;
import com.beat.pay.service.PointsService;
import com.beat.pay.util.IdempotencyHelper;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NonNull;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class PointsServiceImpl implements PointsService {
    private final BeatPointsAccountMapper accountMapper;
    private final BeatPointsCheckinMapper checkinMapper;
    private final BeatPointsLedgerMapper ledgerMapper;
    private final BeatPointsProductMapper productMapper;
    private final BeatPointsRedemptionMapper redemptionMapper;
    private final BeatUserSkinMapper skinMapper;
    private final MembershipService membershipService;
    private final IdempotencyHelper idempotencyHelper;

    @Override
    public PointsOverviewVO overview(Long userId, int page, int size) {
        LocalDate now = LocalDate.now();
        BeatPointsAccount account =
                accountMapper.selectOne(new LambdaQueryWrapper<BeatPointsAccount>().eq(BeatPointsAccount::getUserId,
                        userId));
        Long balance ;
        Long frozen;
        if (account == null){
            balance = 0L;
            frozen = 0L;
        }else {
            balance = account.getBalance();
            frozen = account.getFrozen();
        }
        long available = balance - frozen;
        boolean checkedInToday;
        if (account == null) checkedInToday = false;
        else checkedInToday = Objects.equals(account.getLastCheckinDate(), now);
        int cycleDay = account == null ? 0 : account.getCycleDay();
        Page<BeatPointsLedger> result = ledgerMapper.selectPage(Page.of(page, size),
                new LambdaQueryWrapper<BeatPointsLedger>()
                        .eq(BeatPointsLedger::getUserId, userId)
        );
        List<PointsRecordVO> list = result.getRecords().stream().map(r -> new PointsRecordVO(r.getChangeType(),
                r.getPointsDelta(),
                r.getBalanceAfter(), r.getDescription(), r.getCreatedAt())).toList();
        PageResult<PointsRecordVO> pageResult = PageResult.of(list, result.getCurrent(), result.getSize(),
                result.getTotal());
        return new PointsOverviewVO(balance, frozen, available, checkedInToday, cycleDay, pageResult);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CheckInVO checkIn(Long userId, LocalDate clientDate) {
        // 对账户进行行锁锁定
        BeatPointsAccount account = accountMapper.selectOne(
                new LambdaQueryWrapper<BeatPointsAccount>()
                        .eq(BeatPointsAccount::getUserId, userId)
                        .last("FOR UPDATE"));
        // 获取当前用户是否为vip用户
        MembershipVO membership = membershipService.get(userId);
        boolean isVip = membership.active();
        // 获取服务器当前日期(包括当前时间毫秒值）及用户上一次签到日期
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        LocalDate date = null;
        if (account != null) date = account.getLastCheckinDate();

        long now = System.currentTimeMillis();
        // 如果用户今天已经签到过，则直接返回签到信息
        if (account!= null && today.equals(date)) {
            // 查询用户当日签到信息并返回
            BeatPointsCheckin beatPointsCheckin = checkinMapper.selectOne(new LambdaQueryWrapper<BeatPointsCheckin>()
                    .eq(BeatPointsCheckin::getUserId, userId)
                    .eq(BeatPointsCheckin::getCheckinDate, today));
            return new CheckInVO(beatPointsCheckin.getCheckinDate(), beatPointsCheckin.getCycleDay(),
                    beatPointsCheckin.getDailyPoints(), beatPointsCheckin.getMilestonePoints(),
                    beatPointsCheckin.getTotalPoints(), account.getBalance());
        }
        // 没有签到过
        // 提前组装通用签到信息
        BeatPointsCheckin checkin = new BeatPointsCheckin();
        checkin.setUserId(userId);
        checkin.setCheckinDate(today);// 签到日期
        checkin.setClientDate(clientDate);// 客户端日期
        int cycleDay = account ==null ? 0 :account.getCycleDay();// 上次签到处于连签周期第几天
        checkin.setVipAtCheckin(isVip);// 签到时是否为会员
        Integer dailyPoints = isVip ? 6 : 5;// 签到基础积分
        checkin.setDailyPoints(dailyPoints);
        Integer milestonePoints = 0;// 里程碑积分
        int thisCycleDay = 1;// 连续签到周期第几天
        // 若上次签到日期+1为今天则代表是连续签到 若用户为空则直接判定未连续签到
        if (account!= null && today.minusDays(1).equals(date)) {
            // 按上次连续签到的周期的日期算本次连签日期及奖励积分
            if (cycleDay != 0 && cycleDay < 30) {
                 thisCycleDay = cycleDay + 1;
                checkin.setCycleDay(thisCycleDay);
                // 连签日期为 7/15/30 则额外奖励 10/20/30积分
                milestonePoints = switch (thisCycleDay) {
                    case 7 -> 10;
                    case 15 -> 20;
                    case 30 -> 30;
                    default -> 0;
                };
                checkin.setMilestonePoints(milestonePoints);
            }else if (cycleDay == 30){
                checkin.setCycleDay(thisCycleDay);
                checkin.setMilestonePoints(milestonePoints);
            }
        }
        checkin.setCycleDay(thisCycleDay);
        checkin.setMilestonePoints(milestonePoints);
        int totalPoints = dailyPoints + milestonePoints;
        checkin.setTotalPoints(totalPoints);
        // 添加签到记录
        checkinMapper.insert(checkin);
        // 更新用户积分
        long balance = (account == null ? 0 : account.getBalance())+ totalPoints;
        if (account != null) {
            accountMapper.update(new LambdaUpdateWrapper<BeatPointsAccount>()
                    .eq(BeatPointsAccount::getUserId, userId)
                    .set(BeatPointsAccount::getBalance, balance)
                    .set(BeatPointsAccount::getCycleDay, thisCycleDay)
                    .set(BeatPointsAccount::getLastCheckinDate, today)
                    .set(BeatPointsAccount::getUpdatedAt, now)
            );
        }else {
            BeatPointsAccount newAccount = new BeatPointsAccount();
            newAccount.setBalance(balance);
            newAccount.setUserId(userId);
            newAccount.setCycleDay(thisCycleDay);
            newAccount.setLastCheckinDate(today);
            newAccount.setCreatedAt(now);
            newAccount.setUpdatedAt(now);
            accountMapper.insert(newAccount);
        }
        // 构建积分变更流水
        BeatPointsLedger ledger = createLedger(userId,totalPoints, balance, today, now,PointsChangeType.CHECK_IN);
        ledgerMapper.insert(ledger);
        return new CheckInVO(today, thisCycleDay, dailyPoints, milestonePoints, totalPoints, balance);
    }

    /**
     * 创建积分变更流水记录，并填充用户、变更类型、积分变动值、变更后余额、业务键及创建时间等信息。
     *
     * @param userId 用户 ID
     * @param totalPoints 本次积分变动值
     * @param balance 积分变更后的账户余额
     * @param today 业务发生日期，用于生成业务键
     * @param now 创建时间戳
     * @param changeType 积分变更类型
     * @return 已初始化的积分流水记录
     */
    private static @NonNull BeatPointsLedger createLedger(Long userId, long totalPoints, long balance, LocalDate today, long now,PointsChangeType changeType) {
        BeatPointsLedger ledger = new BeatPointsLedger();
        ledger.setUserId(userId);
        ledger.setChangeType(changeType);
        ledger.setPointsDelta(totalPoints);
        ledger.setBalanceAfter(balance);
        ledger.setBusinessKey(today.toString());
        ledger.setCreatedAt(now);
        return ledger;
    }

    @Override
    public List<StoreProductVO> store(Long userId) {
        List<BeatPointsProduct> products = productMapper.selectList(new LambdaQueryWrapper<BeatPointsProduct>()
                .eq(BeatPointsProduct::getEnabled, true)
                .isNotNull(BeatPointsProduct::getPointsCost)
                .orderByAsc(BeatPointsProduct::getSortOrder));
        Set<String> ownedSkins = skinMapper.selectList(
                        new LambdaQueryWrapper<BeatUserSkin>()
                                .eq(BeatUserSkin::getUserId, userId))
                .stream()
                .map(BeatUserSkin::getSkinCode)
                .collect(Collectors.toSet());
        return products.stream()
                .map(product -> new StoreProductVO(
                        product.getProductCode(),
                        product.getName(),
                        product.getProductType(),
                        product.getPointsCost(),
                        product.getDurationDays(),
                        product.getSkinCode(),
                        ownedSkins.contains(product.getSkinCode())))
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RedeemVO redeem(Long userId, RedeemRequest request) {
        return idempotencyHelper.execute(userId, ReceiptType.POINTS_REDEMPTION,
                request.idempotencyKey(), request, RedeemVO.class,
                () -> doRedeem(userId, request));
    }

    private RedeemVO doRedeem(Long userId, RedeemRequest request) {
        // 对发起扣分的账户进行锁定
        BeatPointsAccount account = accountMapper.selectOne(
                new LambdaQueryWrapper<BeatPointsAccount>()
                        .eq(BeatPointsAccount::getUserId, userId)
                        .last("FOR UPDATE"));
        // 获取会员权益
        MembershipVO membershipVO = membershipService.get(userId);
        // 是否终身会员
        boolean isPermanent = membershipVO != null && membershipVO.permanent();
        // 根据商品编号进行查询商品信息
        BeatPointsProduct product = productMapper.selectOne(new LambdaQueryWrapper<BeatPointsProduct>()
                .eq(BeatPointsProduct::getProductCode, request.productCode())
                .eq(BeatPointsProduct::getEnabled, true));
        if (product == null) {
            throw new BizException(ErrorCode.POINTS_PRODUCT_UNAVAILABLE);
        }
        if (account == null) {
            throw new BizException(ErrorCode.POINTS_INSUFFICIENT);
        }
        PointsProductType productType = product.getProductType();
        if (isPermanent) {
            // 判断终身会员所要兑换的物品是否是会员商品
            if (productType.equals(PointsProductType.MEMBERSHIP_DURATION)) {
                throw new BizException(ErrorCode.LIFETIME_NO_REDEEM, "终身会员不可兑换会员商品");
            }
        }
        // 校验可用积分
        if (account.getBalance() - account.getFrozen() < product.getPointsCost()) {
            throw new BizException(ErrorCode.POINTS_INSUFFICIENT);
        }
        // 校验是否已拥有该皮肤
        if (productType.equals(PointsProductType.UI_SKIN)
                && skinMapper.selectCount(new LambdaQueryWrapper<BeatUserSkin>()
                .eq(BeatUserSkin::getUserId, userId)
                .eq(BeatUserSkin::getSkinCode, product.getSkinCode())) > 0) {
            throw new BizException(ErrorCode.SKIN_ALREADY_OWNED);
        }
        // 对账户进行扣分
        long balance = account.getBalance() - product.getPointsCost();
        accountMapper.update(new LambdaUpdateWrapper<BeatPointsAccount>()
                .eq(BeatPointsAccount::getUserId, userId)
                .set(BeatPointsAccount::getBalance, balance));

        long now = System.currentTimeMillis();
        // 构建积分兑换记录
        BeatPointsRedemption redemption = createRedemption(userId, request, product, now);
        redemptionMapper.insert(redemption);
        // 构建积分变更流水
        BeatPointsLedger ledger = createLedger(userId, -product.getPointsCost(), balance,
                LocalDate.now(ZoneId.of("Asia/Shanghai")), now, PointsChangeType.REDEMPTION);
        ledger.setBusinessKey(String.valueOf(redemption.getId()));
        ledgerMapper.insert(ledger);

        // 发放权益
        if (productType.equals(PointsProductType.MEMBERSHIP_DURATION)) {
            // 对会员时长进行添加
            Long grantId = membershipService.grant(userId, MembershipSourceType.POINTS,
                    String.valueOf(redemption.getId()),
                    MembershipDurationUnit.DAY, product.getDurationDays(), now);
            redemption.setGrantId(grantId);
        }else {
            // 添加拥有皮肤
            BeatUserSkin skin = new BeatUserSkin();
            skin.setRedemptionId(redemption.getId());
            skin.setSkinCode(product.getSkinCode());
            skin.setUserId(userId);
            skin.setCreatedAt(System.currentTimeMillis());
            skinMapper.insert(skin);
        }
        // 修改状态
        redemption.setStatus(RedemptionStatus.SUCCEEDED);
        redemption.setCompletedAt(System.currentTimeMillis());
        redemptionMapper.updateById(redemption);
        return new RedeemVO(String.valueOf(redemption.getId()), balance, membershipService.get(userId));
    }

    private static @NonNull BeatPointsRedemption createRedemption(Long userId, RedeemRequest request,
                                                                  BeatPointsProduct product, long now) {
        BeatPointsRedemption redemption = new BeatPointsRedemption();
        redemption.setUserId(userId);
        redemption.setProductId(product.getId());
        redemption.setProductCode(product.getProductCode());
        redemption.setPointsCost(product.getPointsCost());
        redemption.setStatus(RedemptionStatus.PENDING);
        redemption.setIdempotencyKey(request.idempotencyKey());
        redemption.setCreatedAt(now);
        return redemption;
    }
}
