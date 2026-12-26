package com.beat.pay.client;

import com.beat.pay.dto.iap.IapOrderQuery;
import com.beat.pay.dto.iap.IapOrderStatus;
import com.beat.pay.dto.iap.IapShipmentConfirmation;
import org.springframework.stereotype.Component;

@Component
public class HuaweiIapClientStub implements HuaweiIapClient {

    public static final String ORDER_STATUS_PATH = "/order/harmony/v1/application/order/status/query";
    public static final String ORDER_SHIPMENT_CONFIRM_PATH =
            "/order/harmony/v1/application/purchase/shipped/confirm";
    public static final String SUBSCRIPTION_STATUS_PATH =
            "/subscription/harmony/v1/application/subscription/status/query";
    public static final String SUBSCRIPTION_SHIPMENT_CONFIRM_PATH =
            "/subscription/harmony/v1/application/purchase/shipped/confirm";

    @Override
    public IapOrderStatus queryOrder(IapOrderQuery query) {
        throw new UnsupportedOperationException("TODO: implement Huawei IAP order-status query");
    }

    @Override
    public void confirmShipment(IapShipmentConfirmation confirmation) {
        throw new UnsupportedOperationException("TODO: implement Huawei IAP shipment confirmation");
    }
}
