package app.turbobox;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PinTest {
    @Test
    public void addressesAreCompletedOrRejected() {
        assertEquals("https://meet.example.com/room", Pin.normalizeUrl("meet.example.com/room"));
        assertEquals("http://192.168.1.5:8080/x", Pin.normalizeUrl(" http://192.168.1.5:8080/x "));
        assertEquals("https://a.b", Pin.normalizeUrl("HTTPS://a.b".toLowerCase()));
        assertNull(Pin.normalizeUrl(""));
        assertNull(Pin.normalizeUrl("two words.com"));
        assertNull(Pin.normalizeUrl("ftp://example.com"));
        assertNull(Pin.normalizeUrl("javascript:alert(1)"));
        assertNull(Pin.normalizeUrl("https://"));
        assertNull(Pin.normalizeUrl(null));
    }

    @Test
    public void workflowSizeAndBarSettingsRoundTrip() {
        Pin p = Pin.create("Example", "https://video.example.com/live");
        assertTrue(!p.wfSize && !p.barOverlay);
        p.wfSize = true;
        p.wfPageWidth = 1920;
        p.wfZoom = 1.25f;
        p.wfAspect = 2;
        p.barOverlay = true;
        
        Pin q = Pin.fromJson(p.toJson());
        assertTrue(q.wfSize && q.barOverlay);
        assertEquals(1920, q.wfPageWidth);
        assertEquals(1.25f, q.wfZoom, 0.001f);
        assertEquals(2, q.wfAspect);
    }

    @Test
    public void anOldPinStartsWithItsOwnSizeAsTheWorkflowSize() {
        Pin p = Pin.create("Old", "https://a.example.com");
        p.pageWidth = 1600;
        p.zoom = 1.5f;
        org.json.JSONObject o = p.toJson();
        o.remove("wfPageWidth");
        o.remove("wfZoom");
        o.remove("wfAspect");
        Pin q = Pin.fromJson(o);
        assertEquals(1600, q.wfPageWidth);
        assertEquals(1.5f, q.wfZoom, 0.001f);
        assertEquals(1, q.wfAspect);
    }

    @Test
    public void roundTripsThroughJson() {
        Pin p = Pin.create("Stream", "https://video.example.com/live");
        p.zoom = 1.5f;
        p.volume = 0.8f;
        p.recordMode = 2;
        Pin q = Pin.fromJson(p.toJson());
        assertEquals(p.id, q.id);
        assertEquals("Stream", q.name);
        assertEquals(1.5f, q.zoom, 0.001f);
        assertEquals(1280, q.pageWidth);
        assertEquals(0.8f, q.volume, 0.001f);
        assertEquals(2, q.recordMode);
        assertEquals("video.example.com", q.host());
        assertEquals("S", q.initial());
    }

    @Test
    public void oldPinsWithoutNewFieldsStillLoad() throws Exception {
        Pin q = Pin.fromJson(new org.json.JSONObject("{\"id\":\"a\",\"name\":\"x\",\"url\":\"https://x.y\"}"));
        assertEquals(1f, q.zoom, 0.001f);
        assertEquals(1f, q.volume, 0.001f);
    }

    @Test
    public void recordingDefaultsAndOldPins() throws Exception {
        Pin p = Pin.create("x", "https://x.y");
        assertTrue(p.recordsOnOpen(true));          // follows the default
        assertTrue(!p.recordsOnOpen(false));
        p.recordMode = 1;
        assertTrue(p.recordsOnOpen(false));         // always
        p.recordMode = 2;
        assertTrue(!p.recordsOnOpen(true));         // never
        // saved before the default existed: a ticked box meant "always", an unticked one meant "follow"
        assertEquals(1, Pin.fromJson(new org.json.JSONObject("{\"id\":\"a\",\"autoRecord\":true}")).recordMode);
        assertEquals(0, Pin.fromJson(new org.json.JSONObject("{\"id\":\"a\",\"autoRecord\":false}")).recordMode);
    }

    @Test
    public void aspectSurvivesJsonAndIsClamped() throws Exception {
        Pin p = Pin.create("x", "https://x.y");
        p.aspect = 2;
        p.mobile = true;
        assertEquals(2, Pin.fromJson(p.toJson()).aspect);
        assertTrue(Pin.fromJson(p.toJson()).mobile);
        assertTrue(!Pin.fromJson(new org.json.JSONObject("{\"id\":\"a\"}")).mobile);   // desktop unless asked
        assertEquals(0, Pin.fromJson(new org.json.JSONObject("{\"id\":\"a\"}")).aspect);
        assertEquals(Pin.ASPECTS.length - 1, Pin.fromJson(new org.json.JSONObject("{\"id\":\"a\",\"aspect\":99}")).aspect);
        assertEquals(Pin.ASPECTS.length, Pin.ASPECT_LABELS.length);
    }

    @Test
    public void pinsCanBeReordered() {
        java.util.List<Pin> l = new java.util.ArrayList<>();
        for (String id : new String[]{"a", "b", "c", "d"}) l.add(new Pin(id, id, "https://x.y"));
        assertTrue(PinStore.move(l, "c", -1));
        assertEquals("a,c,b,d", ids(l));
        assertTrue(PinStore.move(l, "a", 1));
        assertEquals("c,a,b,d", ids(l));
        assertTrue(!PinStore.move(l, "c", -1));   // already first
        assertTrue(!PinStore.move(l, "d", 1));    // already last
        assertTrue(!PinStore.move(l, "zzz", 1));
        assertTrue(PinStore.move(l, "c", 99));    // runs to the end
        assertEquals("a,b,d,c", ids(l));
    }

    private static String ids(java.util.List<Pin> l) {
        StringBuilder sb = new StringBuilder();
        for (Pin p : l) sb.append(sb.length() == 0 ? "" : ",").append(p.id);
        return sb.toString();
    }

    @Test
    public void profilesKeepTheirOwnPinsAndOrder() throws Exception {
        java.util.List<Pin> l = new java.util.ArrayList<>();
        for (String id : new String[]{"a", "b", "c", "d"}) l.add(new Pin(id, id, "https://x.y"));
        l.get(1).profileId = "work";
        l.get(3).profileId = "work";
        assertTrue(PinStore.moveAmong(l, "d", -1, "work"));   // swaps with b, skipping the default profile's c
        assertEquals("a,d,b,c", ids(l));
        assertTrue(PinStore.moveAmong(l, "d", 1, "work"));   // and back: after b
        assertEquals("a,b,d,c", ids(l));
        assertTrue(!PinStore.moveAmong(l, "d", 1, "work"));   // last of its profile
        assertEquals("default", Pin.fromJson(new org.json.JSONObject("{\"id\":\"a\"}")).profileId);
        l.get(0).profileId = "work";
        assertEquals("work", Pin.fromJson(l.get(0).toJson()).profileId);
    }

    @Test
    public void aNewPageStartsWithTheDefaultsButIsItsOwnPage() {
        Pin template = new Pin(Pin.TEMPLATE_ID, "Default settings", "https://example.com");
        template.zoom = 1.5f;
        template.mobile = true;
        template.pageWidth = 1920;
        template.recordMode = 1;
        template.allowCamera = true;
        template.closeWorkflow = "abc123";
        template.profileId = "other";
        Pin p = Pin.createFrom(template, "Notes", "https://notes.example.com");
        assertEquals("Notes", p.name);
        assertEquals("https://notes.example.com", p.url);
        assertTrue(!p.id.equals(Pin.TEMPLATE_ID));
        assertEquals(1.5f, p.zoom, 0.001f);
        assertTrue(p.mobile && p.allowCamera);
        assertEquals(1920, p.pageWidth);
        assertEquals(1, p.recordMode);
        assertEquals("abc123", p.closeWorkflow);
        assertEquals(Profiles.DEFAULT, p.profileId);   // which profile it lands in is decided where it is pinned, never by the template
        assertTrue(!p.temporary && !p.incognito);
    }

    @Test
    public void theCloseWorkflowSurvivesSavingAndIsEmptyForOldPins() {
        Pin p = Pin.create("Example", "https://example.com");
        assertEquals("", p.closeWorkflow);
        p.closeWorkflow = "f00d";
        assertEquals("f00d", Pin.fromJson(p.toJson()).closeWorkflow);
        org.json.JSONObject old = p.toJson();
        old.remove("closeWorkflow");
        assertEquals("", Pin.fromJson(old).closeWorkflow);
    }
}
