package kr.moimyeon.api;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
@Component
class PaymentWorker {
    private final PaymentFlow flow;
    PaymentWorker(PaymentFlow flow){this.flow=flow;}
    @Scheduled(fixedDelayString="${moimyeon.payment.worker-ms:2000}",initialDelay=5000)
    void run(){for(int i=0;i<10;i++)if(!flow.tick())break;}
}
