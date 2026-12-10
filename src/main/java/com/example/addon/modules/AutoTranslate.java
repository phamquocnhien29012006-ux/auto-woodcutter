package com.example.addon.modules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.game.SendMessageEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AutoTranslate extends Module {
    private final SettingGroup sgIncoming = settings.createGroup("Incoming (Anh -> Viet)");
    private final SettingGroup sgOutgoing = settings.createGroup("Outgoing (Viet -> Anh)");

    private final Setting<Boolean> translateIncoming = sgIncoming.add(new BoolSetting.Builder()
        .name("translate-incoming")
        .description("Tự động dịch tin nhắn tiếng Anh từ người chơi khác sang tiếng Việt.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> onlyMentionsAndPm = sgIncoming.add(new BoolSetting.Builder()
        .name("only-mentions-and-pm")
        .description("Chỉ dịch khi có người nhắc tên bạn hoặc nhắn tin riêng.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> expandGameSlang = sgIncoming.add(new BoolSetting.Builder()
        .name("expand-game-slang")
        .description("Tự giải thích các từ viết tắt trong game (ah, wb, ty, idk...) trước khi dịch.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> translateOutgoing = sgOutgoing.add(new BoolSetting.Builder()
        .name("translate-outgoing")
        .description("Tự động dịch tin nhắn tiếng Việt của bạn sang tiếng Anh khi chat.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> onlyWhenVietnamese = sgOutgoing.add(new BoolSetting.Builder()
        .name("only-when-vietnamese")
        .description("Chỉ dịch khi phát hiện câu bạn gõ là tiếng Việt (hỗ trợ cả có dấu và không dấu).")
        .defaultValue(true)
        .build()
    );

    private static final Pattern VI_ACCENTED = Pattern.compile("[àáạảãâầấậẩẫăằắặẳẵèéẹẻẽêềếệểễìíịỉĩòóọỏõôồốộổỗơờớợởỡùúụủũưừứựửữỳýỵỷỹđ]", Pattern.CASE_INSENSITIVE);
    private static final Set<String> VI_NO_ACCENT_WORDS = new HashSet<>(Arrays.asList(
        "khong", "ko", "duoc", "dc", "khum", "chao", "xin", "cam", "on", "giup", "minh", "tui",
        "ban", "mua", "bao", "nhieu", "nhiu", "dau", "vay", "sao", "nha", "nhe", "nhi", "roi",
        "chua", "dang", "choi", "cung", "di", "ve", "lam", "gi", "nay", "kia", "do", "day",
        "thu", "xem", "co", "ai", "biet", "khongg", "huhu", "qua", "nguoi", "tien", "vang"
    ));

    private static final Pattern CHAT_FORMAT = Pattern.compile("^(?:\\[★?\\d+\\]\\s*)?(?:\\[[^\\]]+\\]\\s*)?(?:[A-Za-z0-9_+]+\\s+)?([^:]{1,24}?):\\s+(.+)$");

    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(4))
        .build();

    private ExecutorService executor;

    private final Map<String, String> cache = Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > 250;
        }
    });

    private volatile long googleMainBlockedUntil = 0;
    private volatile long googleAltBlockedUntil = 0;
    private volatile long myMemoryBlockedUntil = 0;

    public AutoTranslate() {
        super(Categories.Misc, "auto-translate", "Tự động dịch chat Anh <-> Việt ngay trong game.");
    }

    @Override
    public void onActivate() {
        googleMainBlockedUntil = 0;
        googleAltBlockedUntil = 0;
        myMemoryBlockedUntil = 0;
        if (executor == null || executor.isShutdown()) {
            executor = Executors.newFixedThreadPool(3, r -> {
                Thread t = new Thread(r, "AutoTranslate-Worker");
                t.setDaemon(true);
                return t;
            });
        }
    }

    @Override
    public void onDeactivate() {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    @EventHandler
    private void onReceiveMessage(ReceiveMessageEvent event) {
        if (!translateIncoming.get() || mc.player == null) return;

        String raw = event.getMessage().getString();
        if (raw == null || raw.isBlank()) return;

        // Bỏ qua tin nhắn của chính các module trong addon
        if (raw.contains("↳ [Dịch]") || raw.contains("[ChatGames]") || raw.contains("[AutoFarmAI]") || raw.contains("[AutoGG]")) {
            return;
        }

        if (onlyMentionsAndPm.get()) {
            String myName = mc.getSession().getUsername().toLowerCase(Locale.ROOT);
            String lower = raw.toLowerCase(Locale.ROOT);
            if (!lower.contains(myName) && !lower.contains("-> me]") && !lower.contains("whispers")) {
                return;
            }
        }

        String textToTranslate = extractPlayerMessage(raw);
        if (textToTranslate == null) return;

        // Nếu người gửi là mình (hoặc tin nhắn đã là tiếng Việt có dấu) thì bỏ qua
        if (VI_ACCENTED.matcher(textToTranslate).find()) return;

        String prepared = expandGameSlang.get() ? expandSlang(textToTranslate) : textToTranslate;
        String cacheKey = "en->vi:" + prepared;
        String cached = cache.get(cacheKey);
        if (cached != null) {
            printTranslated(cached);
            return;
        }

        ExecutorService exec = executor;
        if (exec == null || exec.isShutdown()) return;

        exec.submit(() -> {
            String result = translateWithFallback(prepared, "en", "vi");
            if (result != null && !result.isBlank() && !result.equalsIgnoreCase(prepared)) {
                cache.put(cacheKey, result);
                mc.execute(() -> {
                    if (isActive() && mc.player != null) {
                        printTranslated(result);
                    }
                });
            }
        });
    }

    @EventHandler
    private void onSendMessage(SendMessageEvent event) {
        if (!translateOutgoing.get() || mc.player == null) return;

        String msg = event.message;
        if (msg == null || msg.isBlank()) return;

        // Không dịch lệnh (/ah, /msg...) hoặc lệnh tiếng Việt (!...) hoặc lệnh Meteor (.)
        if (msg.startsWith("/") || msg.startsWith(".") || msg.startsWith("!")) return;

        if (onlyWhenVietnamese.get() && !looksLikeVietnamese(msg)) {
            return;
        }

        event.cancel();

        String cacheKey = "vi->en:" + msg;
        String cached = cache.get(cacheKey);
        if (cached != null) {
            sendRawChat(cached);
            return;
        }

        ExecutorService exec = executor;
        if (exec == null || exec.isShutdown()) {
            sendRawChat(msg);
            return;
        }

        exec.submit(() -> {
            String translated = translateWithFallback(msg, "vi", "en");
            String finalMsg = (translated != null && !translated.isBlank()) ? translated : msg;
            if (translated != null && !translated.isBlank() && !translated.equalsIgnoreCase(msg)) {
                cache.put(cacheKey, translated);
            }
            mc.execute(() -> {
                if (mc.player != null) {
                    sendRawChat(finalMsg);
                }
            });
        });
    }

    private void sendRawChat(String text) {
        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().sendChatMessage(text);
        }
    }

    private void printTranslated(String text) {
        if (mc.inGameHud != null) {
            mc.inGameHud.getChatHud().addMessage(
                Text.literal("  ↳ [Dịch] ").formatted(Formatting.GRAY)
                    .append(Text.literal(text).formatted(Formatting.AQUA))
            );
        }
    }

    private String extractPlayerMessage(String raw) {
        Matcher m = CHAT_FORMAT.matcher(raw.trim());
        if (!m.matches()) return null;

        String sender = m.group(1).trim();
        String body = m.group(2).trim();

        // Bỏ qua tin nhắn của chính mình
        if (mc.getSession() != null && sender.equalsIgnoreCase(mc.getSession().getUsername())) {
            return null;
        }
        // Bỏ qua nếu nội dung chỉ là lệnh (/ah, /warp...) hoặc quá ngắn / toàn số
        if (body.startsWith("/") || body.length() < 2) return null;
        if (body.matches("^[0-9\\s.,!?+\\-*/]+$")) return null;
        if (body.equalsIgnoreCase("gg") || body.equals("|| GG ||")) return null;

        return body;
    }

    private boolean looksLikeVietnamese(String msg) {
        if (VI_ACCENTED.matcher(msg).find()) return true;
        String[] tokens = msg.toLowerCase(Locale.ROOT).split("[^a-z]+");
        int matches = 0;
        for (String t : tokens) {
            if (VI_NO_ACCENT_WORDS.contains(t)) {
                matches++;
                if (matches >= 1 && tokens.length <= 3) return true;
                if (matches >= 2) return true;
            }
        }
        return false;
    }

    private String expandSlang(String s) {
        return s
            .replaceAll("(?i)\\bty\\b", "thank you")
            .replaceAll("(?i)\\btysm\\b", "thank you so much")
            .replaceAll("(?i)\\bwb\\b", "welcome back")
            .replaceAll("(?i)\\bidk\\b", "I don't know")
            .replaceAll("(?i)\\bbrb\\b", "be right back")
            .replaceAll("(?i)\\bafk\\b", "away from keyboard")
            .replaceAll("(?i)\\bnvm\\b", "never mind")
            .replaceAll("(?i)\\bimo\\b", "in my opinion")
            .replaceAll("(?i)\\bah\\b", "auction house")
            .replaceAll("(?i)\\bwtb\\b", "want to buy")
            .replaceAll("(?i)\\bwts\\b", "want to sell");
    }

    private String translateWithFallback(String text, String src, String target) {
        long now = System.currentTimeMillis();

        if (now > googleMainBlockedUntil) {
            String res = callGoogleMain(text, src, target);
            if (res != null) return res;
        }

        if (now > googleAltBlockedUntil) {
            String res = callGoogleAlt(text, src, target);
            if (res != null) return res;
        }

        if (now > myMemoryBlockedUntil) {
            String res = callMyMemory(text, src, target);
            if (res != null) return res;
        }

        return null;
    }

    private String callGoogleMain(String text, String src, String target) {
        try {
            String encoded = URLEncoder.encode(text, StandardCharsets.UTF_8);
            String url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=" + src + "&tl=" + target + "&dt=t&q=" + encoded;
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(4))
                .header("User-Agent", "Mozilla/5.0")
                .GET()
                .build();

            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 429 || resp.statusCode() == 403) {
                googleMainBlockedUntil = System.currentTimeMillis() + 60_000L;
                return null;
            }
            if (resp.statusCode() != 200) return null;

            JsonArray root = JsonParser.parseString(resp.body()).getAsJsonArray();
            JsonArray sentences = root.get(0).getAsJsonArray();
            StringBuilder sb = new StringBuilder();
            for (JsonElement el : sentences) {
                if (el.isJsonArray() && el.getAsJsonArray().size() > 0 && !el.getAsJsonArray().get(0).isJsonNull()) {
                    sb.append(el.getAsJsonArray().get(0).getAsString());
                }
            }
            String out = sb.toString().trim();
            return out.isEmpty() ? null : out;
        } catch (Exception e) {
            return null;
        }
    }

    private String callGoogleAlt(String text, String src, String target) {
        try {
            String encoded = URLEncoder.encode(text, StandardCharsets.UTF_8);
            String url = "https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=" + src + "&tl=" + target + "&q=" + encoded;
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(4))
                .header("User-Agent", "Mozilla/5.0")
                .GET()
                .build();

            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 429 || resp.statusCode() == 403) {
                googleAltBlockedUntil = System.currentTimeMillis() + 60_000L;
                return null;
            }
            if (resp.statusCode() != 200) return null;

            JsonElement parsed = JsonParser.parseString(resp.body());
            if (parsed.isJsonArray()) {
                JsonArray arr = parsed.getAsJsonArray();
                if (!arr.isEmpty()) {
                    JsonElement first = arr.get(0);
                    if (first.isJsonPrimitive()) return first.getAsString().trim();
                    if (first.isJsonArray() && !first.getAsJsonArray().isEmpty()) {
                        return first.getAsJsonArray().get(0).getAsString().trim();
                    }
                }
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private String callMyMemory(String text, String src, String target) {
        try {
            String encoded = URLEncoder.encode(text, StandardCharsets.UTF_8);
            String url = "https://api.mymemory.translated.net/get?q=" + encoded + "&langpair=" + src + "|" + target;
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(4))
                .GET()
                .build();

            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 429) {
                myMemoryBlockedUntil = System.currentTimeMillis() + 120_000L;
                return null;
            }
            if (resp.statusCode() != 200) return null;

            JsonObject obj = JsonParser.parseString(resp.body()).getAsJsonObject();
            if (!obj.has("responseData")) return null;
            String translated = obj.getAsJsonObject("responseData").get("translatedText").getAsString().trim();
            if (translated.isEmpty() || translated.toUpperCase(Locale.ROOT).contains("MYMEMORY WARNING")) {
                myMemoryBlockedUntil = System.currentTimeMillis() + 300_000L;
                return null;
            }
            return translated;
        } catch (Exception e) {
            return null;
        }
    }
}
