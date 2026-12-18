package io.reconcile.thrift;

import io.reconcile.rpc.EvidenceRpc;
import org.apache.thrift.*;
import org.apache.thrift.protocol.*;
import org.apache.thrift.transport.*;

/** 与 evidence.thrift 一致的 binary/unframed 客户端；每次请求独立连接，限制阻塞时间。 */
public final class ThriftEvidenceClient implements EvidenceRpc {
  /** 服务地址。 */
  private final String host;
  /** 监听端口。 */
  private final int port;
  /** 连接与读取超时。 */
  private final int timeout;
  /** 固定部署目标，不能由采集事件指定。 */
  public ThriftEvidenceClient(String host, int port, int timeout) {
    if (timeout <= 0) throw new IllegalArgumentException("Positive timeout");
    this.host = host;
    this.port = port;
    this.timeout = timeout;
  }
  /** 按标准 Thrift IDL 编码参数和结果，异常转为可重试传输故障。 */
  public String submit(String envelope) {
    try (TSocket socket = new TSocket(host, port, timeout)) {
      socket.open();
      TProtocol p = new TBinaryProtocol(socket, 2097152, 10000);
      p.writeMessageBegin(new TMessage("submit", TMessageType.CALL, 1));
      p.writeStructBegin(new TStruct("submit_args"));
      p.writeFieldBegin(new TField("envelope", TType.STRING, (short) 1));
      p.writeString(envelope);
      p.writeFieldEnd();
      p.writeFieldStop();
      p.writeStructEnd();
      p.writeMessageEnd();
      p.getTransport().flush();
      TMessage m = p.readMessageBegin();
      if (m.type == TMessageType.EXCEPTION) throw TApplicationException.readFrom(p);
      if (m.seqid != 1 || !"submit".equals(m.name)) throw new TException("Invalid Thrift response");
      String result = null;
      p.readStructBegin();
      while (true) {
        TField f = p.readFieldBegin();
        if (f.type == TType.STOP) break;
        if (f.id == 0 && f.type == TType.STRING) result = p.readString();
        else TProtocolUtil.skip(p, f.type);
        p.readFieldEnd();
      }
      p.readStructEnd();
      p.readMessageEnd();
      if (result == null) throw new TException("Missing reply");
      return result;
    } catch (TException e) {
      throw new IllegalStateException("Thrift transport failed", e);
    }
  }
}
