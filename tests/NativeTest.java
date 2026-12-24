// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import me.jxl.kiosk.plugins.OverlayFactory;
import me.jxl.kiosk.plugins.PluginHost;

/** The native screensaver: how the plugin chooses it, what it downloads and the scenes it hands to the views. */
public final class NativeTest {
    static final String SHORT = "https://photos.app.goo.gl/abc123";
    static final String LH3 = "https://lh3.googleusercontent.com/pw/";

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static void await(BooleanSupplier condition, String message) throws InterruptedException {
        long end = System.nanoTime() + 5_000_000_000L;
        while (!condition.getAsBoolean() && System.nanoTime() < end) Thread.sleep(10);
        check(condition.getAsBoolean(), message);
    }

    static String item(String id, int width, int height) {
        return "[\"" + id + "\",[\"" + LH3 + id + "\"," + width + "," + height + ",null,null,null,null,null,[null,null,1],[1000000]],"
            + "981173106000,\"exampleHash000\",3600000]";
    }

    /** A Google album of three photos whose downloads are far beyond the HTML page limit. */
    static class FakeHttp implements Http {
        final List<String> requests = new CopyOnWriteArrayList<>();
        /** Far beyond an HTML page's limit unless a test lowers it. */
        int imageBytes = 900_000;
        @Override public Response request(String url, String body, String type, Map<String, String> headers, int max) {
            requests.add(url);
            if (url.equals(SHORT)) {
                String page = "<html><head><link rel=\"canonical\" href=\"https://photos.google.com/share/AF1QipAlbumIdentifier0123456789?key=Sharekey_0123-abc\">"
                    + "</head><script>AF_initDataCallback({data:[null,[" + item("AF1QipPhotoOne00000000", 4000, 3000) + ","
                    + item("AF1QipPhotoTwo00000000", 3000, 4000) + "," + item("AF1QipPhotoThree000000", 1920, 1080) + "]]});</script></html>";
                return new Response(200, "https://photos.google.com/share/AF1QipAlbumIdentifier0123456789?key=Sharekey_0123-abc",
                    page.getBytes(StandardCharsets.UTF_8));
            }
            if (url.startsWith("https://photos.google.com/_/PhotosUi/data/batchexecute")) return new Response(500, url, new byte[0]);
            if (url.startsWith(LH3)) {
                byte[] image = new byte[imageBytes];
                image[0] = (byte) 0xFF; image[1] = (byte) 0xD8;
                return new Response(200, url, image);
            }
            return new Response(404, url, new byte[0]);
        }
    }

    /** Stands in for Android's decoder, which cannot run off a device. */
    static final class FakeDecoder implements Native.Decoder {
        final List<String> calls = new CopyOnWriteArrayList<>();
        @Override public Native.Picture decode(byte[] image, int maxWidth, int maxHeight, Album.Photo photo, int originX, int originY) {
            calls.add(image.length + ":" + maxWidth + "x" + maxHeight);
            return new Native.Picture(null, null, photo, maxWidth, maxHeight, originX, originY);
        }
    }

    static class Host implements PluginHost {
        volatile OverlayFactory factory;
        volatile String nativeKey;
        final List<String> pages = new CopyOnWriteArrayList<>();
        volatile String status;
        volatile int reportedWidth = 2560, reportedHeight = 1600;
        @Override public void publishScreensaverView(String key, String title, OverlayFactory factory) {
            check(GooglePhotosPlugin.KEY.equals(key) && GooglePhotosPlugin.TITLE.equals(title), "Same key and title as the HTML renderer");
            this.nativeKey = key;
            this.factory = factory;
        }
        @Override public void publishScreensaver(String key, String title, String html) { pages.add(html); }
        @Override public void subscribe(String event) {}
        @Override public void executeCommand(String command, Map<String, Object> arguments, CommandCallback callback) {
            if ("getDeviceInfo".equals(command)) {
                Map<String, Object> info = new HashMap<>();
                info.put("screenWidth", reportedWidth); info.put("screenHeight", reportedHeight);
                callback.onResult(true, info, null);
            } else callback.onResult(true, false, null);
        }
        @Override public void status(String message, boolean error) { status = message; }
        @Override public void showWindow(String title, String message, String buttonLabel) {}
        @Override public void hideWindow() {}
        @Override public void log(String message) {}
    }

