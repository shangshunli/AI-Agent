package com.nexi.aigent.llm.qwen;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.alibaba.dashscope.common.Status;
import com.alibaba.dashscope.exception.ApiException;
import com.nexi.aigent.config.QwenProperties;
import org.junit.jupiter.api.Test;

class QwenLlmClientTest {

    private final QwenLlmClient client = new QwenLlmClient(new QwenProperties());

    @Test
    void formatsUpstreamErrorWithCodeHintAndRequestId() {
        ApiException exception = new ApiException(Status.builder()
                .statusCode(400)
                .code("Arrearage")
                .message("Access denied, please make sure your account is in good standing.")
                .requestId("req-1")
                .build());

        String message = client.toLlmException("千问调用失败：", exception).getMessage();

        assertEquals("千问调用失败：[Arrearage] Access denied, please make sure your account is in good standing."
                + "（账号欠费或状态异常，请前往阿里云费用中心结清欠费后重试），requestId=req-1", message);
    }

    @Test
    void keepsUnknownCodesWithoutHint() {
        ApiException exception = new ApiException(Status.builder()
                .statusCode(400)
                .code("InvalidParameter")
                .message("model not found")
                .build());

        assertEquals("千问调用失败：[InvalidParameter] model not found",
                client.toLlmException("千问调用失败：", exception).getMessage());
    }

    @Test
    void fallsBackToPlainMessageWithoutStatus() {
        assertEquals("千问调用失败：boom",
                client.toLlmException("千问调用失败：", new IllegalStateException("boom")).getMessage());
    }
}
