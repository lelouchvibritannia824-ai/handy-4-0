package de.taschenhandy;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.world.level.Level;

import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** Apps und Layout. Kleines und grosses Handy zeigen genau dasselbe. */
public final class Phone {
    public enum View { HOME, CONTACTS, CHATS, CHAT, PLACE, GALLERY, PHOTO, LINK }

    public record Hit(int x, int y, int w, int h, Runnable action) {}
    private record Row(String label, int color, Runnable action) {}

    public static final int W = 100, H = 176;
    private static final int GRAY = 0xFF334155, GREEN = 0xFF16A34A, RED = 0xFFDC2626, BLUE = 0xFF2563EB;
    private static final String[] APPS = {"Kontakte", "Chats", "Kamera", "Galerie", "Ort", "Discord"};
    private static final int[] APP_COLORS = {0xFF2563EB, 0xFF16A34A, 0xFF52525B, 0xFFD97706, 0xFFE11D48, 0xFF4F46E5};

    public static View view = View.HOME;
    public static int selected;
    private static String peer = "";
    private static Path photo;
    private static final List<Hit> HITS = new ArrayList<>();

    private Phone() {}

    public static List<Hit> hits() { return HITS; }
    public static boolean typing() { return view == View.CHAT || view == View.LINK; }

    public static void open(View next) {
        view = next;
        selected = 0;
        Net.note = "";
    }

    public static void scroll(int step) {
        if (!HITS.isEmpty()) selected = Math.floorMod(selected + step, HITS.size());
    }

    public static void click() {
        if (selected >= 0 && selected < HITS.size()) HITS.get(selected).action().run();
    }

    public static void submit(String first, String second) {
        if (view == View.CHAT && !first.isBlank()) Net.send(peer, first.trim());
        if (view == View.LINK && !first.isBlank() && !second.isBlank()) Net.link(first, second);
    }

    private static void sendLocation(String to) {
        Minecraft mc = Minecraft.getInstance();
        var p = mc.player.blockPosition();
        var dim = mc.level.dimension();
        String world = dim == Level.NETHER ? "Nether" : dim == Level.END ? "End" : "Oberwelt";
        peer = to;
        Net.send(to, "Ich bin bei " + p.getX() + " " + p.getY() + " " + p.getZ() + " (" + world + ")");
        open(View.CHAT);
    }

    private static void openCall(String url) {
        if (url.startsWith("https://discord.com/channels/")) {
            Minecraft mc = Minecraft.getInstance();
            ConfirmLinkScreen.confirmLinkNow(mc.screen, url);
        }
    }

    private static List<Row> rows() {
        List<Row> rows = new ArrayList<>();
        switch (view) {
            case CONTACTS, CHATS, PLACE -> {
                for (Net.Contact c : Net.contacts) {
                    if (view == View.CHATS && Net.history(c.id()).isEmpty()) continue;
                    String label = (Net.unread(c.id()) ? "* " : "") + c.name();
                    rows.add(new Row(label, GRAY, () -> {
                        if (view == View.PLACE) sendLocation(c.id());
                        else { peer = c.id(); open(View.CHAT); }
                    }));
                }
            }
            case CHAT -> {
                rows.add(new Row("Schreiben", GREEN, () -> {
                    if (Handy.mode == Handy.Mode.SMALL) Handy.openBig(Minecraft.getInstance());
                }));
                rows.add(new Row("Ort senden", GRAY, () -> sendLocation(peer)));
                rows.add(new Row("Anrufen", BLUE, () -> Net.startCall(peer)));
            }
            case GALLERY -> {
                for (Path p : Photos.list()) {
                    String n = p.getFileName().toString();
                    String label = n.length() > 16 ? n.substring(5, 10) + " " + n.substring(11, 16).replace('-', ':') : n;
                    rows.add(new Row(label, GRAY, () -> { photo = p; open(View.PHOTO); }));
                }
            }
            case PHOTO -> rows.add(new Row("Loeschen", RED, () -> {
                Photos.delete(photo);
                open(View.GALLERY);
            }));
            case LINK -> {
                if (Net.linked()) rows.add(new Row("Trennen", RED, Net::unlink));
                else rows.add(new Row("Eingeben", GREEN, () -> {
                    if (Handy.mode == Handy.Mode.SMALL) Handy.openBig(Minecraft.getInstance());
                }));
            }
            default -> {}
        }
        if (view != View.HOME) {
            View back = view == View.CHAT ? View.CHATS : view == View.PHOTO ? View.GALLERY : View.HOME;
            rows.add(new Row("< Zurueck", 0xFF1E293B, () -> open(back)));
        }
        return rows;
    }

