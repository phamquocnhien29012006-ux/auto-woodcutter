package com.example.addon.modules;

import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.registry.Registries;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.text.TextColor;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AutoChatGames extends Module {
    private enum Mode {
        NONE,
        WAIT_PROMPT,
        MATH,
        TYPE,
        UNSCRAMBLE,
        FLAG
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Integer> delayMs = sgGeneral.add(new IntSetting.Builder()
        .name("delay-ms")
        .description("Độ trễ trước khi gửi đáp án (0 = trả lời ngay lập tức).")
        .defaultValue(0)
        .min(0)
        .sliderMax(3000)
        .build()
    );

    private final Setting<Boolean> autoLearn = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-learn")
        .description("Tự động học từ và cờ mới từ dòng ANSWER của server.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> debugLog = sgGeneral.add(new BoolSetting.Builder()
        .name("debug-log")
        .description("Hiện thông báo nhỏ trong chat để theo dõi trạng thái giải và học từ mới.")
        .defaultValue(true)
        .build()
    );

    private static final Pattern MATH_PATTERN = Pattern.compile("(-?\\d+)\\s*([+\\-*/xX×÷])\\s*(-?\\d+)");

    private final Map<String, String> unscrambleDict = new HashMap<>();
    private final Map<String, String[]> learnedFlags = new HashMap<>();
    private final List<String> flagRows = new ArrayList<>();

    private Mode mode = Mode.NONE;
    private boolean lastWasUnknownUnscramble = false;
    private List<String> lastUnknownFlagRows = null;

    private String pendingAnswer = null;
    private long sendAtTime = 0;

    public AutoChatGames() {
        super(Categories.Misc, "auto-chatgames", "Tự động giải và tự học CHATGAMES (Toán, Gõ nhanh, Đảo chữ, Đoán cờ).");
    }

    @Override
    public void onActivate() {
        if (unscrambleDict.isEmpty()) {
            buildDictionary();
            loadLearnedData();
        }
    }

    @Override
    public void onDeactivate() {
        resetState();
        lastWasUnknownUnscramble = false;
        lastUnknownFlagRows = null;
        pendingAnswer = null;
    }

    private void resetState() {
        mode = Mode.NONE;
        flagRows.clear();
    }

    @EventHandler
    private void onMessageReceive(ReceiveMessageEvent event) {
        if (mc.player == null) return;

        Text msg = event.getMessage();
        List<StringBuilder> textLines = new ArrayList<>();
        List<StringBuilder> colorLines = new ArrayList<>();
        textLines.add(new StringBuilder());
        colorLines.add(new StringBuilder());

        msg.visit((style, str) -> {
            boolean obf = style.isObfuscated();
            TextColor tc = style.getColor();
            int rgb = tc != null ? tc.getRgb() : 0xFFFFFF;

            for (int i = 0; i < str.length(); i++) {
                char c = str.charAt(i);
                if (c == '\n') {
                    textLines.add(new StringBuilder());
                    colorLines.add(new StringBuilder());
                } else if (!obf) {
                    textLines.get(textLines.size() - 1).append(c);
                    if (!Character.isWhitespace(c) && c != '»' && c != '≫') {
                        colorLines.get(colorLines.size() - 1).append(nearestColorCode(rgb));
                    }
                }
            }
            return Optional.empty();
        }, Style.EMPTY);

        for (int i = 0; i < textLines.size(); i++) {
            String clean = textLines.get(i).toString().replaceAll("§.", "").trim();
            String rowColors = colorLines.get(i).toString();
            if (!clean.isEmpty() || !rowColors.isEmpty()) {
                handleLine(clean, rowColors);
            }
        }
    }

    private String normalizeSmallCaps(String s) {
        return s
            .replace('ᴄ', 'c').replace('ʜ', 'h').replace('ᴀ', 'a')
            .replace('ᴛ', 't').replace('ɢ', 'g').replace('ᴍ', 'm')
            .replace('ᴇ', 'e').replace('ѕ', 's').replace('s', 's')
            .replace('ᴏ', 'o').replace('ᴠ', 'v').replace('ʀ', 'r')
            .replace('ɴ', 'n').replace('ᴡ', 'w').replace('ᴅ', 'd');
    }

    private void handleLine(String cleanNoObf, String rowColors) {
        if (cleanNoObf.startsWith("↳ [Dịch]") || cleanNoObf.startsWith("[ChatGames]")) return;

        String normLower = normalizeSmallCaps(cleanNoObf).toLowerCase(Locale.ROOT);

        if (autoLearn.get() && normLower.startsWith("answer:")) {
            String learned = cleanNoObf.replaceFirst("^.*?:\\s*", "").trim();
            if (!learned.isEmpty()) {
                if (lastWasUnknownUnscramble) {
                    learnWord(learned, true);
                    lastWasUnknownUnscramble = false;
                } else if (lastUnknownFlagRows != null && lastUnknownFlagRows.size() >= 5) {
                    learnFlag(learned, lastUnknownFlagRows, true);
                    lastUnknownFlagRows = null;
                }
            }
            return;
        }

        if (normLower.contains("chatgames")) {
            resetState();
            if (!normLower.contains("game over")) {
                mode = Mode.WAIT_PROMPT;
                lastWasUnknownUnscramble = false;
                lastUnknownFlagRows = null;
                logDebug("Bắt đầu CHATGAMES...");
            }
            return;
        }

        if (mode == Mode.NONE) return;

        if (mode == Mode.WAIT_PROMPT) {
            if (normLower.contains("solve")) {
                mode = Mode.MATH;
            } else if (normLower.contains("type as fast")) {
                mode = Mode.TYPE;
            } else if (normLower.contains("unscramble")) {
                mode = Mode.UNSCRAMBLE;
            } else if (normLower.contains("flag belongs to") || normLower.contains("name the country")) {
                mode = Mode.FLAG;
                flagRows.clear();
            }
            return;
        }

        if (mode == Mode.FLAG) {
            if (rowColors.length() >= 8) {
                flagRows.add(rowColors);
                if (flagRows.size() >= 5) {
                    String country = matchFlag(flagRows);
                    if (country != null) {
                        logDebug("Cờ -> " + country);
                        queueAnswer(country);
                        resetState();
                    } else if (flagRows.size() == 6) {
                        logDebug("Cờ -> Chưa biết (đang chờ học)");
                        lastUnknownFlagRows = new ArrayList<>(flagRows);
                        resetState();
                    }
                }
            }
            return;
        }

        if (!cleanNoObf.contains("≫") && !cleanNoObf.contains("»") && !cleanNoObf.contains(">")) return;

        String content = cleanNoObf.replaceFirst("^.*?[≫»>]\\s*", "");
        content = content.replaceFirst("^[^a-zA-Z0-9\\-]+", "").trim();
        if (content.isEmpty()) return;

        switch (mode) {
            case MATH -> {
                String ans = solveMath(content);
                logDebug("Toán '" + content + "' -> " + ans);
                if (ans != null) queueAnswer(ans);
                resetState();
            }
            case TYPE -> {
                logDebug("Gõ nhanh -> " + content);
                queueAnswer(content);
                resetState();
            }
            case UNSCRAMBLE -> {
                if (unscrambleDict.isEmpty()) buildDictionary();
                String ans = unscrambleDict.get(sortLetters(content));
                if (ans != null) {
                    logDebug("Đảo chữ '" + content + "' -> " + ans);
                    queueAnswer(ans);
                } else {
                    logDebug("Đảo chữ '" + content + "' -> Chưa có (đang chờ học)");
                    lastWasUnknownUnscramble = true;
                }
                resetState();
            }
        }
    }

    private void learnWord(String word, boolean saveToFile) {
        String clean = word.toLowerCase(Locale.ROOT).trim();
        String key = sortLetters(clean);
        if (key.isEmpty()) return;
        unscrambleDict.put(key, clean);
        if (saveToFile) {
            appendLearnedLine("WORD:" + clean);
            logDebug("Đã học từ mới: " + clean);
        }
    }

    private void learnFlag(String country, List<String> rows, boolean saveToFile) {
        String[] arr = rows.toArray(new String[0]);
        learnedFlags.put(country, arr);
        if (saveToFile) {
            appendLearnedLine("FLAG:" + country + "|" + String.join(",", rows));
            logDebug("Đã học cờ mới: " + country);
        }
    }

    private Path getLearnedFilePath() {
        return mc.runDirectory.toPath().resolve("meteor-client").resolve("chatgames-learned.txt");
    }

    private void loadLearnedData() {
        Path path = getLearnedFilePath();
        if (!Files.exists(path)) return;
        try {
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                if (line.startsWith("WORD:")) {
                    learnWord(line.substring(5), false);
                } else if (line.startsWith("FLAG:")) {
                    String body = line.substring(5);
                    int sep = body.indexOf('|');
                    if (sep > 0) {
                        String country = body.substring(0, sep);
                        String[] rows = body.substring(sep + 1).split(",");
                        if (rows.length >= 5) {
                            learnedFlags.put(country, rows);
                        }
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    private void appendLearnedLine(String line) {
        Path path = getLearnedFilePath();
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, line + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
        }
    }

    private void logDebug(String msg) {
        if (!debugLog.get() || mc.inGameHud == null) return;
        mc.execute(() -> {
            if (mc.inGameHud != null) {
                mc.inGameHud.getChatHud().addMessage(
                    Text.literal("[ChatGames] " + msg).formatted(Formatting.DARK_GRAY)
                );
            }
        });
    }

    private String solveMath(String text) {
        Matcher m = MATH_PATTERN.matcher(text);
        if (!m.find()) return null;
        try {
            long a = Long.parseLong(m.group(1));
            String op = m.group(2);
            long b = Long.parseLong(m.group(3));
            long res = switch (op) {
                case "+" -> a + b;
                case "-" -> a - b;
                case "*", "x", "X", "×" -> a * b;
                case "/", "÷" -> b != 0 ? a / b : Long.MIN_VALUE;
                default -> Long.MIN_VALUE;
            };
            return res == Long.MIN_VALUE ? null : String.valueOf(res);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void buildDictionary() {
        for (Identifier id : Registries.BLOCK.getIds()) addDictWord(id.getPath());
        for (Identifier id : Registries.ITEM.getIds()) addDictWord(id.getPath());
        for (Identifier id : Registries.ENTITY_TYPE.getIds()) addDictWord(id.getPath());

        String[] extraWords = {
            "minerefine", "harvest", "picture", "turret", "rebirth", "prestige", "fortune",
            "efficiency", "blast", "bulwark", "nebula", "catalyst", "pharaoh", "pyramid",
            "sphinx", "ziggurat", "crystal", "booster", "tokens", "credits", "dungeon",
            "ruins", "woodland", "supernova", "celestial", "statue", "automine"
        };
        for (String w : extraWords) {
            unscrambleDict.putIfAbsent(sortLetters(w), w);
        }
    }

    private void addDictWord(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (!lower.contains("_")) {
            unscrambleDict.putIfAbsent(sortLetters(lower), lower);
        } else {
            String spaced = lower.replace("_", " ");
            unscrambleDict.putIfAbsent(sortLetters(spaced), spaced);
        }
    }

    private String sortLetters(String s) {
        char[] chars = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "").toCharArray();
        Arrays.sort(chars);
        return new String(chars);
    }

    private char nearestColorCode(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;

        char[] codes = {'R', 'W', 'B', 'Y', 'G', 'K', 'O'};
        int[][] palette = {
            {220, 30, 30},    // R: Red
            {245, 245, 245},  // W: White
            {30, 80, 220},    // B: Blue
            {245, 215, 40},   // Y: Yellow
            {30, 175, 50},    // G: Green
            {25, 25, 25},     // K: Black
            {245, 145, 20}    // O: Orange
        };

        char best = 'W';
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < palette.length; i++) {
            int dr = r - palette[i][0];
            int dg = g - palette[i][1];
            int db = b - palette[i][2];
            int dist = dr * dr + dg * dg + db * db;
            if (dist < bestDist) {
                bestDist = dist;
                best = codes[i];
            }
        }
        return best;
    }

    private String matchFlag(List<String> rows) {
        String bestCountry = null;
        double bestScore = 0.0;

        for (Map.Entry<String, String[]> entry : learnedFlags.entrySet()) {
            double score = scoreFlag(rows, entry.getValue());
            if (score > bestScore) {
                bestScore = score;
                bestCountry = entry.getKey();
            }
        }
        for (Map.Entry<String, String[]> entry : FLAGS.entrySet()) {
            double score = scoreFlag(rows, entry.getValue());
            if (score > bestScore) {
                bestScore = score;
                bestCountry = entry.getKey();
            }
        }
        return bestScore >= 0.78 ? bestCountry : null;
    }

    private double scoreFlag(List<String> rows, String[] pattern) {
        int rowCount = Math.min(rows.size(), pattern.length);
        int matches = 0;
        int total = 0;
        for (int r = 0; r < rowCount; r++) {
            String actualRow = rows.get(r);
            String targetRow = pattern[r];
            int len = Math.min(actualRow.length(), targetRow.length());
            for (int c = 0; c < len; c++) {
                total++;
                if (actualRow.charAt(c) == targetRow.charAt(c)) matches++;
            }
        }
        return total > 0 ? (double) matches / total : 0.0;
    }

    private static final Map<String, String[]> FLAGS = Map.ofEntries(
        Map.entry("Japan", new String[]{
            "WWWWWWWWWWWW", "WWWWWRRWWWWW", "WWWWRRRRWWWW", "WWWWRRRRWWWW", "WWWWWRRWWWWW", "WWWWWWWWWWWW"
        }),
        Map.entry("Vietnam", new String[]{
            "RRRRRRRRRRRR", "RRRRRYYRRRRR", "RRRYYYYYYRRR", "RRRRYYYYRRRR", "RRRYYRRYYRRR", "RRRRRRRRRRRR"
        }),
        Map.entry("China", new String[]{
            "RYYRRRRRRRRR", "RYYRRRRRRRRR", "RRRRRRRRRRRR", "RRRRRRRRRRRR", "RRRRRRRRRRRR", "RRRRRRRRRRRR"
        }),
        Map.entry("Germany", new String[]{
            "KKKKKKKKKKKK", "KKKKKKKKKKKK", "RRRRRRRRRRRR", "RRRRRRRRRRRR", "YYYYYYYYYYYY", "YYYYYYYYYYYY"
        }),
        Map.entry("France", new String[]{
            "BBBBWWWWWRRR", "BBBBWWWWWRRR", "BBBBWWWWWRRR", "BBBBWWWWWRRR", "BBBBWWWWWRRR", "BBBBWWWWWRRR"
        }),
        Map.entry("Italy", new String[]{
            "GGGGWWWWWRRR", "GGGGWWWWWRRR", "GGGGWWWWWRRR", "GGGGWWWWWRRR", "GGGGWWWWWRRR", "GGGGWWWWWRRR"
        }),
        Map.entry("Russia", new String[]{
            "WWWWWWWWWWWW", "WWWWWWWWWWWW", "BBBBBBBBBBBB", "BBBBBBBBBBBB", "RRRRRRRRRRRR", "RRRRRRRRRRRR"
        }),
        Map.entry("Netherlands", new String[]{
            "RRRRRRRRRRRR", "RRRRRRRRRRRR", "WWWWWWWWWWWW", "WWWWWWWWWWWW", "BBBBBBBBBBBB", "BBBBBBBBBBBB"
        }),
        Map.entry("Poland", new String[]{
            "WWWWWWWWWWWW", "WWWWWWWWWWWW", "WWWWWWWWWWWW", "RRRRRRRRRRRR", "RRRRRRRRRRRR", "RRRRRRRRRRRR"
        }),
        Map.entry("Indonesia", new String[]{
            "RRRRRRRRRRRR", "RRRRRRRRRRRR", "RRRRRRRRRRRR", "WWWWWWWWWWWW", "WWWWWWWWWWWW", "WWWWWWWWWWWW"
        }),
        Map.entry("Ukraine", new String[]{
            "BBBBBBBBBBBB", "BBBBBBBBBBBB", "BBBBBBBBBBBB", "YYYYYYYYYYYY", "YYYYYYYYYYYY", "YYYYYYYYYYYY"
        }),
        Map.entry("Austria", new String[]{
            "RRRRRRRRRRRR", "RRRRRRRRRRRR", "WWWWWWWWWWWW", "WWWWWWWWWWWW", "RRRRRRRRRRRR", "RRRRRRRRRRRR"
        }),
        Map.entry("Belgium", new String[]{
            "KKKKYYYYRRRR", "KKKKYYYYRRRR", "KKKKYYYYRRRR", "KKKKYYYYRRRR", "KKKKYYYYRRRR", "KKKKYYYYRRRR"
        }),
        Map.entry("Ireland", new String[]{
            "GGGGWWWWOOOO", "GGGGWWWWOOOO", "GGGGWWWWOOOO", "GGGGWWWWOOOO", "GGGGWWWWOOOO", "GGGGWWWWOOOO"
        }),
        Map.entry("Romania", new String[]{
            "BBBBYYYYRRRR", "BBBBYYYYRRRR", "BBBBYYYYRRRR", "BBBBYYYYRRRR", "BBBBYYYYRRRR", "BBBBYYYYRRRR"
        }),
        Map.entry("Hungary", new String[]{
            "RRRRRRRRRRRR", "RRRRRRRRRRRR", "WWWWWWWWWWWW", "WWWWWWWWWWWW", "GGGGGGGGGGGG", "GGGGGGGGGGGG"
        }),
        Map.entry("Bulgaria", new String[]{
            "WWWWWWWWWWWW", "WWWWWWWWWWWW", "GGGGGGGGGGGG", "GGGGGGGGGGGG", "RRRRRRRRRRRR", "RRRRRRRRRRRR"
        }),
        Map.entry("Colombia", new String[]{
            "YYYYYYYYYYYY", "YYYYYYYYYYYY", "YYYYYYYYYYYY", "BBBBBBBBBBBB", "BBBBBBBBBBBB", "RRRRRRRRRRRR"
        }),
        Map.entry("Spain", new String[]{
            "RRRRRRRRRRRR", "YYYYYYYYYYYY", "YYOYYYYYYYYY", "YYOYYYYYYYYY", "YYYYYYYYYYYY", "RRRRRRRRRRRR"
        }),
        Map.entry("Sweden", new String[]{
            "BBBYYBBBBBBB", "BBBYYBBBBBBB", "YYYYYYYYYYYY", "YYYYYYYYYYYY", "BBBYYBBBBBBB", "BBBYYBBBBBBB"
        }),
        Map.entry("Finland", new String[]{
            "WWWBBWWWWWWW", "WWWBBWWWWWWW", "BBBBBBBBBBBB", "BBBBBBBBBBBB", "WWWBBWWWWWWW", "WWWBBWWWWWWW"
        }),
        Map.entry("Denmark", new String[]{
            "RRRWWWRRRRRR", "RRRWWWRRRRRR", "WWWWWWWWWWWW", "WWWWWWWWWWWW", "RRRWWWRRRRRR", "RRRWWWRRRRRR"
        }),
        Map.entry("Switzerland", new String[]{
            "RRRRRRRRRRRR", "RRRRRWWWRRRR", "RRRWWWWWWWRR", "RRRWWWWWWWRR", "RRRRRWWWRRRR", "RRRRRRRRRRRR"
        }),
        Map.entry("Canada", new String[]{
            "RRRWWWRRRRRR", "RRRWWRWWRRRR", "RRRWRRRWRRRR", "RRRWRRRWRRRR", "RRRWWWRWRRRR", "RRRWWWRRRRRR"
        }),
        Map.entry("USA", new String[]{
            "BBBBBRRRRRRR", "BBBBWWWWWWWW", "BBBBRRRRRRRR", "WWWWWWWWWWWW", "RRRRRRRRRRRR", "WWWWWWWWWWWW"
        }),
        Map.entry("UK", new String[]{
            "BWRWWRRWWWRB", "BBWRRRRRRWBB", "RRRRRRRRRRRR", "RRRRRRRRRRRR", "BBWRRRRRRWBB", "BWRWWRRWWWRB"
        }),
        Map.entry("Brazil", new String[]{
            "GGGGGGGGGGGG", "GGGGYYYYGGGG", "GGYYBBBBYYGG", "GGYYBBBBYYGG", "GGGGYYYYGGGG", "GGGGGGGGGGGG"
        }),
        Map.entry("India", new String[]{
            "OOOOOOOOOOOO", "OOOOOOOOOOOO", "WWWWWBWWWWWW", "WWWWWBWWWWWW", "GGGGGGGGGGGG", "GGGGGGGGGGGG"
        }),
        Map.entry("Thailand", new String[]{
            "RRRRRRRRRRRR", "WWWWWWWWWWWW", "BBBBBBBBBBBB", "BBBBBBBBBBBB", "WWWWWWWWWWWW", "RRRRRRRRRRRR"
        }),
        Map.entry("South Korea", new String[]{
            "WKWWWWWWWWKW", "WWWWWRRWWWWW", "WWWWWRBWWWWW", "WWWWWBWWWWWW", "WKWWWWWWWWKW", "WWWWWWWWWWWW"
        }),
        Map.entry("Turkey", new String[]{
            "RRRRRRRRRRRR", "RRRWWWRRRRRR", "RRWRRRRRWRRR", "RRWRRRRRWRRR", "RRRWWWRRRRRR", "RRRRRRRRRRRR"
        }),
        Map.entry("Argentina", new String[]{
            "BBBBBBBBBBBB", "BBBBBBBBBBBB", "WWWWWYWWWWWW", "WWWWWYWWWWWW", "BBBBBBBBBBBB", "BBBBBBBBBBBB"
        }),
        Map.entry("Mexico", new String[]{
            "GGGGWWWWWRRR", "GGGGWWOWWRRR", "GGGGWWOWWRRR", "GGGGWWWWWRRR", "GGGGWWWWWRRR", "GGGGWWWWWRRR"
        }),
        Map.entry("Portugal", new String[]{
            "GGGGRRRRRRRR", "GGGYORRRRRRR", "GGGYORRRRRRR", "GGGGRRRRRRRR", "GGGGRRRRRRRR", "GGGGRRRRRRRR"
        }),
        Map.entry("Peru", new String[]{
            "RRRRWWWWRRRR", "RRRRWWWWRRRR", "RRRRWWWWRRRR", "RRRRWWWWRRRR", "RRRRWWWWRRRR", "RRRRWWWWRRRR"
        }),
        Map.entry("Saudi Arabia", new String[]{
            "GGGGGGGGGGGG", "GGWWWWWWWWGG", "GGGGGGGGGGGG", "GGGWWWWWWGGG", "GGGGGGGGGGGG", "GGGGGGGGGGGG"
        })
    );

    private void queueAnswer(String answer) {
        if (delayMs.get() <= 0) {
            mc.execute(() -> ChatUtils.sendPlayerMsg(answer));
        } else {
            pendingAnswer = answer;
            sendAtTime = System.currentTimeMillis() + delayMs.get();
        }
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (pendingAnswer != null && System.currentTimeMillis() >= sendAtTime) {
            String ans = pendingAnswer;
            pendingAnswer = null;
            ChatUtils.sendPlayerMsg(ans);
        }
    }
}
