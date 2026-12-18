package io.reconcile.thrift;

import io.reconcile.rpc.EvidenceRpc;
import java.net.InetSocketAddress;
import java.util.concurrent.*;
import org.apache.thrift.*;
import org.apache.thrift.protocol.*;
import org.apache.thrift.server.*;
import org.apache.thrift.transport.*;

/** 有界工作池的 Thrift binary/unframed 入口，协议由附带 IDL 描述。 */
public final class ThriftEvidenceServer implements AutoCloseable {
  /** 服务器 socket。 */
  private final TServerSocket socket;
  /** 服务实例。 */
  private final TThreadPoolServer server;
  /** 服务线程。 */
  private final Thread thread;
  /** 有界任务队列，过载时拒绝连接而非无限积压。 */
  private final ExecutorService pool;
  /** 绑定地址，构造失败直接终止容器启动。 */
  public ThriftEvidenceServer(EvidenceRpc endpoint, String host, int port)
      throws TTransportException {
    socket =
        new TServerSocket(
            new TServerSocket.ServerSocketTransportArgs()
                .bindAddr(new InetSocketAddress(host, port))
                .clientTimeout(5000));
    pool =
        new ThreadPoolExecutor(2, 8, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(128));
    TProcessor processor = (in, out) -> process(endpoint, in, out);
    server =
        new TThreadPoolServer(
            new TThreadPoolServer.Args(socket)
                .processor(processor)
                .protocolFactory(new TBinaryProtocol.Factory(true, true, 2097152, 10000))
                .executorService(pool));
    thread = new Thread(server::serve, "reconcile-thrift");
    thread.setDaemon(true);
  }
  /** 解析唯一支持的方法，拒绝未知方法及缺参，返回标准字段 0。 */
  private static void process(EvidenceRpc endpoint, TProtocol in, TProtocol out) throws TException {
    TMessage message = in.readMessageBegin();
    String envelope = null;
    in.readStructBegin();
    while (true) {
      TField f = in.readFieldBegin();
      if (f.type == TType.STOP) break;
      if (f.id == 1 && f.type == TType.STRING) envelope = in.readString();
      else TProtocolUtil.skip(in, f.type);
      in.readFieldEnd();
    }
    in.readStructEnd();
    in.readMessageEnd();
    if (!"submit".equals(message.name) || message.type != TMessageType.CALL || envelope == null) {
      out.writeMessageBegin(new TMessage(message.name, TMessageType.EXCEPTION, message.seqid));
      new TApplicationException(TApplicationException.UNKNOWN_METHOD, "Invalid evidence call")
          .write(out);
    } else {
      String reply = endpoint.submit(envelope);
      out.writeMessageBegin(new TMessage("submit", TMessageType.REPLY, message.seqid));
      out.writeStructBegin(new TStruct("submit_result"));
      out.writeFieldBegin(new TField("success", TType.STRING, (short) 0));
      out.writeString(reply);
      out.writeFieldEnd();
      out.writeFieldStop();
      out.writeStructEnd();
    }
    out.writeMessageEnd();
    out.getTransport().flush();
  }
  /** 开始处理连接。 */
  public void start() {
    thread.start();
  }
  /** 实际端口，供动态端口测试使用。 */
  public int port() {
    return socket.getServerSocket().getLocalPort();
  }
  /** 关闭监听和线程池。 */
  public void close() {
    server.stop();
    socket.close();
    pool.shutdownNow();
  }
}