    /**
     * A Kiosk Satellite build that gives screensaver views their touches. With closesWorks false it is a release up
     * to 2026.12.33, or the plugin lacks host.control, so the six-argument call is refused.
     */
    static class TouchHost extends Host {
        final boolean closesWorks;
        volatile String published;
        final List<String> commands = new CopyOnWriteArrayList<>();
        final List<String> subscribed = new CopyOnWriteArrayList<>();
        TouchHost(boolean closesWorks) { this.closesWorks = closesWorks; }
        @Override public void publishScreensaverView(String key, String title, OverlayFactory factory) {
            super.publishScreensaverView(key, title, factory);
            published = "plain";
        }
        @Override public void publishScreensaverView(String key, String title, OverlayFactory factory, boolean touch) {
            super.publishScreensaverView(key, title, factory);
            published = touch ? "taps" : "plain";
        }
        @Override public void publishScreensaverView(String key, String title, OverlayFactory factory, boolean touch,
                                                     boolean alarms, boolean closes) {
            if (!closesWorks) throw new IllegalStateException("host.control is not declared");
            check(touch && !alarms && closes, "Every touch, no alarms");
            super.publishScreensaverView(key, title, factory);
            published = "all";
        }
        @Override public void subscribe(String event) { subscribed.add(event); }
        @Override public void executeCommand(String command, Map<String, Object> arguments, CommandCallback callback) {
            commands.add(command);
            super.executeCommand(command, arguments, callback);
        }
    }

    static void touchesClassify() {
        int w = 1920, h = 1200;
        float d = 2;
        check(Touches.classify(100, 600, 102, 601, 120, w, h, d, true) == Touches.Action.PREVIOUS, "Tap on the left fifth");
        check(Touches.classify(1850, 600, 1849, 598, 120, w, h, d, true) == Touches.Action.NEXT, "Tap on the right fifth");
        check(Touches.classify(960, 600, 960, 600, 120, w, h, d, true) == Touches.Action.CLOSE, "Tap in the middle closes");
        check(Touches.classify(960, 600, 960, 600, 120, w, h, d, false) == Touches.Action.NONE, "Unless a double tap closes it");
        check(Touches.classify(100, 600, 100, 600, 900, w, h, d, true) == Touches.Action.NONE, "A long press is not a tap");
        check(Touches.classify(1400, 600, 900, 640, 250, w, h, d, true) == Touches.Action.NEXT, "Swipe left: next");
        check(Touches.classify(500, 600, 1000, 560, 250, w, h, d, true) == Touches.Action.PREVIOUS, "Swipe right: previous");
        check(Touches.classify(960, 300, 1000, 900, 250, w, h, d, true) == Touches.Action.NONE, "A vertical swipe does nothing");
        check(Touches.classify(960, 600, 1060, 600, 250, w, h, d, true) == Touches.Action.NONE, "Too short for a swipe");
        check(Touches.classify(1400, 600, 900, 600, 3000, w, h, d, true) == Touches.Action.NONE, "Too slow for a swipe");
        // A swipe that ends on an edge is still a swipe, not a tap there.
        check(Touches.classify(1000, 600, 200, 600, 300, w, h, d, true) == Touches.Action.NEXT, "Swipe ending on the left edge");
    }

    static String showing(Recorder view) { return view.last().current.picture.photo.id; }

    static void step(Recorder view, Runnable action) throws Exception {
        int before = view.scenes.size();
        action.run();
        await(() -> view.scenes.size() > before, "Slide after a step");
    }