    private static String fit(String s, int max) {
        var font = Minecraft.getInstance().font;
        return font.width(s) <= max ? s : font.plainSubstrByWidth(s, max - 6) + "..";
    }

    private static void center(Canvas c, String s, int y, int color) {
        s = fit(s, W - 8);
        c.text(s, (W - Minecraft.getInstance().font.width(s)) / 2, y, color);
    }

    private static void button(Canvas c, Row row, int x, int y, int w) {
        if (HITS.size() == selected) c.rect(x - 1, y - 1, w + 2, 15, 0xFFFFFFFF);
        c.rect(x, y, w, 13, row.color());
        c.text(fit(row.label(), w - 6), x + 3, y + 3, 0xFFFFFFFF);
        HITS.add(new Hit(x, y, w, 13, row.action()));
    }

    public static void draw(Canvas c) {
        HITS.clear();
        c.rect(0, 0, W, H, 0xFF0F172A);
        c.rect(0, 0, W, 14, 0xFF312E81);
        c.rect(34, 2, 32, 8, 0xFF000000);
        c.text(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")), 3, 3, 0xFFFFFFFF);
        c.rect(84, 4, 12, 6, Net.linked() ? 0xFF4ADE80 : 0xFF71717A);

        Net.Call call = Net.call;
        if (call != null) {
            center(c, call.incoming() ? "Anruf von" : call.accepted() ? "Im Gespraech" : "Rufe an...", 40, 0xFFA5B4FC);
            center(c, call.name(), 54, 0xFFFFFFFF);
            if (call.incoming()) {
                button(c, new Row("Annehmen", GREEN, () -> { Net.answer(true); openCall(call.url()); }), 14, 100, 72);
                button(c, new Row("Ablehnen", RED, () -> Net.answer(false)), 14, 120, 72);
            } else {
                button(c, new Row("Beitreten", BLUE, () -> openCall(call.url())), 14, 100, 72);
                button(c, new Row("Auflegen", RED, () -> Net.answer(false)), 14, 120, 72);
                if (call.accepted()) button(c, new Row("Ausblenden", GRAY, () -> Net.call = null), 14, 140, 72);
            }
        } else if (view == View.HOME) {
            for (int i = 0; i < APPS.length; i++) {
                int x = 10 + (i % 2) * 46, y = 20 + (i / 2) * 50, app = i;
                if (HITS.size() == selected) c.rect(x - 2, y - 2, 38, 38, 0xFFFFFFFF);
                c.rect(x, y, 34, 34, APP_COLORS[i]);
                symbol(c, i, x, y);
                c.text(APPS[i], x + 17 - Minecraft.getInstance().font.width(APPS[i]) / 2, y + 38, 0xFFFFFFFF);
                if (i == 1 && Net.anyUnread()) c.rect(x + 28, y - 2, 8, 8, 0xFFEF4444);
                HITS.add(new Hit(x, y, 34, 46, () -> openApp(app)));
            }
        } else {
            body(c);
        }
        if (selected >= HITS.size()) selected = Math.max(0, HITS.size() - 1);
    }

    private static void openApp(int app) {
        if (app == 2) Handy.startCamera(Minecraft.getInstance());
        else if (!Net.linked() && app != 3) open(View.LINK);
        else open(new View[]{View.CONTACTS, View.CHATS, View.HOME, View.GALLERY, View.PLACE, View.LINK}[app]);
    }

    private static void body(Canvas c) {
        String title = switch (view) {
            case CONTACTS -> "Kontakte";
            case CHATS -> "Chats";
            case PLACE -> "Ort senden an";
            case GALLERY -> "Galerie";
            case PHOTO -> "Foto";
            case LINK -> "Discord";
            default -> Net.name(peer);
        };
        c.text(fit(title, W - 8), 4, 18, 0xFFFFFFFF);
        List<Row> rows = rows();
        int visible = view == View.CHAT ? 4 : 7;
        int top = view == View.CHAT ? 104 : view == View.PHOTO || view == View.LINK ? 120 : 30;

        if (view == View.CHAT) {
            Net.markRead(peer);
            messages(c);
        } else if (view == View.PHOTO) {
            var id = Photos.texture(photo);
            if (id != null) {
                int h = Math.min(80, 92 * Photos.height / Photos.width);
                c.image(id, 4, 34, 92, h);
            }
        } else if (view == View.LINK) {
            String[] lines = Net.linked()
                    ? new String[]{"Verbunden als", Net.ownName()}
                    : new String[]{"1. In Discord", "/link eingeben", "2. Adresse und", "Code eintragen"};
            for (int i = 0; i < lines.length; i++) center(c, lines[i], 40 + i * 12, 0xFFA5B4FC);
        }

        int first = Math.max(0, Math.min(selected - visible / 2, rows.size() - visible));
        // Treffer ausserhalb des Ausschnitts zaehlen mit, damit die Auswahl stimmt
        for (int i = 0; i < first; i++) HITS.add(new Hit(0, 0, 0, 0, rows.get(i).action()));
        for (int i = first; i < Math.min(rows.size(), first + visible); i++) {
            button(c, rows.get(i), 4, top + (i - first) * 16, W - 8);
        }
        for (int i = first + visible; i < rows.size(); i++) HITS.add(new Hit(0, 0, 0, 0, rows.get(i).action()));
        if (!Net.note.isEmpty()) c.text(fit(Net.note, W - 6), 3, H - 9, 0xFFFDE047);
    }

    /** Sprechblasen von unten nach oben, eigene rechts. */
    private static void messages(Canvas c) {
        var font = Minecraft.getInstance().font;
        List<Net.Msg> history = Net.history(peer);
        int y = 101;
        for (int i = history.size() - 1; i >= 0; i--) {
            Net.Msg m = history.get(i);
            List<String> lines = new ArrayList<>();
            String rest = m.text().replace('\n', ' ');
            while (!rest.isEmpty() && lines.size() < 4) {
                String part = font.plainSubstrByWidth(rest, 74);
                if (part.isEmpty()) break;
                int space = part.lastIndexOf(' ');
                if (part.length() < rest.length() && space > 0) part = part.substring(0, space);
                lines.add(part);
                rest = rest.substring(part.length()).stripLeading();
            }
            int h = lines.size() * 9 + 3;
            y -= h + 2;
            if (y < 28) return;
            int w = lines.stream().mapToInt(font::width).max().orElse(0) + 6;
            int x = m.mine() ? W - 4 - w : 4;
            c.rect(x, y, w, h, m.mine() ? GREEN : GRAY);
            for (int l = 0; l < lines.size(); l++) c.text(lines.get(l), x + 3, y + 2 + l * 9, 0xFFFFFFFF);
        }
    }

    private static void symbol(Canvas c, int app, int x, int y) {
        int w = 0xFFFFFFFF, b = APP_COLORS[app];
        switch (app) {
            case 0 -> { c.rect(x + 12, y + 7, 10, 10, w); c.rect(x + 8, y + 19, 18, 9, w); }
            case 1 -> { c.rect(x + 6, y + 8, 22, 15, w); c.rect(x + 10, y + 23, 4, 4, w); }
            case 2 -> { c.rect(x + 6, y + 10, 22, 17, w); c.rect(x + 11, y + 7, 8, 3, w); c.rect(x + 12, y + 13, 10, 10, b); }
            case 3 -> { c.rect(x + 6, y + 7, 22, 20, w); c.rect(x + 9, y + 18, 16, 6, b); c.rect(x + 20, y + 10, 4, 4, b); }
            case 4 -> { c.rect(x + 10, y + 6, 14, 14, w); c.rect(x + 14, y + 20, 6, 8, w); c.rect(x + 14, y + 10, 6, 6, b); }
            default -> { c.rect(x + 8, y + 10, 18, 12, w); c.rect(x + 11, y + 14, 4, 4, b); c.rect(x + 19, y + 14, 4, 4, b); }
        }
    }
}
