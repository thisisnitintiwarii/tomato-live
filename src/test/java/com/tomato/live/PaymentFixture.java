package com.tomato.live;

import org.springframework.test.web.servlet.MockMvc;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

final class PaymentFixture {
    static final String KEY = UUID.randomUUID().toString();
    static final String PATH = "/api/payments/webhook";

    static String event(Object order) {
        return """
                {"id":"%s", "type":"payment.succeeded", "data":{"order_id":"%s","amount":450}}
                """.formatted(UUID.randomUUID(), order);
    }

    static String signature(String body, long time) throws Exception {
        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(KEY.getBytes(UTF_8), "HmacSHA256"));
        byte[] bytes = hmac.doFinal((time + "." + body).getBytes(UTF_8));
        return "t=" + time + ",v1=" + HexFormat.of().formatHex(bytes);
    }

    static void pay(MockMvc mvc, Object order) throws Exception {
        String body = event(order);
        mvc.perform(post(PATH).contentType("application/json").content(body)
                .header("X-Signature", signature(body,Instant.now().getEpochSecond()))).andExpect(status().isOk());
    }
}
