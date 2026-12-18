package io.reconcile.rpc;

import static org.junit.Assert.*;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import java.util.*;
import org.junit.Test;

/** 协议入口必须在业务回调前完成认证与负载校验。 */
public class EndpointContractTest {
  @Test
  public void malformedUnsignedAndOversizedNeverReachHandler() {
    AuthenticatedEvidenceEndpoint endpoint =
        new AuthenticatedEvidenceEndpoint(
            Collections.singletonMap("app", "0123456789abcdef"),
            (p, e) -> {
              throw new AssertionError("handler must not run");
            });
    assertEquals(400, Json.read(endpoint.submit("{"), RpcReply.class).code);
    assertEquals(401, Json.read(endpoint.submit("null"), RpcReply.class).code);
    assertEquals(401, Json.read(endpoint.submit("{}"), RpcReply.class).code);
    char[] chars = new char[2097153];
    Arrays.fill(chars, 'x');
    assertEquals(413, Json.read(endpoint.submit(new String(chars)), RpcReply.class).code);
    assertEquals(
        400,
        Json.read(
                endpoint.submit(Json.write(Signatures.sign("app", "0123456789abcdef", null))),
                RpcReply.class)
            .code);
  }
}
