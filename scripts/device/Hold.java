import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import java.lang.reflect.Method;

public class Hold {
    public static void main(String[] a) throws Exception {
        int code = Integer.parseInt(a[0]);
        long ms = Long.parseLong(a[1]);
        Class<?> im = Class.forName("android.hardware.input.InputManager");
        Object inst = im.getMethod("getInstance").invoke(null);
        Method inj = im.getMethod("injectInputEvent", android.view.InputEvent.class, int.class);
        long t = SystemClock.uptimeMillis();
        KeyEvent down = new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD);
        System.out.println("down " + inj.invoke(inst, down, 0));
        Thread.sleep(ms);
        long u = SystemClock.uptimeMillis();
        KeyEvent up = new KeyEvent(t, u, KeyEvent.ACTION_UP, code, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD);
        System.out.println("up " + inj.invoke(inst, up, 0));
    }
}
