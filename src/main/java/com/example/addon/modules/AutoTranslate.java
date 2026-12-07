package com.example.addon.modules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.game.SendMessageEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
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
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AutoTranslate extends Module {
    private final SettingGroup sgIncoming = settings.createGroup("Incoming (Anh -> Viet)");
    private final SettingGroup sgOutgoing = settings.createGroup("Outgoing (Viet -> Anh)");

    private final Setting<Boolean> translateIncoming = sgIncoming.add(new BoolSetting.Builder()
        .name("translate-incoming")
        .description("Tự động dịch tin nhắn của người khác sang tiếng Việt ngay bên dưới.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> onlyMentionsAndPm = sgIncoming.add(new BoolSetting.Builder()
        .name("only-mentions-and-pm")
        .description("Chỉ dịch tin nhắn riêng ([from ...]) hoặc tin nhắn có nhắc tên bạn.")
        .defaultValue(false)
        .visible(translateIncoming::get)
        .build()
    );

    private final Setting<Boolean> expandSlang = sgIncoming.add(new BoolSetting.Builder()
        .name("expand-game-slang")
        .description("Tự đổi từ viết tắt game (u, pls, idk, btw...) trước khi dịch.")
        .defaultValue(true)
        .visible(translateIncoming::get)
        .build()
    );

    private final Setting<Boolean> translateOutgoing = sgOutgoing.add(new BoolSetting.Builder()
        .name("translate-outgoing")
        .description("Tự động dịch tin nhắn tiếng Việt của bạn sang tiếng Anh trước khi gửi.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> onlyWhenVietnamese = sgOutgoing.add(new BoolSetting.Builder()
        .name("only-when-vietnamese")
        .description("Chỉ dịch nếu câu bạn gõ có dấu tiếng Việt (gõ tiếng Anh sẽ gửi thẳng).")
        .defaultValue(true)
        .visible(translateOutgoing::get)
        .build()
    );

    private static final String PREFIX = "↳ [Dịch] ";
    private static final Pattern VIETNAMESE_CHARS = Pattern.compile(
        "[àáạảãâầấậẩẫăằắặẳẵèéẹẻẽêềếệểễìíịỉĩòóọỏõôồốộổỗơờớợởỡùúụủũưừứựửữỳýỵỷỹđ" +
        "ÀÁẠẢÃÂẦẤẬẨẪĂẰẮẶẲẴÈÉẸẺẼÊỀẾỆỂỄÌÍỊỈĨÒÓỌỎÕÔỒỐỘỔỖƠỜỚỢỞỠÙÚỤỦŨƯỪỨỰỬỮỲÝYỶỸĐ]"
    );
    private static final Pattern SLANG_WORDS = Pattern.compile(
        "\\b(u|ur|pls|plz|idk|btw|lwk|ty|thx|np|gl|brb|rn|tkt|imo)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Map<String, String> SLANG_MAP = Map.ofEntries(
        Map.entry("u", "you"),
        Map.entry("ur", "your"),
        Map.entry("pls", "please"),
        Map.entry("plz", "please"),
        Map.entry("idk", "I don't know"),
        Map.entry("btw", "by the way"),
        Map.entry("lwk", "lowkey"),
        Map.entry("ty", "thank you"),
        Map.entry("thx", "thanks"),
        Map.entry("np", "no problem"),
        Map.entry("gl", "good luck"),
        Map.entry("brb", "be right back"),
        Map.entry("rn", "right now"),
        Map.entry("tkt", "ticket"),
        Map.entry("imo", "in my opinion")
    );

    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .build();

    private boolean bypassSendEvent = false;

    public AutoTranslate() {
        super(Categories.Misc, "auto-translate", "Tự động dịch chat Anh <-> Việt ngay trong game.");
    }

    @EventHandler
    private void onMessageReceive(ReceiveMessageEvent event) {
        if (!translateIncoming.get() || mc.player == null) return;

        String raw = event.getMessage().getString();
        String clean = raw.replaceAll("§.", "").trim();
        if (clean.isEmpty() || clean.startsWith(PREFIX)) return;

        String myName = mc.player.getName().getString();
        boolean isPm = clean.toLowerCase().startsWith("[from ");
        boolean isMention = clean.toLowerCase().contains(myName.toLowerCase());

        if (onlyMentionsAndPm.get() && !isPm && !isMention) return;

        // Bỏ qua nếu là tin nhắn của chính mình hoặc đã có dấu tiếng Việt
        if (VIETNAMESE_CHARS.matcher(clean).find()) return;

        String textToTranslate = extractChatBody(clean);
        if (textToTranslate.length() < 2) return;

        if (expandSlang.get()) {
            textToTranslate = expandGameSlang(textToTranslate);
        }

        final String sourceText = textToTranslate;
        translateAsync(sourceText, "en", "vi").thenAccept(translated -> {
            if (translated == null || translated.isBlank()) return;
            if (translated.equalsIgnoreCase(sourceText)) return;

            mc.execute(() -> {
                if (mc.inGameHud != null) {
                    mc.inGameHud.getChatHud().addMessage(
                        Text.literal(PREFIX + translated).formatted(Formatting.GRAY)
                    );
                }
            });
        });
    }

    @EventHandler
    private void onMessageSend(SendMessageEvent event) {
        if (bypassSendEvent || !translateOutgoing.get() || mc.player == null) return;

        String msg = event.message;
        if (msg == null || msg.isBlank()) return;

        // Bỏ qua các lệnh (trừ khi muốn giữ nguyên lệnh)
        if (msg.startsWith("/")) return;

        if (onlyWhenVietnamese.get() && !VIETNAMESE_CHARS.matcher(msg).find()) return;

        event.cancel();
        translateAsync(msg, "vi", "en").thenAccept(translated -> {
            String finalMsg = (translated != null && !translated.isBlank()) ? translated : msg;
            mc.execute(() -> {
                if (mc.player == null) return;
                bypassSendEvent = true;
                try {
                    ChatUtils.sendPlayerMsg(finalMsg);
                } finally {
                    bypassSendEvent = false;
                }
            });
        });
    }

    private String extractChatBody(String clean) {
        int colonIdx = clean.indexOf(": ");
        if (colonIdx > 0 && colonIdx < clean.length() - 2) {
            String body = clean.substring(colonIdx + 2).trim();
            if (clean.startsWith("[") && body.endsWith("]")) {
                body = body.substring(0, body.length() - 1).trim();
            }
            return body;
        }
        return clean;
    }

    private String expandGameSlang(String input) {
        Matcher m = SLANG_WORDS.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String replacement = SLANG_MAP.getOrDefault(m.group(1).toLowerCase(), m.group(1));
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private CompletableFuture<String> translateAsync(String text, String from, String to) {
        String encoded = URLEncoder.encode(text, StandardCharsets.UTF_8);
        String url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl="
            + from + "&tl=" + to + "&dt=t&q=" + encoded;

        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(Duration.ofSeconds(5))
            .header("User-Agent", "Mozilla/5.0")
            .GET()
            .build();

        return http.sendAsync(req, HttpResponse.BodyHandlers.ofString())
            .thenApply(res -> {
                if (res.statusCode() != 200) return null;
                return parseGoogleTranslateJson(res.body());
            })
            .exceptionally(err -> null);
    }

    private String parseGoogleTranslateJson(String json) {
        try {
            JsonArray root = JsonParser.parseString(json).getAsJsonArray();
            JsonArray sentences = root.get(0).getAsJsonArray();
            StringBuilder out = new StringBuilder();
            for (JsonElement el : sentences) {
                JsonArray part = el.getAsJsonArray();
                if (!part.get(0).isJsonNull()) {
                    out.append(part.get(0).getAsString());
                }
            }
            return out.toString().trim();
        } catch (Exception e) {
            return null;
        }
    }
}
   
