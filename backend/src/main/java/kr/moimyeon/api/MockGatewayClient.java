package kr.moimyeon.api;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

@Component
class MockGatewayClient {
    record Result(String state, int amount) {}
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final JsonMapper json=new JsonMapper();
    private final String base,token;
    MockGatewayClient(@Value("${moimyeon.mock-pg.url:http://127.0.0.1:9091}") String base,
                      @Value("${moimyeon.mock-pg.token:local-demo-token}") String token) {
        this.base=base.replaceAll("/$","");this.token=token;
    }
    Result lookup(String id) throws Exception { return call(id,"GET",null,null); }
    Result charge(String id,int amount,String scenario) throws Exception {
        return call(id,"PUT",json.writeValueAsString(java.util.Map.of("amount",amount,"scenario",scenario)),"charge-"+id);
    }
    Result refund(String id,int amount) throws Exception {
        return call(id+"/refund","POST",json.writeValueAsString(java.util.Map.of("amount",amount)),"refund-"+id);
    }
    private Result call(String path,String method,String body,String key) throws Exception {
        if(TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("PG HTTP inside DB transaction");
        var request=HttpRequest.newBuilder(URI.create(base+"/payments/"+path)).timeout(Duration.ofSeconds(2))
            .header("Authorization","Bearer "+token).header("Content-Type","application/json");
        if(key!=null)request.header("Idempotency-Key",key);
        request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body));
        var response=http.send(request.build(),HttpResponse.BodyHandlers.ofString());
        if(response.statusCode()==404 && method.equals("GET"))return null;
        if(response.statusCode()!=200)throw new IllegalStateException("PG HTTP "+response.statusCode());
        var node=json.readTree(response.body());
        String id=path.replace("/refund","");
        if(!id.equals(node.path("id").asText()) || !node.has("amount"))throw new IllegalStateException("PG response mismatch");
        return new Result(node.path("state").asText(),node.path("amount").asInt());
    }
}
