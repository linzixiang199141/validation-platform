package io.reconcile.store.archive;
/** 归档段中的单实例地址；存储适配器返回后仍需回读校验，再与清空大字段原子提交。 */
public final class ArchivePointer {
  /** 不包含绝对路径的不可变对象键；文件实现为租户摘要目录下的UUID段。 */
  public String key;
  /** 段内字节起始位置。 */
  public long offset;
  /** 该实例序列化字节数，不含行分隔符。 */
  public int length;
  /** 该段字节的SHA-256，校验损坏和错误地址。 */
  public String digest;
}
