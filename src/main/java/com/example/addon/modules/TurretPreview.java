package com.example.addon.modules;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;

public class TurretPreview extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgRender = settings.createGroup("Render");

    private final Setting<Integer> turretSize = sgGeneral.add(new IntSetting.Builder()
        .name("turret-size")
        .description("Size của trụ (tối đa 2000).")
        .defaultValue(2000)
        .min(1)
        .sliderMax(2000)
        .build()
    );

    private final Setting<Integer> maxFloors = sgGeneral.add(new IntSetting.Builder()
        .name("max-floors")
        .description("Số tầng tối đa khi đạt size 2000 (mặc định 8 tầng).")
        .defaultValue(8)
        .min(1)
        .sliderMax(16)
        .build()
    );

    private final Setting<Integer> floorWidth = sgGeneral.add(new IntSetting.Builder()
        .name("floor-width")
        .description("Độ rộng mỗi tầng (mặc định 3 = 3x3).")
        .defaultValue(3)
        .min(1)
        .sliderMax(9)
        .build()
    );

    private final Setting<Boolean> showLayerLines = sgGeneral.add(new BoolSetting.Builder()
        .name("show-layer-lines")
        .description("Vẽ khung chia rõ từng tầng từ 1 đến 8.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> showCoverageBox = sgGeneral.add(new BoolSetting.Builder()
        .name("show-coverage-box")
        .description("Hiện thêm khung vùng phủ tổng theo size (2000) bên ngoài.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> lockPosition = sgGeneral.add(new BoolSetting.Builder()
        .name("lock-position")
        .description("Khóa cố định khung tại vị trí đang trỏ để đi vòng quanh ngắm.")
        .defaultValue(false)
        .onChanged(locked -> {
            if (locked && mc.crosshairTarget instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
                lockedPos = hit.getBlockPos();
            } else if (!locked) {
                lockedPos = null;
            }
        })
        .build()
    );

    private final Setting<SettingColor> pillarSideColor = sgRender.add(new ColorSetting.Builder()
        .name("pillar-side-color")
        .description("Màu mặt bên của trụ 3x3.")
        .defaultValue(new SettingColor(255, 105, 180, 45))
        .build()
    );

    private final Setting<SettingColor> pillarLineColor = sgRender.add(new ColorSetting.Builder()
        .name("pillar-line-color")
        .description("Màu viền của trụ 3x3.")
        .defaultValue(new SettingColor(255, 105, 180, 230))
        .build()
    );

    private final Setting<SettingColor> coverageColor = sgRender.add(new ColorSetting.Builder()
        .name("coverage-color")
        .description("Màu khung vùng phủ bên ngoài.")
        .defaultValue(new SettingColor(0, 200, 255, 160))
        .visible(showCoverageBox::get)
        .build()
    );

    private BlockPos lockedPos = null;

    public TurretPreview() {
        super(Categories.Misc, "turret-preview", "Xem trước độ lớn trụ turret 3x3 (cao max 8 tầng, size max 2000).");
    }

    @Override
    public void onDeactivate() {
        lockedPos = null;
        if (lockPosition.get()) {
            lockPosition.set(false);
        }
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (mc.player == null || mc.world == null) return;

        BlockPos center = lockedPos;
        if (center == null) {
            if (mc.crosshairTarget instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
                center = hit.getBlockPos();
            } else {
                center = mc.player.getBlockPos();
            }
        }

        int floors = Math.max(1, (int) Math.round(maxFloors.get() * (turretSize.get() / 2000.0)));
        int w = floorWidth.get();
        int half = w / 2;

        double minX = center.getX() - half;
        double maxX = minX + w;
        double minZ = center.getZ() - half;
        double maxZ = minZ + w;
        double baseY = center.getY();

        if (showLayerLines.get()) {
            for (int f = 0; f < floors; f++) {
                event.renderer.box(
                    minX, baseY + f, minZ,
                    maxX, baseY + f + 1.0, maxZ,
                    pillarSideColor.get(), pillarLineColor.get(), ShapeMode.Both, 0
                );
            }
        } else {
            event.renderer.box(
                minX, baseY, minZ,
                maxX, baseY + floors, maxZ,
                pillarSideColor.get(), pillarLineColor.get(), ShapeMode.Both, 0
            );
        }

        // Vẽ tâm cục Bedrock 1x1 ở đáy
        event.renderer.box(
            center.getX(), baseY, center.getZ(),
            center.getX() + 1.0, baseY + 1.0, center.getZ() + 1.0,
            new SettingColor(255, 255, 255, 60),
            new SettingColor(255, 255, 255, 255),
            ShapeMode.Both, 0
        );

        // Vẽ thêm khung vùng phủ tổng nếu bật
        if (showCoverageBox.get()) {
            double area = (double) turretSize.get() / floors;
            double side = Math.sqrt(area);
            double cx = center.getX() + 0.5;
            double cz = center.getZ() + 0.5;
            event.renderer.box(
                cx - side / 2.0, baseY, cz - side / 2.0,
                cx + side / 2.0, baseY + floors, cz + side / 2.0,
                new SettingColor(coverageColor.get().r, coverageColor.get().g, coverageColor.get().b, 20),
                coverageColor.get(),
                ShapeMode.Both, 0
            );
        }
    }
}
    
