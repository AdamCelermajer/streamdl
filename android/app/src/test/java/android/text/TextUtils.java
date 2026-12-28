package android.text;

/** On the host Android's own classes throw. Media3 asks this one for the names of tracks. */
public final class TextUtils {
    public static boolean isEmpty(CharSequence text) {
        return text == null || text.length() == 0;
    }
}
