package com.example.addon.modules;

import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.renderer.text.TextRenderer;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.render.NametagUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.decoration.DisplayEntity;
import net.minecraft.text.Text;
import org.joml.Vector3d;
import org.joml.Vector3fc;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TurretPreview extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Double> scanRadius = sgGeneral.add(new DoubleSetting.Builder()
        .name("scan-radius")
        .description("Bán kính tìm các turret đang xây xung quanh.")
        .defaultValue(24.0)
        .min(4.0)
        .sliderMax(64.0)
        .build()
    );

    private final Setting<Double> startScale = sgGeneral.add(new DoubleSetting.Builder()
        .name("start-scale")
        .description("Độ lớn ban đầu của ItemDisplay lúc 0%.")
        .defaultValue(0.5)
        .min(0.0)
        .sliderMax(3.0)
        .build()
    );

    private final Setting<Double> maxScaleAt2000 = sgGeneral.add(new DoubleSetting.Builder()
        .name("max-scale-2000")
        .description("Chiều cao scale tối đa khi đạt Size 2000.")
        .defaultValue(24.0)
        .min(1.0)
        .sliderMax(40.0)
        .build()
    );

    private final Setting<Double> textOffsetY = sgGeneral.add(new DoubleSetting.Builder()
        .name("text-offset-y")
        .description("Độ cao của dòng chữ phía trên turret.")
        .defaultValue(2.6)
        .min(1.0)
        .sliderMax(6.0)
        .build()
    );

    private static final Pattern PERCENT_PATTERN = Pattern.compile("(\\d+(?:\\.\\d+)?)%");

    public TurretPreview() {
        super(Categories.Misc, "turret-preview", "Hiện số Size tương lai ngay phía trên đầu turret đang xây.");
    }

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        if (mc.player == null || mc.world == null) return;

        double maxDistSq = scanRadius.get() * scanRadius.get();
        Map<String, DisplayEntity.ItemDisplayEntity> bestPerTurret = new HashMap<>();

        for (Entity entity : mc.world.getEntities()) {
            if (!(entity instanceof DisplayEntity.ItemDisplayEntity itemDisplay)) continue;
            if (mc.player.squaredDistanceTo(itemDisplay) > maxDistSq) continue;

            String key = Math.round(itemDisplay.getX()) + "," + Math.round(itemDisplay.getZ());
            DisplayEntity.ItemDisplayEntity existing = bestPerTurret.get(key);
            if (existing == null) {
                bestPerTurret.put(key, itemDisplay);
            } else {
                float sNew = itemDisplay.getDataTracker().get(DisplayEntity.SCALE).y();
                float sOld = existing.getDataTracker().get(DisplayEntity.SCALE).y();
                if (sNew > sOld) {
                    bestPerTurret.put(key, itemDisplay);
                }
            }
        }

        for (DisplayEntity.ItemDisplayEntity itemDisplay : bestPerTurret.values()) {
            Double percent = findNearbyBuildingPercent(itemDisplay);
            if (percent == null) continue;

            Vector3fc scale = itemDisplay.getDataTracker().get(DisplayEntity.SCALE);
            double currentY = scale.y();

            String label;
            if (percent <= 0.0) {
                label = "Size: ? (0%)";
            } else {
                double s0 = startScale.get();
                double finalScale = s0 + (currentY - s0) / (percent / 100.0);
                long predictedSize = Math.max(1, Math.min(2000, Math.round(2000.0 * (finalScale / maxScaleAt2000.get()))));
                label = "Size: ~" + predictedSize;
            }

            Vector3d pos = new Vector3d(
                itemDisplay.getX(),
                itemDisplay.getY() + textOffsetY.get(),
                itemDisplay.getZ()
            );

            if (NametagUtils.to2D(pos, 1.1)) {
                NametagUtils.begin(pos);
                TextRenderer tr = TextRenderer.get();
                tr.begin(1.0, false, true);
                double w = tr.getWidth(label);
                tr.render(label, -w / 2.0, 0, new Color(255, 220, 80, 255), true);
                tr.end();
                NametagUtils.end();
            }
        }
    }

    private Double findNearbyBuildingPercent(DisplayEntity.ItemDisplayEntity itemDisplay) {
        for (Entity other : mc.world.getEntities()) {
            if (other == itemDisplay) continue;
            double dx = other.getX() - itemDisplay.getX();
            double dz = other.getZ() - itemDisplay.getZ();
            if (dx * dx + dz * dz > 4.0) continue;
            if (Math.abs(other.getY() - itemDisplay.getY()) > 6.0) continue;

            String textStr = null;
            if (other instanceof DisplayEntity.TextDisplayEntity textDisplay) {
                Text t = textDisplay.getDataTracker().get(DisplayEntity.TextDisplayEntity.TEXT);
                if (t != null) textStr = t.getString();
            } else if (other instanceof ArmorStandEntity armorStand && armorStand.hasCustomName()) {
                Text t = armorStand.getCustomName();
                if (t != null) textStr = t.getString();
            }

            if (textStr == null) continue;
            String clean = textStr.replaceAll("§.", "");
            if (!clean.toLowerCase().contains("building")) continue;

            Matcher m = PERCENT_PATTERN.matcher(clean);
            if (m.find()) {
                return Double.parseDouble(m.group(1));
            }
        }
        return null;
    }
}
