package com.example.addon.modules;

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

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AutoReforge extends Module {
    private static final int ITEM_SLOT = 22;
    private static final int ANVIL_SLOT = 40;
    private static final Pattern POSITIVE_PERCENT = Pattern.compile("\\(\\+(\\d+(?:\\.\\d+)?)%\\)");

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgPickaxe = settings.createGroup("Pickaxe");
    private final SettingGroup sgSword = settings.createGroup("Sword / Wand");
    private final SettingGroup sgWear = settings.createGroup("Wear / Offhand");
    private final SettingGroup sgAccessory = settings.createGroup("Accessory");

    private final Map<Reforge, Setting<Boolean>> reforgeToggles = new EnumMap<>(Reforge.class);

    private final Setting<Rarity> minRarity = sgGeneral.add(new EnumSetting.Builder<Rarity>()
        .name("min-rarity")
        .description("Minimum rarity required to stop.")
        .defaultValue(Rarity.LEGENDARY)
        .build()
    );

    private final Setting<Integer> clickDelay = sgGeneral.add(new IntSetting.Builder>()
        .name("click-delay")
        .description("Ticks to wait between anvil clicks.")
        .defaultValue(4)
        .min(1)
        .sliderMax(40)
        .build()
    );

    private final Setting<Integer> maxClicks = sgGeneral.add(new IntSetting.Builder>()
        .name("max-clicks")
        .description("Maximum clicks before stopping (0 = unlimited).")
        .defaultValue(0)
        .min(0)
        .sliderMax(5000)
        .build()
    );

    private final Setting<Boolean> stopOnLowCoins = sgGeneral.add(new BoolSetting.Builder>()
        .name("stop-on-low-coins")
        .description("Stop automatically when chat reports insufficient coins.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> notify = sgGeneral.add(new BoolSetting.Builder>()
        .name("notify")
        .description("Send a chat message when a target reforge is hit or stopped.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> autoDisable = sgGeneral.add(new BoolSetting.Builder>()
        .name("auto-disable")
        .description("Disable module after hitting a target reforge.")
        .defaultValue(true)
        .build()
    );

    private int timer = 0;
    private int clicks = 0;

    public AutoReforge() {
        super(Categories.Misc, "auto-reforge", "Auto clicks the anvil in Weapon Reforge until a selected reforge & rarity is hit.");

        for (Reforge r : Reforge.values()) {
            SettingGroup group = switch (r.group) {
                case PICKAXE -> sgPickaxe;
                case SWORD -> sgSword;
                case WEAR -> sgWear;
                case ACCESSORY -> sgAccessory;
            };
            Setting<Boolean> toggle = group.add(new BoolSetting.Builder()
                .name(r.name().toLowerCase(Locale.ROOT))
                .description("Stop when rolling " + r.name() + ".")
                .defaultValue(r == Reforge.Fortunate)
                .build()
            );
            reforgeToggles.put(r, toggle);
        }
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
            if (notify.get()) info("Stopped: not enough Coins (clicked %d times).", clicks);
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

        String itemName = stripFormatting(weapon.getName().getString());
        Reforge currentReforge = detectReforge(itemName);
        boolean isAccessory = currentReforge != null && currentReforge.group == ReforgeGroup.ACCESSORY;
        Rarity currentRarity = detectRarity(weapon, isAccessory);

        boolean reforgeMatch = isReforgeSelected(currentReforge);
        boolean rarityMatch = currentRarity != null && currentRarity.ordinal() >= minRarity.get().ordinal();

        if (reforgeMatch && rarityMatch) {
            if (notify.get()) {
                info("Hit %s (%s) after %d clicks!",
                    currentReforge != null ? currentReforge.name() : "Unknown",
                    currentRarity.name(),
                    clicks
                );
            }
            if (autoDisable.get()) toggle();
            return;
        }

        if (maxClicks.get() > 0 && clicks >= maxClicks.get()) {
            if (notify.get()) warning("Reached max clicks (%d), stopping.", maxClicks.get());
            toggle();
            return;
        }

        if (timer > 0) {
            timer--;
            return;
        }

        mc.interactionManager.clickSlot(handler.syncId, ANVIL_SLOT, 0, SlotActionType.PICKUP, mc.player);
        clicks++;
        timer = clickDelay.get();
    }

    private boolean isReforgeSelected(Reforge current) {
        boolean anyChecked = false;
        for (Setting<Boolean> s : reforgeToggles.values()) {
            if (s.get()) {
                anyChecked = true;
                break;
            }
        }
        // If nothing is checked, accept any reforge
        if (!anyChecked) return true;
        if (current == null) return false;
        Setting<Boolean> toggle = reforgeToggles.get(current);
        return toggle != null && toggle.get();
    }

    private Reforge detectReforge(String itemName) {
        String lower = itemName.toLowerCase(Locale.ROOT).trim();
        for (Reforge r : Reforge.values()) {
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

    private enum ReforgeGroup {
        PICKAXE,
        SWORD,
        WEAR,
        ACCESSORY
    }

    public enum Reforge {
        // Pickaxe
        Fortunate(ReforgeGroup.PICKAXE),
        Swift(ReforgeGroup.PICKAXE),

        // Sword / Dungeon Wand
        Brutal(ReforgeGroup.SWORD),
        Savage(ReforgeGroup.SWORD),
        Fierce(ReforgeGroup.SWORD),
        Charged(ReforgeGroup.SWORD),

        // All Wear, Offhand
        Reinforced(ReforgeGroup.WEAR),
        Wise(ReforgeGroup.WEAR),
        Blessed(ReforgeGroup.WEAR),
        Forceful(ReforgeGroup.WEAR),
        Exposed(ReforgeGroup.WEAR),
        Nimble(ReforgeGroup.WEAR),
        Mechanized(ReforgeGroup.WEAR),
        Vicious(ReforgeGroup.WEAR),

        // Accessory (1/4 % scale)
        Godly(ReforgeGroup.ACCESSORY),
        Superior(ReforgeGroup.ACCESSORY),
        Itchy(ReforgeGroup.ACCESSORY),
        Vivid(ReforgeGroup.ACCESSORY),
        Robotic(ReforgeGroup.ACCESSORY),
        Zealous(ReforgeGroup.ACCESSORY);

        public final ReforgeGroup group;

        Reforge(ReforgeGroup group) {
            this.group = group;
        }
    }
}
