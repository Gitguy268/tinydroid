package tinydroid;

import android.hardware.camera2.*;
import android.hardware.camera2.impl.CameraMetadataNative;
import android.os.Parcel;
import java.lang.reflect.*;
import java.util.*;

/**
 * CameraMetadataNative: numbers and the bytes that belong to them. Which number a name has is nobody's business but ours, because nothing here talks to a real camera of a phone; and what kind
 * of value it has follows from the type that the framework gives it.
 */
final class Tags {
    private static final int BYTE = 0, INT = 1, FLOAT = 2, LONG = 3, DOUBLE = 4, RATIONAL = 5;
    private static final HashMap<String, Integer> NUMBERS = new HashMap<>(); private static final ArrayList<Integer> KINDS = new ArrayList<>();
    private static final HashMap<Long, TreeMap<Integer, byte[]>> ALL = new HashMap<>(); private static long last;

    private static int kind(String t) {
        for (String x : new String[] { "Rational", "ColorSpaceTransform" }) if (t.contains(x)) return RATIONAL;
        for (String x : new String[] { "Double", "double" }) if (t.contains(x)) return DOUBLE;
        for (String x : new String[] { "Float", "float", "[F", "SizeF", "RggbChannelVector", "TonemapCurve" }) if (t.contains(x)) return FLOAT;
        for (String x : new String[] { "Long", "long", "[J", "StreamConfigurationDuration" }) if (t.contains(x)) return LONG;
        for (String x : new String[] { "Boolean", "boolean", "[Z", "Byte", "byte", "[B", "String" }) if (t.contains(x)) return BYTE;
        return INT;
    }
    private static synchronized int number(String name) {
        if (NUMBERS.isEmpty()) for (Class<?> c : new Class<?>[] { CameraCharacteristics.class, CaptureRequest.class, CaptureResult.class }) for (Field f : c.getDeclaredFields()) if (Modifier.isStatic(f.getModifiers()) && f.getType().getSimpleName().equals("Key")) try {
            f.setAccessible(true); Object k = f.get(null);
            CameraMetadataNative.Key<?> n = k instanceof CameraCharacteristics.Key ? ((CameraCharacteristics.Key<?>) k).getNativeKey() : k instanceof CaptureRequest.Key ? ((CaptureRequest.Key<?>) k).getNativeKey() : ((CaptureResult.Key<?>) k).getNativeKey();
            if (NUMBERS.putIfAbsent(n.getName(), KINDS.size()) == null) KINDS.add(kind(n.getTypeReference().getType().toString()));
        } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        Integer i = NUMBERS.get(name); if (i == null) throw new IllegalArgumentException("Could not find tag for key '" + name + "'"); return i;
    }
    private static synchronized TreeMap<Integer, byte[]> of(long p) { TreeMap<Integer, byte[]> m = ALL.get(p); if (m == null) throw new IllegalStateException("Metadata object was already closed"); return m; }
    private static synchronized long add(TreeMap<Integer, byte[]> m) { ALL.put(++last, m); return last; }

    static long nativeAllocate() { return add(new TreeMap<>()); }
    static long nativeAllocateCopy(long p) { synchronized (Tags.class) { return add(new TreeMap<>(of(p))); } }
    static synchronized void nativeClose(long p) { ALL.remove(p); }
    static synchronized int nativeGetEntryCount(long p) { return of(p).size(); }
    static synchronized boolean nativeIsEmpty(long p) { return of(p).isEmpty(); }
    static int nativeGetTagFromKey(String k, long vendor) { return number(k); }
    static int nativeGetTagFromKeyLocal(long p, String k) { return number(k); }
    static synchronized int nativeGetTypeFromTag(int t, long vendor) { if (t < 0 || t >= KINDS.size()) throw new IllegalArgumentException("Tag (" + t + ") did not have a type"); return KINDS.get(t); }
    static int nativeGetTypeFromTagLocal(long p, int t) { return nativeGetTypeFromTag(t, 0); }
    static synchronized byte[] nativeReadValues(int t, long p) { byte[] b = of(p).get(t); return b == null ? null : b.clone(); }
    static synchronized void nativeWriteValues(int t, byte[] b, long p) { if (b == null) of(p).remove(t); else of(p).put(t, b.clone()); }
    static synchronized void nativeSwap(long a, long b) { TreeMap<Integer, byte[]> x = of(a); ALL.put(a, of(b)); ALL.put(b, x); }
    static synchronized void nativeWriteToParcel(Parcel o, long p) { TreeMap<Integer, byte[]> m = of(p); o.writeInt(m.size()); for (Map.Entry<Integer, byte[]> e : m.entrySet()) { o.writeInt(e.getKey()); o.writeByteArray(e.getValue()); } }
    static synchronized void nativeReadFromParcel(Parcel i, long p) { TreeMap<Integer, byte[]> m = of(p); m.clear(); for (int n = i.readInt(); n > 0; n--) { int t = i.readInt(); m.put(t, i.createByteArray()); } }
}