    static void touchNavigation() throws Exception {
        FakeHttp http = new FakeHttp();
        TouchHost host = new TouchHost(true);
        GooglePhotosPlugin plugin = new GooglePhotosPlugin(http, new SourcesTest.FakeShrinker(), new FakeDecoder());
        try {
            plugin.start(host, settings(SHORT));
            check("all".equals(host.published), "Newest Kiosk Satellite: every touch goes to the view: " + host.published);
            check(host.subscribed.contains("screensaver.slide"), "Slide buttons subscribed: " + host.subscribed);
            Native.Screen screen = screenOf(host.factory);
            check(screen.touchMode() == Native.Screen.TOUCH_ALL, "Touch mode: all");
            Recorder view = new Recorder();
            screen.attach(view);
            await(() -> view.last() != null && !view.last().isMessage(), "First slide shown");
            List<String> seen = new ArrayList<>();
            seen.add(showing(view));
            for (int i = 0; i < 3; i++) {
                step(view, () -> plugin.execute("next", Collections.<String, Object>emptyMap()));
                seen.add(showing(view));
            }
            // Back by touch, by Home Assistant's button and by the command.
            step(view, () -> screen.touched(Touches.Action.PREVIOUS));
            check(showing(view).equals(seen.get(2)), "Back one by touch: " + seen + " " + showing(view));
            Map<String, Object> previous = new HashMap<>();
            previous.put("direction", "previous");
            step(view, () -> { try { plugin.onEvent("ks.screensaver.slide", previous); } catch (Exception e) { throw new RuntimeException(e); } });
            check(showing(view).equals(seen.get(1)), "Back one by the slide button");
            step(view, () -> plugin.execute("previous", Collections.<String, Object>emptyMap()));
            check(showing(view).equals(seen.get(0)), "Back one by the command");
            // Nothing before the first: it stays.
            step(view, () -> screen.touched(Touches.Action.PREVIOUS));
            check(showing(view).equals(seen.get(0)), "Stays on the oldest slide");
            // Forward replays the same slides before new ones.
            Map<String, Object> next = new HashMap<>();
            next.put("direction", "next");
            step(view, () -> screen.touched(Touches.Action.NEXT));
            check(showing(view).equals(seen.get(1)), "Forward replays by touch");
            step(view, () -> { try { plugin.onEvent("ks.screensaver.slide", next); } catch (Exception e) { throw new RuntimeException(e); } });
            check(showing(view).equals(seen.get(2)), "Forward replays by the slide button");
            step(view, () -> plugin.execute("next", Collections.<String, Object>emptyMap()));
            check(showing(view).equals(seen.get(3)), "Forward replays by the command");
            int before = view.scenes.size();
            step(view, () -> screen.touched(Touches.Action.NEXT));
            check(view.scenes.size() > before, "Past the newest, a new slide");
            // A tap in the middle closes the screensaver.
            screen.touched(Touches.Action.CLOSE);
            await(() -> host.commands.contains("stopScreensaver"), "Closed with stopScreensaver: " + host.commands);
            // Turning the setting off hands touches back to Kiosk Satellite.
            Map<String, Object> off = settings(SHORT);
            off.put("touchNavigation", false);
            plugin.configure(off);
            check("plain".equals(host.published) && screen.touchMode() == Native.Screen.TOUCH_NONE, "Touch off: " + host.published);
        } finally {
            plugin.stop();
        }
    }

