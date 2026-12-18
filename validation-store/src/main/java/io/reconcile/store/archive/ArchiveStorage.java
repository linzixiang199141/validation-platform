package io.reconcile.store.archive;

import java.util.List;

/** 平台冷存储SPI；生产可实现对象存储，必须保证不可变写、持久化确认和范围读取。 */
public interface ArchiveStorage {
  /** 一批实例写成一个封口段；成功返回前必须持久化，返回地址与输入顺序一致。 */
  List<ArchivePointer> writeBatch(String namespace, List<byte[]> entries);
  /** 读取一个实例并校验长度及摘要；丢失或损坏必须抛异常，禁止返回空快照。 */
  byte[] read(String namespace, ArchivePointer pointer);
}
