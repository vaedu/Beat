package com.beat.pay.client;

import com.beat.pay.dto.iap.IapOrderQuery;
import com.beat.pay.dto.iap.IapOrderStatus;
import com.beat.pay.dto.iap.IapShipmentConfirmation;

/** Huawei IAP server-side calls. HTTP transport and payload mapping remain TODOs. */
public interface HuaweiIapClient {

    /** TODO: Query the latest purchase-order status. */
    IapOrderStatus queryOrder(IapOrderQuery query);

    /** TODO: Confirm that the purchase entitlement has been delivered. */
    void confirmShipment(IapShipmentConfirmation confirmation);
}
