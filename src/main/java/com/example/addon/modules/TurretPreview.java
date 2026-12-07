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
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TurretPreview extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Double> scanRadius = sgGeneral.add(new DoubleSetting.Builder()
        .name("scan-radius")
        .description("Bán kính tìm các turret đang xây xung quanh.")
        .defaultValue(32.0)
        .min(4.0)
        .sliderMax(64.0)
        .build()
    );

    private final Setting<Double> maxScaleAt2000 = sgGeneral.add(new DoubleSetting.Builder()
        .name("max-scale-2000")
        .description("Chiều cao scale tối đa khi đạt Size 2000.")
        .defaultValue(48.0)
        .min(1.0)
        .sliderMax(100.0)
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
    private static final Pattern HOUR_PATTERN = Pattern.compile("(\\d+)h");
    private static final Pattern MIN_PATTERN = Pattern.compile("(\\d+)m");
    private static final Pattern SEC_PATTERN = Pattern.compile("(\\d+)s");

    private static class BuildingInfo {
        double percent;
        long remSeconds;
    }

    private static class TurretTracker {
        double firstScale = -1;
        long firstRemSec = -1;
        long lastSeenMs = 0;
    }

    private final Map<String, TurretTracker> trackers = new HashMap<>();

    public TurretPreview() {
        super(Categories.Misc, "turret-preview", "Tính Size tương lai dựa theo tốc độ lớn lên của turret.");
    }

    @Override
    public void onDeactivate() {
        trackers.clear();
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
                Vector3fc sNew = itemDisplay.getDataTracker().get(DisplayEntity.SCALE);
                Vector3fc sOld = existing.getDataTracker().get(DisplayEntity.SCALE);
                if ((sNew.x() + sNew.y() + sNew.z()) > (sOld.x() + sOld.y() + sOld.z())) {
                    bestPerTurret.put(key, itemDisplay);
                }
            }
        }

        long now = System.currentTimeMillis();
        for (Map.Entry<String, DisplayEntity.ItemDisplayEntity> entry : bestPerTurret.entrySet()) {
            String key = entry.getKey();
            DisplayEntity.ItemDisplayEntity itemDisplay = entry.getValue();

            BuildingInfo info = findNearbyBuildingInfo(itemDisplay);
            if (info == null) continue;

            double currentY = itemDisplay.getDataTracker().get(DisplayEntity.SCALE).y();
            TurretTracker tracker = trackers.computeIfAbsent(key, k -> new TurretTracker());
            tracker.lastSeenMs = now;

            if (tracker.firstScale < 0 || currentY < tracker.firstScale) {
                tracker.firstScale = currentY;
                tracker.firstRemSec = info.remSeconds;
            }

            Double predictedFinalScale = null;
            if (tracker.firstRemSec > 0 && info.remSeconds >= 0 && tracker.firstRemSec > info.remSeconds) {
                double ds = currentY - tracker.firstScale;
                double dt = tracker.firstRemSec - info.remSeconds;
                if (ds > 0.0001 && dt > 0.5) {
                    double ratePerSec = ds / dt;
                    predictedFinalScale = currentY + ratePerSec * info.remSeconds;
                }
            }

            if (predictedFinalScale == null && info.percent > 0.0) {
                predictedFinalScale = currentY / (info.percent / 100.0);
            }

            String label;
            if (predictedFinalScale == null) {
                label = "Dang do toc do... (" + String.format(Locale.US, "%.0f", info.percent) + "%)";
            } else {
                long predictedSize = Math.max(1, Math.min(2000, Math.round(2000.0 * (predictedFinalScale / maxScaleAt2000.get()))));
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

        trackers.entrySet().removeIf(e -> now - e.getValue().lastSeenMs > 10000);
    }

    private BuildingInfo findNearbyBuildingInfo(DisplayEntity.ItemDisplayEntity itemDisplay) {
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
            if (!clean.toLowerCase(Locale.ROOT).contains("building")) continue;

            Matcher m = PERCENT_PATTERN.matcher(clean);
            if (m.find()) {
                BuildingInfo info = new BuildingInfo();
                info.percent = Double.parseDouble(m.group(1));
                info.remSeconds = parseRemainingSeconds(clean);
                return info;
            }
        }
        return null;
    }

    private long parseRemainingSeconds(String text) {
        long total = 0;
        boolean found = false;
        Matcher hm = HOUR_PATTERN.matcher(text);
        if (hm.find()) { total += Long.parseLong(hm.group(1)) * 3600; found = true; }
        Matcher mm = MIN_PATTERN.matcher(text);
        if (mm.find()) { total += Long.parseLong(mm.group(1)) * 60; found = true; }
        Matcher sm = SEC_PATTERN.matcher(text);
        if (sm.find()) { total += Long.parseLong(sm.group(1)); found = true; }
        return found ? total : -1;
    }
}
