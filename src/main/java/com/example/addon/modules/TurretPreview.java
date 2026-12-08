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

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TurretPreview extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgCalib = settings.createGroup("Calibration (2 Diem Chuan)");

    private final Setting<Double> scanRadius = sgGeneral.add(new DoubleSetting.Builder()
        .name("scan-radius")
        .description("Bán kính tìm các turret đang xây xung quanh.")
        .defaultValue(32.0)
        .min(4.0)
        .sliderMax(64.0)
        .build()
    );

    private final Setting<Double> sizeBuffPercent = sgGeneral.add(new DoubleSetting.Builder()
        .name("size-buff-percent")
        .description("Phần trăm buff Size đang có (0 = không buff, 20 = +20%, 100 = x2).")
        .defaultValue(0.0)
        .min(0.0)
        .sliderMax(500.0)
        .build()
    );

    private final Setting<Boolean> showRawScale = sgGeneral.add(new BoolSetting.Builder()
        .name("show-raw-scale")
        .description("Hiện thêm giá trị Scale dự kiến (S=...) để tiện hiệu chỉnh mốc Point 2.")
        .defaultValue(false)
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

    private final Setting<Double> calibScale1 = sgCalib.add(new DoubleSetting.Builder()
        .name("point1-scale")
        .description("Giá trị Scale đo được của tháp chuẩn 1.")
        .defaultValue(2.16)
        .min(0.1)
        .sliderMax(50.0)
        .build()
    );

    private final Setting<Integer> calibSize1 = sgCalib.add(new IntSetting.Builder()
        .name("point1-size")
        .description("Size thật của tháp chuẩn 1.")
        .defaultValue(90)
        .min(1)
        .sliderMax(3000)
        .build()
    );

    private final Setting<Double> calibScale2 = sgCalib.add(new DoubleSetting.Builder()
        .name("point2-scale")
        .description("Giá trị Scale đo được của tháp chuẩn 2.")
        .defaultValue(12.65)
        .min(0.5)
        .sliderMax(100.0)
        .build()
    );

    private final Setting<Integer> calibSize2 = sgCalib.add(new IntSetting.Builder()
        .name("point2-size")
        .description("Size thật của tháp chuẩn 2.")
        .defaultValue(295)
        .min(1)
        .sliderMax(3000)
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

    private static class Sample {
        final long remSec;
        final double scale;
        Sample(long remSec, double scale) {
            this.remSec = remSec;
            this.scale = scale;
        }
    }

    private static class TurretTracker {
        final List<Sample> samples = new ArrayList<>();
        long lastRemSec = -1;
        long lastSeenMs = 0;
    }

    private final Map<String, TurretTracker> trackers = new HashMap<>();

    public TurretPreview() {
        super(Categories.Misc, "turret-preview", "Dự đoán Size turret bằng hồi quy tuyến tính và hiệu chỉnh 2 điểm.");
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

            if (info.remSeconds >= 0 && info.remSeconds != tracker.lastRemSec) {
                tracker.lastRemSec = info.remSeconds;
                tracker.samples.add(new Sample(info.remSeconds, currentY));
                if (tracker.samples.size() > 60) {
                    tracker.samples.remove(0);
                }
            }

            Double predictedFinalScale = computeLeastSquaresFinalScale(tracker.samples, currentY, info.remSeconds);
            if (predictedFinalScale == null && info.percent > 0.0) {
                predictedFinalScale = currentY / (info.percent / 100.0);
            }

            String label;
            if (predictedFinalScale == null) {
                label = "Dang do... (" + String.format(Locale.US, "%.0f", info.percent) + "%)";
            } else {
                double baseSize = interpolateSize(predictedFinalScale);
                double buffMult = 1.0 + (sizeBuffPercent.get() / 100.0);
                long predictedSize = Math.max(1, Math.round(baseSize * buffMult));
                label = "Size: ~" + predictedSize;
                if (showRawScale.get()) {
                    label += String.format(Locale.US, " (S=%.2f)", predictedFinalScale);
                }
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

    private Double computeLeastSquaresFinalScale(List<Sample> samples, double currentY, long currentRemSec) {
        if (samples.size() < 4 || currentRemSec < 0) return null;

        long t0 = samples.get(0).remSec;
        long tLast = samples.get(samples.size() - 1).remSec;
        if (t0 - tLast < 3) return null;

        double sumX = 0, sumY = 0, sumXX = 0, sumXY = 0;
        int n = samples.size();
        for (Sample s : samples) {
            double x = (double) (t0 - s.remSec);
            double y = s.scale;
            sumX += x;
            sumY += y;
            sumXX += x * x;
            sumXY += x * y;
        }

        double denom = n * sumXX - sumX * sumX;
        if (Math.abs(denom) < 1e-9) return null;

        double slope = (n * sumXY - sumX * sumY) / denom;
        if (slope <= 0.00001) return null;

        return currentY + slope * currentRemSec;
    }

    private double interpolateSize(double finalScale) {
        double s1 = calibScale1.get();
        double z1 = calibSize1.get();
        double s2 = calibScale2.get();
        double z2 = calibSize2.get();

        if (Math.abs(s2 - s1) < 0.001) {
            return z1 * (finalScale / Math.max(0.1, s1));
        }
        double slope = (z2 - z1) / (s2 - s1);
        double res = z1 + (finalScale - s1) * slope;
        return Math.max(1.0, res);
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
