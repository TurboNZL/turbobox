package app.turbobox;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.List;
import org.junit.Test;

public class BarItemsTest {
    @Test
    public void aSavedOrderFromBeforeTheLockWasRemovedStillWorks() {
        List<String> order = BarItems.merge("pause,both,record,captions,mute,timer,mini,layout,hide,rotate,lock,volume,settings,close");
        assertFalse(order.contains("lock"));
        assertFalse(order.contains("captions"));
        assertEquals("pause", order.get(0));
        assertEquals(BarItems.ALL.length, order.size());
    }

    @Test
    public void aButtonAddedLaterJoinsAtTheEnd() {
        List<String> order = BarItems.merge("close,settings");
        assertEquals("close", order.get(0));
        assertEquals("settings", order.get(1));
        assertEquals(BarItems.ALL.length, order.size());
    }
}
