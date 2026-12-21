package in.ledger;

import java.math.BigDecimal;
import java.time.*;
import java.util.Set;
import static in.ledger.Ledger.*;

record Event(String id,String type,OffsetDateTime created_at,Data data) {
    record Data(String gateway,String payment_id,String order_id,BigDecimal amount,String refund_id){}
    void validate(){
        Ledger.id(id); Ledger.id(data.payment_id); Ledger.id(data.order_id);
        if(type.startsWith("refund.")) Ledger.id(data.refund_id);
        if(created_at==null || !Set.of("razorpay","cashfree").contains(data.gateway)
          || !Set.of("payment.captured","payment.failed","refund.processed","refund.failed").contains(type)
          || data.amount.signum()<=0 || data.amount.compareTo(BigDecimal.valueOf(1_000_000_000))>0)
            throw new IllegalArgumentException();
        data.amount.movePointRight(2).longValueExact();
    }
    void apply(Ledger ledger,YearMonth month){
        if(!YearMonth.from(created_at.atZoneSameInstant(IST)).equals(month)) return;
        String key=data.payment_id;
        long n=data.amount.movePointRight(2).longValueExact();
        if(type.startsWith("payment.")){
            var previous=ledger.payments.get(key);
            boolean captured=type.equals("payment.captured");
            if(previous==null || (!previous.success() && captured))
                ledger.payments.put(key,new Payment(data.order_id,key,n,ledger.deductions.getOrDefault(key,0L),created_at.toInstant(),captured));
        } else {
            var previous=ledger.refunds.get(data.refund_id);
            boolean done=type.equals("refund.processed");
            if(previous==null || (!previous.done() && done))
                ledger.refunds.put(data.refund_id,new Refund(data.order_id,key,data.refund_id,n,done));
        }
    }
}