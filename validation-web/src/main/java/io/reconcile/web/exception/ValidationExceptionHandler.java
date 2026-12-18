package io.reconcile.web.exception;

import io.reconcile.api.exception.ProtocolException;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 将协议、输入和内部错误转换为明确响应，不泄露堆栈给调用方。 */
@RestControllerAdvice(basePackages = {"io.reconcile.server", "io.reconcile.worker.spring"})
public class ValidationExceptionHandler {
  /** 组件日志记录器；只输出标识和原因，不输出完整业务快照或密钥。 */
  private static final Logger LOG = LoggerFactory.getLogger(ValidationExceptionHandler.class);

  /** 将协议异常映射到其明确状态码，不将永久拒绝伪装成成功。 */
  @ExceptionHandler(ProtocolException.class)
  public ResponseEntity<?> protocol(ProtocolException e) {
    return answer(e.status, e.getMessage());
  }

  /** 将无效 JSON/参数映射为输入错误响应。 */
  @ExceptionHandler({
    IllegalArgumentException.class,
    org.springframework.http.converter.HttpMessageNotReadableException.class
  })
  public ResponseEntity<?> invalid(Exception e) {
    return answer(422, "Invalid request");
  }

  /** 将内部故障映射为服务异常，记录服务器日志而不返回堆栈。 */
  @ExceptionHandler(Exception.class)
  public ResponseEntity<?> unavailable(Exception e) {
    LOG.error("Validation request failed: {}", e.getClass().getSimpleName());
    return answer(500, "Service unavailable");
  }

  /** 构造统一错误响应内容，避免泄露完整内部异常。 */
  private ResponseEntity<?> answer(int status, String text) {
    return ResponseEntity.status(status).body(Collections.singletonMap("error", text));
  }
}