    static void touchFallbacks() throws Exception {
        // Releases up to 2026.12.33, or no host.control: taps and swipes, and a double tap closes it.
        TouchHost taps = new TouchHost(false);
        GooglePhotosPlugin plugin = new GooglePhotosPlugin(new FakeHttp(), new SourcesTest.FakeShrinker(), new FakeDecoder());
        try {
            plugin.start(taps, settings(SHORT));
            check("taps".equals(taps.published), "Falls back to taps: " + taps.published);
            check(screenOf(taps.factory).touchMode() == Native.Screen.TOUCH_TAPS, "Touch mode: taps");
        } finally {
            plugin.stop();
        }
        // Before 2026.11.4: touches stay with Kiosk Satellite, and touch actions are ignored.
        Host old = new Host();
        plugin = new GooglePhotosPlugin(new FakeHttp(), new SourcesTest.FakeShrinker(), new FakeDecoder());
        try {
            plugin.start(old, settings(SHORT));
            Native.Screen screen = screenOf(old.factory);
            check(screen.touchMode() == Native.Screen.TOUCH_NONE, "Older Kiosk Satellite keeps touches");
            Recorder view = new Recorder();
            screen.attach(view);
            await(() -> view.last() != null && !view.last().isMessage(), "First slide shown");
            int before = view.scenes.size();
            screen.touched(Touches.Action.NEXT);
            Thread.sleep(300);
            check(view.scenes.size() == before, "No step without touch");
        } finally {
            plugin.stop();
        }
    }

    /** A Kiosk Satellite build from before native screensavers, whose interface lacks the method. */
    static final class OldHost extends Host {
        @Override public void publishScreensaverView(String key, String title, OverlayFactory factory) {
            throw new AbstractMethodError("publishScreensaverView");
        }
    }

    static Map<String, Object> settings(String links) {
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("albumLinks", links);
        settings.put("interval", 30);
        settings.put("transition", "Crossfade");
        settings.put("fadeSeconds", 1.5);
        settings.put("horizontalFit", GooglePhotosPlugin.FIT_FILL);
        settings.put("verticalFit", GooglePhotosPlugin.FIT_BLUR);
        settings.put("maxSize", "2560 px");
        settings.put("dateCaption", "Off");
        return settings;
    }

    /** Records scenes as a view would receive them. */
    static final class Recorder implements Native.Display {
        final List<Native.Scene> scenes = new CopyOnWriteArrayList<>();
        @Override public void show(Native.Scene scene) { scenes.add(scene); }
        Native.Scene last() { return scenes.isEmpty() ? null : scenes.get(scenes.size() - 1); }
    }

    public static void main(String[] args) throws Exception {
        java.util.Locale.setDefault(java.util.Locale.US);
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        nativeSlideshow();
        portraitPairs();
        stackedPairs();
        touchesClassify();
        touchNavigation();
        touchFallbacks();
        viewSizeDecides();
        fallbackOnOlderHosts();
        screenKeepsLatestScene();
        System.out.println("NativeTest passed");
    }

    /** The Screen inside the plugin, through the factory's constructor argument. */
    static Native.Screen screenOf(OverlayFactory factory) throws Exception {
        java.lang.reflect.Field field = SlideshowView.Factory.class.getDeclaredField("screen");
        field.setAccessible(true);
        return (Native.Screen) field.get(factory);
    }

