package kr.moimyeon.api;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import static kr.moimyeon.api.AccountController.userId;
@RestController
@RequestMapping("/api")
class CheckoutController {
    private final PaymentFlow flow;
    CheckoutController(PaymentFlow flow){this.flow=flow;}
    @PostMapping("/courses/{id}/ranked/checkout") @ResponseStatus(HttpStatus.ACCEPTED)
    PaymentFlow.Status checkout(@PathVariable long id,@RequestBody PaymentFlow.Start body,Principal user){return flow.start(id,userId(user),body);}
    @GetMapping("/courses/{id}/ranked/checkouts")
    List<PaymentFlow.Status> list(@PathVariable long id,Principal user){return flow.list(id,userId(user));}
    @PostMapping("/checkouts/{id}/retry") @ResponseStatus(HttpStatus.NO_CONTENT)
    void retry(@PathVariable String id,Principal user){flow.retry(id,userId(user));}
}
