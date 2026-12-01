package edu.team.harbor.store.order.service;

import edu.team.harbor.store.order.dto.OrderDTO;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.contracts.NotificationStatus;
import org.springframework.stereotype.Component;
import java.util.Locale;

/** Customer wording is separate from workflow decisions and provider facts. */
@Component("storeText")
public class StoreText {
    private final edu.team.harbor.store.config.PayloadCodec codec;
    public StoreText(edu.team.harbor.store.config.PayloadCodec codec){this.codec=codec;}
    public String version(OrderDTO order){return codec.fingerprint(java.util.Map.of("status",order.status(),"progress",order.progress()));}
    public String label(Object value) {
        if(value==null)return "Not started";
        String text=value.toString().toLowerCase(Locale.ROOT).replace('_',' ');
        return Character.toUpperCase(text.charAt(0))+text.substring(1);
    }
    public String attention(OrderDTO order) {
        var p=order.progress();if(p==null)return "";
        if("ADDRESS_DETAILS_REQUIRED".equals(p.attentionCode()))return "This older order has incomplete shipping details. Cancel it and place a new order with a full address.";
        if(p.step()==SagaStep.MANUAL_REVIEW)return "Your order needs a staff review. Keep this order reference; please do not place the same order again while payment is being checked.";
        if(p.cancellation()!=null && !p.cancellation().compensationComplete())return "Your cancellation is being checked. Any required refund, stock adjustment and delivery stop remain separate confirmations.";
        if(p.attentionCode()!=null)return "We are waiting for confirmation. Your order and any payment checks have been saved.";
        return "";
    }
    public boolean live(OrderDTO order) {
        var p=order.progress();if(p==null || p.step()==SagaStep.MANUAL_REVIEW)return false;
        if(p.step()!=SagaStep.DONE)return true;
        return p.notifications().stream().anyMatch(n->n.status()!=NotificationStatus.SENT && n.status()!=NotificationStatus.DEAD_LETTER);
    }
}