    static void nativeSlideshow() throws Exception {
        FakeHttp http = new FakeHttp();
        FakeDecoder decoder = new FakeDecoder();
        Host host = new Host();
        GooglePhotosPlugin plugin = new GooglePhotosPlugin(http, new SourcesTest.FakeShrinker(), decoder);
        try {
            plugin.start(host, settings(SHORT));
            check(host.factory instanceof SlideshowView.Factory, "Native renderer published");
            Native.Screen screen = screenOf(host.factory);
            Recorder view = new Recorder();
            screen.attach(view);
            await(() -> view.last() != null && !view.last().isMessage(), "First photo shown natively");
            check(host.pages.isEmpty(), "No HTML page ever replaces the native renderer");
            check(view.scenes.get(0).isMessage() && "Loading photos...".equals(view.scenes.get(0).title), "Loading message first");

            Native.Scene first = view.last();
            check(first.previous == null && first.current.picture.photo != null, "First photo has nothing to fade from");
            // 900 KB downloads would not fit an HTML page. Natively they are decoded as they are, with no retries.
            check(decoder.calls.get(0).startsWith("900000:"), "Full download decoded: " + decoder.calls);
            for (String url : http.requests) {
                if (url.startsWith(LH3)) check(!url.contains("-l"), "Requested at the service's full quality: " + url);
                // The 4:3 photo fills the 2560x1600 screen, so it is requested to cover it.
                if (url.contains("PhotoOne")) check(url.endsWith("=w2560-h1920-rw"), "Cover size for a filled photo: " + url);
                if (url.contains("PhotoTwo")) check(url.endsWith("=w2560-h1600-rw"), "Screen size for a whole photo: " + url);
            }
            int lh3 = 0;
            for (String url : http.requests) if (url.startsWith(LH3)) lh3++;
            await(() -> decoder.calls.size() >= 2, "Next photo prefetched");
            check(lh3 <= 2, "One download per photo, no size retries: " + lh3);

            int before = view.scenes.size();
            plugin.execute("next", Collections.<String, Object>emptyMap());
            await(() -> view.scenes.size() > before, "Next photo");
            Native.Scene second = view.last();
            check(second.previous != null && second.previous.picture == first.current.picture, "Fades from the photo before");
            check(second.previous.start == first.current.start, "The previous photo keeps its zoom progress");
            check(second.fadeStart == second.current.start && second.current.start >= first.current.start, "Fade starts with the new photo");
            check(second.style.crossfade && second.style.fadeSeconds == 1.5, "Style carried in the scene");

            Map<String, Object> cut = settings(SHORT);
            cut.put("transition", "Cut");
            cut.put("horizontalFit", GooglePhotosPlugin.FIT_PLAIN);
            cut.put("verticalFit", GooglePhotosPlugin.FIT_PLAIN);
            int count = view.scenes.size();
            plugin.configure(cut);
            await(() -> view.scenes.size() > count, "Redrawn after a settings change");
            Native.Scene redrawn = view.last();
            check(redrawn.previous == null && redrawn.current.picture == second.current.picture, "Same photo redrawn");
            check(redrawn.current.start == second.current.start, "Redraw keeps the photo's zoom progress");
            check(redrawn.current.fit == Slides.Fit.PLAIN && !redrawn.style.crossfade, "New style applied");

            plugin.configure(settings(""));
            await(() -> view.last().isMessage() && view.last().detail.contains("Paste a shared album link"), "Setup message drawn natively");
            check(host.pages.isEmpty(), "Still no HTML pages");
        } finally {
            plugin.stop();
        }
    }

    static String itemTaken(String id, int width, int height, long taken) {
        return "[\"" + id + "\",[\"" + LH3 + id + "\"," + width + "," + height + ",null,null,null,null,null,[null,null,1],[1000000]],"
            + taken + ",\"exampleHash000\",3600000]";
    }

    /** Four vertical photos from two occasions half a year apart, and one horizontal photo. */
    static final class PortraitHttp extends FakeHttp {
        static final long T = 1_700_000_000_000L, DAY = 86_400_000L;
        PortraitHttp() { imageBytes = 50_000; }
        @Override public Response request(String url, String body, String type, Map<String, String> headers, int max) {
            if (!url.equals(SHORT)) return super.request(url, body, type, headers, max);
            String page = "<html><head><link rel=\"canonical\" href=\"https://photos.google.com/share/AF1QipAlbumIdentifier0123456789?key=Sharekey_0123-abc\">"
                + "</head><script>AF_initDataCallback({data:[null,["
                + itemTaken("AF1QipPartyOne00000000", 3000, 4000, T) + ","
                + itemTaken("AF1QipBeachOne00000000", 3000, 4000, T + 200 * DAY) + ","
                + itemTaken("AF1QipWidePhoto0000000", 4000, 3000, T + 90 * DAY) + ","
                + itemTaken("AF1QipPartyTwo00000000", 3000, 4000, T + DAY) + ","
                + itemTaken("AF1QipBeachTwo00000000", 3000, 4000, T + 201 * DAY) + "]]});</script></html>";
            return new Response(200, "https://photos.google.com/share/AF1QipAlbumIdentifier0123456789?key=Sharekey_0123-abc",
                page.getBytes(StandardCharsets.UTF_8));
        }
    }

