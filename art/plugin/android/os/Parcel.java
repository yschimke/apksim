package android.os;

import dev.apksim.art.ServicePlugins;

/** Plugin-side Java signatures for the engine's Parcel. All operations use the original guest storage. */
public final class Parcel {
  private final ServicePlugins.Parcel peer;

  private Parcel(ServicePlugins.Parcel peer) { this.peer = peer; }
  public static Parcel wrap(ServicePlugins.Parcel peer) { return peer == null ? null : new Parcel(peer); }
  public static Parcel obtain() { return wrap(Looper.host.obtain()); }
  public static Parcel obtain(IBinder binder) { return obtain(); }
  public void recycle() { peer.call("recycle()V"); }
  public int dataPosition() { return (int) peer.call("dataPosition()I"); }
  public int dataAvail() { return (int) peer.call("dataAvail()I"); }
  public int dataSize() { return (int) peer.call("dataSize()I"); }
  public void setDataPosition(int value) { peer.call("setDataPosition(I)V", value); }
  public void setDataSize(int value) { peer.call("setDataSize(I)V", value); }
  public byte[] marshall() { return (byte[]) peer.call("marshall()[B"); }
  public void unmarshall(byte[] bytes, int offset, int count) { peer.call("unmarshall([BII)V", bytes, offset, count); }
  public void writeInterfaceToken(String name) { peer.call("writeInterfaceToken(Ljava/lang/String;)V", name); }
  public void enforceInterface(String name) { peer.call("enforceInterface(Ljava/lang/String;)V", name); }
  public void enforceNoDataAvail() { peer.call("enforceNoDataAvail()V"); }
  public void writeNoException() { peer.call("writeNoException()V"); }
  public void readException() { peer.call("readException()V"); }
  public void writeInt(int value) { peer.call("writeInt(I)V", value); }
  public int readInt() { return (int) peer.call("readInt()I"); }
  public void writeLong(long value) { peer.call("writeLong(J)V", value); }
  public long readLong() { return (long) peer.call("readLong()J"); }
  public void writeBoolean(boolean value) { writeInt(value ? 1 : 0); }
  public boolean readBoolean() { return readInt() != 0; }
  public void writeFloat(float value) { writeInt(Float.floatToRawIntBits(value)); }
  public float readFloat() { return Float.intBitsToFloat(readInt()); }
  public void writeDouble(double value) { writeLong(Double.doubleToRawLongBits(value)); }
  public double readDouble() { return Double.longBitsToDouble(readLong()); }
  public void writeString(String value) { peer.call("writeString(Ljava/lang/String;)V", value); }
  public String readString() { return (String) peer.call("readString()Ljava/lang/String;"); }
  public void writeByteArray(byte[] bytes) { peer.call("writeByteArray([B)V", bytes); }
  public void writeByteArray(byte[] bytes, int offset, int count) { peer.call("writeByteArray([BII)V", bytes, offset, count); }
  public byte[] createByteArray() { return (byte[]) peer.call("createByteArray()[B"); }
}
