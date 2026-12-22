package com.example.addon.modules; // Đổi cho khớp package với AutoWoodcutter / AutoChatGames của bạn

import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.screen.ingame.GenericContainerScreen;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AutoReforge extends Module {
    private static final int ITEM_SLOT = 22;
    private static final int ANVIL_SLOT = 31;
    private static final Pattern POSITIVE_PERCENT = Pattern.compile("\\(\\+(\\d+(?:\\.\\d+)?)%\\)");

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Reforge> targetReforge = sgGeneral.add(new EnumSetting.Builder<Reforge>()
        .name("target-reforge")
        .description("Dòng reforge muốn dừng lại khi quay trúng (Any = chấp nhận mọi dòng).")
        .defaultValue(Reforge.Fortunate)
        .build()
    );

    private final Setting<Rarity> minRarity = sgGeneral.add(new EnumSetting.Builder<Rarity>()
        .name("min-rarity")
        .description("Bậc rarity tối thiểu để dừng.")
        .defaultValue(Rarity.LEGENDARY)
        .build()
    );

    private final Setting<Integer> clickDelay = sgGeneral.add(new IntSetting.Builder()
        .name("click-delay")
        .description("Số tick chờ giữa mỗi lần bấm cái đe.")
        .defaultValue(4)
        .min(1)
        .sliderMax(40)
        .build()
    );

    private final Setting<Integer> maxClicks = sgGeneral.add(new IntSetting.Builder()
        .name("max-clicks")
        .description("Giới hạn số lần bấm (0 = không giới hạn).")
        .defaultValue(0)
        .min(0)
        .sliderMax(5000)
        .build()
    );

    private final Setting<Boolean> stopOnLowCoins = sgGeneral.add(new BoolSetting.Builder()
        .name("stop-on-low-coins")
        .description("Tự dừng nếu chat báo không đủ tiền.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> notify = sgGeneral.add(new BoolSetting.Builder()
        .name("notify")
        .description("Báo trong chat khi quay trúng hoặc dừng.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> autoDisable = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-disable")
        .description("Tự tắt module khi quay trúng.")
        .defaultValue(true)
        .build()
    );

    private int timer = 0;
    private int clicks = 0;

    public AutoReforge() {
        super(Categories.Misc, "auto-reforge", "Tự bấm cái đe trong Weapon Reforge đến khi ra dòng và rarity mong muốn.");
    }

    @Override
    public void onActivate() {
        timer = 0;
        clicks = 0;
    }

    @EventHandler
    private void onReceiveMessage(ReceiveMessageEvent event) {
        if (!stopOnLowCoins.get()) return;
        String msg = event.getMessage().getString().toLowerCase(Locale.ROOT);
        if (msg.contains("not enough") || msg.contains("can't afford") || msg.contains("cannot afford") || msg.contains("insufficient")) {
            if (notify.get()) info("Đã dừng: Không đủ Coins (đã bấm %d lần).", clicks);
            toggle();
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.interactionManager == null) return;
        if (!(mc.currentScreen instanceof GenericContainerScreen screen)) return;

        String title = screen.getTitle().getString().toLowerCase(Locale.ROOT);
        if (!title.contains("weapon reforge")) return;

        GenericContainerScreenHandler handler = screen.getScreenHandler();
        if (handler.slots.size() <= ANVIL_SLOT) return;

        ItemStack weapon = handler.getSlot(ITEM_SLOT).getStack();
        ItemStack anvil = handler.getSlot(ANVIL_SLOT).getStack();
        if (weapon.isEmpty() || !anvil.isOf(Items.ANVIL)) return;

        // 1. Đọc tên reforge và rarity hiện tại của vật phẩm trong ô 22
        String itemName = stripFormatting(weapon.getName().getString());
        Reforge currentReforge = detectReforge(itemName);
        boolean isAccessory = currentReforge != null && currentReforge.accessoryScale;
        Rarity currentRarity = detectRarity(weapon, isAccessory);

        // 2. Kiểm tra đã đạt điều kiện chưa
        boolean reforgeMatch = targetReforge.get() == Reforge.Any || currentReforge == targetReforge.get();
        boolean rarityMatch = currentRarity != null && currentRarity.ordinal() >= minRarity.get().ordinal();

        if (reforgeMatch && rarityMatch) {
            if (notify.get()) {
                info("Trúng %s (%s) sau %d lần reforge!",
                    currentReforge != null ? currentReforge.name() : "Unknown",
                    currentRarity.name(),
                    clicks
                );
            }
            if (autoDisable.get()) toggle();
            return;
        }

        // 3. Kiểm tra giới hạn số lần bấm
        if (maxClicks.get() > 0 && clicks >= maxClicks.get()) {
            if (notify.get()) warning("Đã đạt giới hạn %d lần bấm, tự dừng.", maxClicks.get());
            toggle();
            return;
        }

        // 4. Đợi delay rồi bấm cái đe (ô 31)
        if (timer > 0) {
            timer--;
            return;
        }

        mc.interactionManager.clickSlot(handler.syncId, ANVIL_SLOT, 0, SlotActionType.PICKUP, mc.player);
        clicks++;
        timer = clickDelay.get();
    }

    private Reforge detectReforge(String itemName) {
        String lower = itemName.toLowerCase(Locale.ROOT).trim();
        for (Reforge r : Reforge.values()) {
            if (r == Reforge.Any) continue;
            if (lower.startsWith(r.name().toLowerCase(Locale.ROOT) + " ")) {
                return r;
            }
        }
        return null;
    }

    private Rarity detectRarity(ItemStack stack, boolean accessoryScale) {
        LoreComponent lore = stack.get(DataComponentTypes.LORE);
        if (lore == null) return null;

        double bestPercent = -1;
        for (Text line : lore.lines()) {
            String raw = stripFormatting(line.getString());
            Matcher m = POSITIVE_PERCENT.matcher(raw);
            if (m.find()) {
                try {
                    double val = Double.parseDouble(m.group(1));
                    if (val > bestPercent) bestPercent = val;
                } catch (NumberFormatException ignored) {}
            }
        }

        if (bestPercent < 0) return null;

        // So khớp theo bảng % thường hoặc % Accessory (1/4)
        for (Rarity r : Rarity.values()) {
            double expected = accessoryScale ? r.accessoryPercent : r.standardPercent;
            if (Math.abs(bestPercent - expected) < 0.001) {
                return r;
            }
        }
        return null;
    }

    private String stripFormatting(String s) {
        return s.replaceAll("§[0-9a-fk-orA-FK-OR]", "");
    }

    public enum Rarity {
        COMMON(1.0, 0.25),
        UNCOMMON(2.0, 0.5),
        RARE(3.0, 0.75),
        EPIC(4.0, 1.0),
        LEGENDARY(6.0, 1.5),
        MYTHICAL(8.0, 2.0),
        DIVINE(12.0, 3.0),
        SECRET(25.0, 6.25);

        public final double standardPercent;
        public final double accessoryPercent;

        Rarity(double standardPercent, double accessoryPercent) {
            this.standardPercent = standardPercent;
            this.accessoryPercent = accessoryPercent;
        }
    }

    public enum Reforge {
        Any(false),

        // Pickaxe
        Fortunate(false),
        Swift(false),

        // Sword / Dungeon Wand
        Brutal(false),
        Savage(false),
        Fierce(false),
        Charged(false),

        // All Wear, Offhand
        Reinforced(false),
        Wise(false),
        Blessed(false),
        Forceful(false),
        Exposed(false),
        Nimble(false),
        Mechanized(false),
        Vicious(false),

        // Accessory (1/4 % scale)
        Godly(true),
        Superior(true),
        Itchy(true),
        Vivid(true),
        Robotic(true),
        Zealous(true);

        public final boolean accessoryScale;

        Reforge(boolean accessoryScale) {
            this.accessoryScale = accessoryScale;
        }
    }
}