    static void portraitPairs() throws Exception {
        PortraitHttp http = new PortraitHttp();
        FakeDecoder decoder = new FakeDecoder();
        Host host = new Host();
        GooglePhotosPlugin plugin = new GooglePhotosPlugin(http, new SourcesTest.FakeShrinker(), decoder);
        try {
            plugin.start(host, settings(SHORT));
            Native.Screen screen = screenOf(host.factory);
            Recorder view = new Recorder();
            screen.attach(view);
            await(() -> view.last() != null && !view.last().isMessage(), "First slide shown");
            int pairs = 0;
            for (int step = 0; step < 8; step++) {
                Native.Layer layer = view.last().current;
                if (Pairs.portrait(layer.picture.photo)) {
                    check(layer.partner != null, "Vertical photos never show alone here: " + layer.picture.photo.id);
                    pairs++;
                    String left = layer.picture.photo.id, right = layer.partner.photo.id;
                    check(Pairs.portrait(layer.partner.photo), "Partner is vertical: " + right);
                    check(left.substring(0, 11).equals(right.substring(0, 11)), "Paired with the same occasion: " + left + " " + right);
                    check(layer.picture.photo.taken < layer.partner.photo.taken, "Earlier photo on the left: " + left + " " + right);
                    // Each half is decoded for half the 2560x1600 screen and fills it.
                    check(layer.picture.width < 1300 && layer.partner.width < 1300, "Half-width pictures: " + decoder.calls);
                    check(layer.fit == Slides.Fit.FILL && layer.partnerFit == Slides.Fit.FILL, "Each half fills its side");
                    check("#FFFFFF".equals(layer.divider), "White line between the pair by default: " + layer.divider);
                } else {
                    check(layer.partner == null, "A horizontal photo shows alone");
                }
                int before = view.scenes.size();
                plugin.execute("next", Collections.<String, Object>emptyMap());
                await(() -> view.scenes.size() > before, "Next slide");
            }
            check(pairs >= 4, "Pairs shown: " + pairs);

            // Turning pairing off replaces a pair on screen with a single photo.
            while (view.last().current.partner == null) {
                int before = view.scenes.size();
                plugin.execute("next", Collections.<String, Object>emptyMap());
                await(() -> view.scenes.size() > before, "Next slide");
            }
            Map<String, Object> off = settings(SHORT);
            off.put("pairPortraits", false);
            int count = view.scenes.size();
            plugin.configure(off);
            await(() -> view.scenes.size() > count && view.last().current.partner == null, "Single photo after pairing is turned off");
            for (int step = 0; step < 5; step++) {
                check(view.last().current.partner == null, "No pairs while off");
                int before = view.scenes.size();
                plugin.execute("next", Collections.<String, Object>emptyMap());
                await(() -> view.scenes.size() > before, "Next slide");
            }
        } finally {
            plugin.stop();
        }
    }

