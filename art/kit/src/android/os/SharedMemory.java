package android.os;

import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.Closeable;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Memory that parts of the app share. It stays in this process. */
public final class SharedMemory implements Parcelable, Closeable {
  private static final class Block {
    final ByteBuffer bytes;
    int protection = OsConstants.PROT_READ | OsConstants.PROT_WRITE | OsConstants.PROT_EXEC;
    Block(int size) { bytes = ByteBuffer.allocateDirect(size); }
  }
  private static final Set<ByteBuffer> MAPPED = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
  private Block block;

  private SharedMemory(Block block) { this.block = block; }

  public static SharedMemory create(String name, int size) throws ErrnoException {
    if (size <= 0) throw new IllegalArgumentException("Size must be greater than zero");
    return new SharedMemory(new Block(size));
  }
  private Block open() { if (block == null) throw new IllegalStateException("Shared memory is closed"); return block; }
  public boolean setProtect(int prot) {
    Block b = open();
    if ((prot & ~7) != 0) throw new IllegalArgumentException("Invalid prot value");
    if ((prot & ~b.protection) != 0) return false; // a protection that was given up does not come back
    b.protection = prot;
    return true;
  }
  public int getSize() { return open().bytes.capacity(); }
  public ByteBuffer mapReadWrite() throws ErrnoException { return map(OsConstants.PROT_READ | OsConstants.PROT_WRITE, 0, getSize()); }
  public ByteBuffer mapReadOnly() throws ErrnoException { return map(OsConstants.PROT_READ, 0, getSize()); }
  public ByteBuffer map(int prot, int offset, int length) throws ErrnoException {
    Block b = open();
    if ((prot & ~7) != 0) throw new IllegalArgumentException("Invalid prot value");
    if (offset < 0 || length <= 0 || offset + length > b.bytes.capacity()) throw new IllegalArgumentException("Invalid offset or length");
    if ((prot & ~b.protection) != 0) throw new ErrnoException("mmap", OsConstants.EPERM);
    ByteBuffer view = b.bytes.duplicate();
    view.position(offset);
    view.limit(offset + length);
    view = view.slice();
    if ((prot & OsConstants.PROT_WRITE) == 0) view = view.asReadOnlyBuffer();
    MAPPED.add(view);
    return view;
  }
  public static void unmap(ByteBuffer buffer) { if (!MAPPED.remove(buffer)) throw new IllegalArgumentException("ByteBuffer wasn't created by #map(int, int, int)"); }
  @Override public void close() { block = null; }

  @Override public int describeContents() { return CONTENTS_FILE_DESCRIPTOR; }
  @Override public void writeToParcel(Parcel dest, int flags) { dest.writeStrongBinder(new Handle(open())); }
  private static final class Handle extends Binder { final Block block; Handle(Block block) { this.block = block; } }
  public static final Parcelable.Creator<SharedMemory> CREATOR = new Parcelable.Creator<>() {
    @Override public SharedMemory createFromParcel(Parcel in) { return new SharedMemory(((Handle) in.readStrongBinder()).block); }
    @Override public SharedMemory[] newArray(int size) { return new SharedMemory[size]; }
  };
}
