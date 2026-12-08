package com.example.addon.modules;

import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

public class AutoGG extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<String> replyMessage = sgGeneral.add(new StringSetting.Builder()
        .name("message")
        .description("Nội dung tự động chat khi có GG Wave.")
        .defaultValue("gg")
        .build()
    );

    private final Setting<Boolean> triggerOnPlayerGg = sgGeneral.add(new BoolSetting.Builder()
        .name("trigger-on-player-gg")
        .description("Tự chat GG khi thấy người chơi khác nhắn || GG ||.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> minPlayersGg = sgGeneral.add(new IntSetting.Builder()
        .name("min-players-gg")
        .description("Số người khác nhau nhắn || GG || trong 4 giây để kích hoạt (để 2 để tránh bị 1 người troll).")
        .defaultValue(2)
        .min(1)
        .sliderMax(5)
        .visible(triggerOnPlayerGg::get)
        .build()
    );

    private final Setting<Integer> minDelayMs = sgGeneral.add(new IntSetting.Builder()
        .name("min-delay-ms")
        .description("Độ trễ tối thiểu trước khi gửi GG (ms).")
        .defaultValue(600)
        .min(0)
        .sliderMax(3000)
        .build()
    );

    private final Setting<Integer> maxDelayMs = sgGeneral.add(new IntSetting.Builder()
        .name("max-delay-ms")
        .description("Độ trễ tối đa trước khi gửi GG (ms).")
        .defaultValue(1800)
        .min(0)
        .sliderMax(5000)
        .build()
    );

    private final Setting<Integer> cooldownSec = sgGeneral.add(new IntSetting.Builder()
        .name("cooldown-sec")
        .description("Thời gian chờ tối thiểu giữa 2 lần gửi GG.")
        .defaultValue(10)
        .min(1)
        .sliderMax(60)
        .build()
    );

    private final Set<String> recentGgSenders = new HashSet<>();
    private long firstPlayerGgAt = 0;
    private long sawPurchaseAt = 0;
    private long sendAtTime = -1;
    private long lastSentTime = 0;

    public AutoGG() {
        super(Categories.Misc, "auto-gg", "Tự động chat GG khi có GG WAVE hoặc thấy || GG || (chống troll).");
    }

    @Override
    public void onDeactivate() {
        sawPurchaseAt = 0;
        sendAtTime = -1;
        recentGgSenders.clear();
        firstPlayerGgAt = 0;
    }

    @EventHandler
    private void onMessageReceive(ReceiveMessageEvent event) {
        if (mc.player == null) return;

        String raw = event.getMessage().getString().replaceAll("§.", "");
        for (String line : raw.split("\n")) {
            handleLine(line.trim());
        }
    }

    private void handleLine(String clean) {
        if (clean.isEmpty()) return;
        if (clean.startsWith("↳ [Dịch]") || clean.startsWith("[ChatGames]")) return;

        long now = System.currentTimeMillis();
        String lower = clean.toLowerCase(Locale.ROOT);

        // 1. Bắt chuỗi || GG || từ người chơi khác
        if (triggerOnPlayerGg.get() && clean.contains(": ")) {
            int colonIdx = clean.indexOf(": ");
            String senderPart = clean.substring(0, colonIdx).trim();
            String body = clean.substring(colonIdx + 2).trim();

            String myName = mc.player.getName().getString().toLowerCase(Locale.ROOT);
            if (!senderPart.toLowerCase(Locale.ROOT).contains(myName)
                && (body.contains("|| GG ||") || body.contains("|| gg ||"))) {

                if (now - firstPlayerGgAt > 4000) {
                    recentGgSenders.clear();
                    firstPlayerGgAt = now;
                }
                recentGgSenders.add(senderPart);

                if (recentGgSenders.size() >= minPlayersGg.get()) {
                    recentGgSenders.clear();
                    scheduleGg(now);
                }
            }
            return;
        }

        // 2. Bắt thông báo hệ thống của server (chặn tin nhắn có '[' của người chơi)
        if (clean.startsWith("[")) return;

        if (lower.contains("all players can say 'gg'") || lower.contains("all players can say \"gg\"")) {
            sawPurchaseAt = now;
            return;
        }

        if (lower.contains("gg wave started")) {
            if (now - sawPurchaseAt <= 4000) {
                sawPurchaseAt = 0;
                scheduleGg(now);
            }
        }
    }

    private void scheduleGg(long now) {
        if (now - lastSentTime < cooldownSec.get() * 1000L) return;
        if (sendAtTime > 0) return;

        int min = minDelayMs.get();
        int max = Math.max(min, maxDelayMs.get());
        int delay = (max == min) ? min : ThreadLocalRandom.current().nextInt(min, max + 1);

        if (delay <= 0) {
            lastSentTime = now;
            mc.execute(() -> ChatUtils.sendPlayerMsg(replyMessage.get()));
        } else {
            sendAtTime = now + delay;
        }
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (sendAtTime > 0 && System.currentTimeMillis() >= sendAtTime) {
            sendAtTime = -1;
            lastSentTime = System.currentTimeMillis();
            ChatUtils.sendPlayerMsg(replyMessage.get());
        }
    }
}