    /** Four horizontal photos from two occasions half a year apart, and one vertical photo. */
    static final class LandscapeHttp extends FakeHttp {
        static final long T = 1_700_000_000_000L, DAY = 86_400_000L;
        LandscapeHttp() { imageBytes = 50_000; }
        @Override public Response request(String url, String body, String type, Map<String, String> headers, int max) {
            if (!url.equals(SHORT)) return super.request(url, body, type, headers, max);
            String page = "<html><head><link rel=\"canonical\" href=\"https://photos.google.com/share/AF1QipAlbumIdentifier0123456789?key=Sharekey_0123-abc\">"
                + "</head><script>AF_initDataCallback({data:[null,["
                + itemTaken("AF1QipPartyOne00000000", 4000, 3000, T + DAY) + ","
                + itemTaken("AF1QipBeachOne00000000", 1920, 1080, T + 200 * DAY) + ","
                + itemTaken("AF1QipTallPhoto0000000", 3000, 4000, T + 90 * DAY) + ","
                + itemTaken("AF1QipPartyTwo00000000", 4000, 3000, T) + ","
                + itemTaken("AF1QipBeachTwo00000000", 1920, 1080, T + 201 * DAY) + "]]});</script></html>";
            return new Response(200, "https://photos.google.com/share/AF1QipAlbumIdentifier0123456789?key=Sharekey_0123-abc",
                page.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** On a portrait screen, horizontal photos are stacked one above the other. */
    static void stackedPairs() throws Exception {
        LandscapeHttp http = new LandscapeHttp();
        FakeDecoder decoder = new FakeDecoder();
        Host host = new Host();
        host.reportedWidth = 1600;
        host.reportedHeight = 2560;
        GooglePhotosPlugin plugin = new GooglePhotosPlugin(http, new SourcesTest.FakeShrinker(), decoder);
        try {
            plugin.start(host, settings(SHORT));
            Native.Screen screen = screenOf(host.factory);
            Recorder view = new Recorder();
            screen.attach(view);
            screen.resized(1600, 2560);
            await(() -> view.last() != null && !view.last().isMessage(), "First slide shown");
            await(() -> host.status != null && host.status.contains("Stacked pairs on for this 1600x2560 screen, 4 horizontal photos."),
                "Status reports stacked pairs: " + host.status);
            int pairs = 0;
            for (int step = 0; step < 8; step++) {
                Native.Layer layer = view.last().current;
                if (Pairs.landscape(layer.picture.photo)) {
                    check(layer.partner != null, "Horizontal photos never show alone here: " + layer.picture.photo.id);
                    pairs++;
                    String top = layer.picture.photo.id, bottom = layer.partner.photo.id;
                    check(layer.stacked, "Pair is stacked on a portrait screen");
                    check(top.substring(0, 11).equals(bottom.substring(0, 11)), "Paired with the same occasion: " + top + " " + bottom);
                    check(layer.picture.photo.taken < layer.partner.photo.taken, "Earlier photo on top: " + top + " " + bottom);
                    // Each half is decoded for half the 1600x2560 screen's height and fills it.
                    check(layer.picture.height < 1400 && layer.partner.height < 1400, "Half-height pictures: " + decoder.calls);
                    check(layer.fit == Slides.Fit.FILL && layer.partnerFit == Slides.Fit.FILL, "Each half fills its part");
                } else {
                    check(layer.partner == null, "A vertical photo shows alone on a portrait screen");
                }
                int before = view.scenes.size();
                plugin.execute("next", Collections.<String, Object>emptyMap());
                await(() -> view.scenes.size() > before, "Next slide");
            }
            check(pairs >= 4, "Stacked pairs shown: " + pairs);

            // Turning the kiosk to landscape replaces a stacked pair at once.
            while (view.last().current.partner == null) {
                int before = view.scenes.size();
                plugin.execute("next", Collections.<String, Object>emptyMap());
                await(() -> view.scenes.size() > before, "Next slide");
            }
            int count = view.scenes.size();
            screen.resized(2560, 1600);
            await(() -> view.scenes.size() > count && !view.last().current.stacked, "Stacked pair replaced after turning");
        } finally {
            plugin.stop();
        }
    }

    /** A kiosk that reports its natural portrait size while the view it draws in is landscape. */
    static void viewSizeDecides() throws Exception {
        PortraitHttp http = new PortraitHttp();
        FakeDecoder decoder = new FakeDecoder();
        Host host = new Host();
        host.reportedWidth = 1600;
        host.reportedHeight = 2560;
        GooglePhotosPlugin plugin = new GooglePhotosPlugin(http, new SourcesTest.FakeShrinker(), decoder);
        try {
            plugin.start(host, settings(SHORT));
            Native.Screen screen = screenOf(host.factory);
            Recorder view = new Recorder();
            screen.attach(view);
            await(() -> view.last() != null && !view.last().isMessage(), "First slide shown");
            // Reported portrait, the album's one horizontal photo has no partner to stack with.
            await(() -> host.status != null && host.status.contains("Stacked pairs on for this 1600x2560 screen as reported, 1 horizontal photo."),
                "Status reports stacked pairs for the reported portrait screen: " + host.status);
            for (int step = 0; step < 3; step++) {
                check(view.last().current.partner == null, "No pairs while the screen seems portrait");
                int before = view.scenes.size();
                plugin.execute("next", Collections.<String, Object>emptyMap());
                await(() -> view.scenes.size() > before, "Next slide");
            }
            // The view is laid out landscape. Its size wins over the reported one.
            screen.resized(2560, 1600);
            await(() -> host.status != null && host.status.contains("Side-by-side pairs on for this 2560x1600 screen, 4 vertical photos."),
                "Status reports pairing on: " + host.status);
            boolean paired = false;
            for (int step = 0; step < 6 && !paired; step++) {
                paired = view.last().current.partner != null;
                int before = view.scenes.size();
                plugin.execute("next", Collections.<String, Object>emptyMap());
                await(() -> view.scenes.size() > before, "Next slide");
            }
            check(paired, "Pairs once the view is landscape");
            check(view.last().current.picture.width < 2600, "Downloads sized for the landscape view");
        } finally {
            plugin.stop();
        }
    }

    static void fallbackOnOlderHosts() throws Exception {
        FakeHttp http = new FakeHttp();
        http.imageBytes = 50_000;
        FakeDecoder decoder = new FakeDecoder();
        OldHost host = new OldHost();
        GooglePhotosPlugin plugin = new GooglePhotosPlugin(http, new SourcesTest.FakeShrinker(), decoder);
        try {
            plugin.start(host, settings(SHORT));
            await(() -> !host.pages.isEmpty() && host.pages.get(host.pages.size() - 1).contains("data:image"), "HTML slideshow on an older host");
            check(decoder.calls.isEmpty(), "No native decoding on an older host");
        } finally {
            plugin.stop();
        }
    }

    static void screenKeepsLatestScene() {
        Native.Screen screen = new Native.Screen();
        screen.show(Native.Scene.message("One", ""));
        screen.show(Native.Scene.message("Two", "detail"));
        Recorder late = new Recorder();
        screen.attach(late);
        check(late.scenes.size() == 1 && "Two".equals(late.last().title), "A view created later gets the latest scene at once");
        screen.show(Native.Scene.message("Three", ""));
        check(late.scenes.size() == 2, "Attached views get new scenes");
        screen.detach(late);
        screen.show(Native.Scene.message("Four", ""));
        check(late.scenes.size() == 2 && screen.displays() == 0, "Destroyed views get nothing more");

        Album.Photo photo = new Album.Photo("p", LH3 + "p", 100, 100, 0);
        Native.Picture a = new Native.Picture(null, null, photo, 100, 100, 50, 50);
        Native.Layer previous = new Native.Layer(a, Slides.Fit.FILL, "", 1);
        Native.Layer current = new Native.Layer(a, Slides.Fit.BLUR, null, 2);
        Slides.Style cut = new Slides.Style(false, 1.5, false, 0.1, 30, 50, "#000000");
        check(Native.Scene.photo(previous, current, 2, cut).previous == null, "Cut drops the previous photo");
        check("".equals(current.caption), "No caption is an empty caption");
    }
}
