package de.taschenhandy;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Verbindung zum Bot, Kontakte, Chatverlauf und Anrufstatus. Zustand nur im Client-Thread aendern. */
public final class Net {
    public record Contact(String id, String name) {}
    public record Msg(String peer, String text, boolean mine, long time) {}
    public record Call(String id, String name, String url, boolean incoming, boolean accepted, long since) {}

    private static final long KEEP = 30L * 24 * 60 * 60 * 1000;
    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private static class Data {
        String url = "", token = "", name = "";
        long seq;
        List<Msg> messages = new ArrayList<>();
        Set<String> unread = new HashSet<>();
    }

    private static Data data = new Data();
    public static List<Contact> contacts = new ArrayList<>();
    public static Call call;
    public static String note = "";
    private static boolean syncing;
    private static int ticks;

    private Net() {}

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("taschenhandy.json");
    }

    public static void load() {
        try {
            if (Files.exists(file())) {
                Data d = GSON.fromJson(Files.readString(file(), StandardCharsets.UTF_8), Data.class);
                if (d != null) data = d;
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("Taschenhandy: Laden fehlgeschlagen: " + e);
        }
        purge();
    }

    private static void save() {
        try {
            Files.writeString(file(), GSON.toJson(data), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("Taschenhandy: Speichern fehlgeschlagen: " + e);
        }
    }

    /** Nachrichten auf dem Handy nach 30 Tagen loeschen. */
    private static void purge() {
        if (data.messages.removeIf(m -> m.time() < System.currentTimeMillis() - KEEP)) save();
    }

    public static boolean linked() { return !data.token.isEmpty(); }
    public static String ownName() { return data.name; }
    public static String url() { return data.url; }
    public static boolean unread(String id) { return data.unread.contains(id); }
    public static boolean anyUnread() { return !data.unread.isEmpty(); }

    public static void markRead(String id) {
        if (data.unread.remove(id)) save();
    }

    public static List<Msg> history(String peer) {
        return data.messages.stream().filter(m -> m.peer().equals(peer)).toList();
    }

    public static String name(String id) {
        return contacts.stream().filter(c -> c.id().equals(id)).map(Contact::name).findFirst().orElse("Unbekannt");
    }

    private static boolean safeUrl(String url) {
        return url.startsWith("https://") || url.startsWith("http://localhost") || url.startsWith("http://127.0.0.1");
    }

    private static void request(String base, String path, JsonObject body, Consumer<JsonObject> ok, Runnable done) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10));
            if (!data.token.isEmpty()) b.header("Authorization", "Bearer " + data.token);
            if (body != null) b.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
            HTTP.sendAsync(b.build(), HttpResponse.BodyHandlers.ofString()).whenComplete((res, err) ->
                    Minecraft.getInstance().execute(() -> {
                        done.run();
                        try {
                            if (err != null) {
                                note = "Bot nicht erreichbar";
                                return;
                            }
                            JsonObject json = JsonParser.parseString(res.body()).getAsJsonObject();
                            if (res.statusCode() == 200) ok.accept(json);
                            else note = json.has("error") ? json.get("error").getAsString() : "Fehler " + res.statusCode();
                        } catch (RuntimeException e) {
                            note = "Ungueltige Antwort vom Bot";
                        }
                    }));
        } catch (IllegalArgumentException e) {
            done.run();
            note = "Adresse ungueltig";
        }
    }

    private static void post(String path, JsonObject body, Consumer<JsonObject> ok) {
        request(data.url, path, body, ok, () -> {});
    }

    public static void link(String url, String code) {
        String base = url.trim().replaceAll("/+$", "");
        if (!safeUrl(base)) {
            note = "Adresse muss mit https:// beginnen";
            return;
        }
        data = new Data(); // altes Konto samt Verlauf verwerfen
        contacts = new ArrayList<>();
        JsonObject body = new JsonObject();
        body.addProperty("code", code.trim());
        request(base, "/link", body, json -> {
            data.url = base;
            data.token = json.get("token").getAsString();
            data.name = json.get("name").getAsString();
            note = "Verbunden";
            save();
        }, () -> {});
    }

    public static void unlink() {
        post("/unlink", new JsonObject(), j -> {});
        data = new Data();
        contacts = new ArrayList<>();
        call = null;
        save();
    }

    public static void send(String to, String text) {
        JsonObject body = new JsonObject();
        body.addProperty("to", to);
        body.addProperty("text", text);
        note = "Sende...";
        post("/send", body, j -> { note = ""; ticks = 0; });
    }

    public static void startCall(String to) {
        JsonObject body = new JsonObject();
        body.addProperty("to", to);
        post("/call", body, j -> call = new Call(j.get("call_id").getAsString(), name(to),
                j.get("url").getAsString(), false, false, System.currentTimeMillis()));
    }

    public static void answer(boolean accept) {
        Call c = call;
        if (c == null) return;
        JsonObject body = new JsonObject();
        body.addProperty("call_id", c.id());
        body.addProperty("accept", accept);
        post("/call/answer", body, j -> {});
        call = null;
    }

    public static void tick(Minecraft mc) {
        if (call != null) {
            if (!call.accepted() && System.currentTimeMillis() - call.since() > 60_000) call = null;
            else if (call.incoming() && ticks % 30 == 0) {
                mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BELL.value(), 1f));
            }
        }
        if (++ticks % 1200 == 0) purge();
        if (!linked() || syncing || ticks % 40 != 1) return;
        syncing = true;
        String token = data.token;
        request(data.url, "/sync?since=" + data.seq, null, json -> {
            if (!token.equals(data.token)) return;
            List<Contact> list = new ArrayList<>();
            for (JsonElement e : json.getAsJsonArray("contacts")) {
                JsonObject o = e.getAsJsonObject();
                list.add(new Contact(o.get("id").getAsString(), o.get("name").getAsString()));
            }
            contacts = list;
            boolean changed = false;
            for (JsonElement e : json.getAsJsonArray("events")) {
                event(mc, e.getAsJsonObject());
                changed = true;
            }
            if (changed) save();
        }, () -> syncing = false);
    }

    private static void event(Minecraft mc, JsonObject o) {
        data.seq = Math.max(data.seq, o.get("seq").getAsLong());
        long time = o.get("time").getAsLong();
        switch (o.get("type").getAsString()) {
            case "msg" -> {
                boolean mine = o.get("mine").getAsBoolean();
                String peer = o.get("peer").getAsString();
                data.messages.add(new Msg(peer, o.get("text").getAsString(), mine, time));
                if (!mine) {
                    data.unread.add(peer);
                    toast(mc, "Handy: neue Nachricht von " + name(peer));
                }
            }
            case "call" -> {
                if (System.currentTimeMillis() - time < 60_000) {
                    call = new Call(o.get("call_id").getAsString(), o.get("from").getAsString(),
                            o.get("url").getAsString(), true, false, System.currentTimeMillis());
                    Phone.selected = 0;
                }
            }
            case "call_accepted" -> {
                Call c = call;
                if (c != null && c.id().equals(o.get("call_id").getAsString())) {
                    call = new Call(c.id(), c.name(), c.url(), false, true, c.since());
                }
            }
            case "call_end" -> {
                if (call != null && call.id().equals(o.get("call_id").getAsString())) {
                    call = null;
                    toast(mc, "Anruf beendet: " + o.get("reason").getAsString());
                }
            }
            default -> {}
        }
    }

    private static void toast(Minecraft mc, String text) {
        if (mc.player != null) mc.player.displayClientMessage(Component.literal(text), true);
    }
}
