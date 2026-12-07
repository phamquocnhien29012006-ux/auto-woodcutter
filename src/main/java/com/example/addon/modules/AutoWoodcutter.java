package com.example.addon.modules;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.AxeItem;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

public class AutoWoodcutter extends Module {
    public enum AvoidMode {
        Flee,
        PauseAndSneak,
        Disconnect
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgAvoid = settings.createGroup("Player Avoidance");

    private final Setting<Double> chopRange = sgGeneral.add(new DoubleSetting.Builder()
        .name("chop-range")
        .description("Khoảng cách tối đa để chặt gỗ.")
        .defaultValue(4.5)
        .min(1.5)
        .sliderMax(6.0)
        .build()
    );

    private final Setting<Integer> maxHeight = sgGeneral.add(new IntSetting.Builder()
        .name("max-height")
        .description("Độ cao tối đa (tính từ chân) để chặt gỗ, tránh nhắm block quá cao.")
        .defaultValue(5)
        .min(1)
        .sliderMax(7)
        .build()
    );

    private final Setting<Integer> scanRadius = sgGeneral.add(new IntSetting.Builder()
        .name("scan-radius")
        .description("Bán kính tìm cây gỗ xung quanh.")
        .defaultValue(16)
        .min(4)
        .sliderMax(32)
        .build()
    );

    private final Setting<Boolean> rotate = sgGeneral.add(new BoolSetting.Builder()
        .name("rotate")
        .description("Bật/tắt xoay đầu khi chặt gỗ và di chuyển (tắt để tránh bị anti-cheat phát hiện).")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> autoWalk = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-walk")
        .description("Tự động đi tới cây gỗ gần nhất nếu ngoài tầm tay.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> breakLeaves = sgGeneral.add(new BoolSetting.Builder()
        .name("break-leaves")
        .description("Tự động đập lá cây nếu bị chắn đường.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> autoSwitch = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-switch")
        .description("Tự động chuyển sang rìu trên thanh hotbar.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> avoidPlayers = sgAvoid.add(new BoolSetting.Builder()
        .name("avoid-players")
        .description("Tự động né hoặc dừng khi có người chơi khác lại gần.")
        .defaultValue(true)
        .build()
    );

    private final Setting<AvoidMode> avoidMode = sgAvoid.add(new EnumSetting.Builder<AvoidMode>()
        .name("avoid-mode")
        .description("Hành động khi phát hiện người chơi ở gần.")
        .defaultValue(AvoidMode.Flee)
        .visible(avoidPlayers::get)
        .build()
    );

    private final Setting<Double> avoidRadius = sgAvoid.add(new DoubleSetting.Builder()
        .name("avoid-radius")
        .description("Khoảng cách phát hiện người chơi (blocks).")
        .defaultValue(24.0)
        .min(5.0)
        .sliderMax(64.0)
        .visible(avoidPlayers::get)
        .build()
    );

    private final Setting<Double> safeMargin = sgAvoid.add(new DoubleSetting.Builder()
        .name("safe-margin")
        .description("Khoảng cách chạy thêm ra xa trước khi quay lại chặt tiếp.")
        .defaultValue(12.0)
        .min(2.0)
        .sliderMax(32.0)
        .visible(() -> avoidPlayers.get() && avoidMode.get() == AvoidMode.Flee)
        .build()
    );

    private final Setting<Boolean> ignoreFriends = sgAvoid.add(new BoolSetting.Builder()
        .name("ignore-friends")
        .description("Bỏ qua người chơi đã thêm vào danh sách Friends của Meteor.")
        .defaultValue(true)
        .visible(avoidPlayers::get)
        .build()
    );

    private boolean isAvoiding = false;
    private BlockPos currentTarget = null;

    public AutoWoodcutter() {
        super(Categories.Misc, "auto-woodcutter", "Tự động chặt gỗ trong tầm với và né người chơi.");
    }

    @Override
    public void onDeactivate() {
        releaseKeys();
        isAvoiding = false;
        currentTarget = null;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;

        // 1. Kiểm tra người chơi xung quanh
        if (avoidPlayers.get()) {
            PlayerEntity nearestPlayer = findNearestThreat();
            double triggerDist = isAvoiding ? (avoidRadius.get() + safeMargin.get()) : avoidRadius.get();

            if (nearestPlayer != null && mc.player.distanceTo(nearestPlayer) <= triggerDist) {
                isAvoiding = true;
                currentTarget = null;
                handleAvoidance(nearestPlayer);
                return;
            } else if (isAvoiding) {
                isAvoiding = false;
                releaseKeys();
            }
        }

        // 2. Chờ nếu đang ăn
        if (mc.player.isUsingItem()) return;

        // 3. Chuyển sang rìu nếu cần
        if (autoSwitch.get() && !(mc.player.getMainHandStack().getItem() instanceof AxeItem)) {
            FindItemResult axe = InvUtils.findInHotbar(stack -> stack.getItem() instanceof AxeItem);
            if (axe.found()) {
                InvUtils.swap(axe.slot(), false);
            }
        }

        // 4. Tìm block gỗ gần nhất trong tầm cao đủ đập
        if (currentTarget == null || !isLog(currentTarget) || !isReachableHeight(currentTarget) || isOutOfScan(currentTarget)) {
            currentTarget = findNearestLog();
        }

        if (currentTarget == null) {
            releaseKeys();
            return;
        }

        Vec3d targetCenter = Vec3d.ofCenter(currentTarget);
        double distSq = mc.player.getEyePos().squaredDistanceTo(targetCenter);
        double maxRange = chopRange.get();

        // 5. Nếu trong tầm chặt -> chặt (có hoặc không xoay đầu)
        if (distSq <= maxRange * maxRange) {
            releaseKeys();
            if (rotate.get()) {
                Rotations.rotate(Rotations.getYaw(targetCenter), Rotations.getPitch(targetCenter), () -> {
                    BlockUtils.breakBlock(currentTarget, true);
                });
            } else {
                BlockUtils.breakBlock(currentTarget, true);
            }
        } else if (autoWalk.get()) {
            // 6. Nếu bị lá cây chắn ngay trước mặt -> đập lá
            if (breakLeaves.get() && mc.crosshairTarget instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
                BlockPos hitPos = hit.getBlockPos();
                if (mc.world.getBlockState(hitPos).isIn(BlockTags.LEAVES)) {
                    BlockUtils.breakBlock(hitPos, true);
                    return;
                }
            }

            moveTowards(targetCenter, false);
        } else {
            releaseKeys();
        }
    }

    private void moveTowards(Vec3d target, boolean sprint) {
        if (rotate.get()) {
            mc.player.setYaw((float) Rotations.getYaw(target));
            mc.options.forwardKey.setPressed(true);
            mc.options.backKey.setPressed(false);
            mc.options.leftKey.setPressed(false);
            mc.options.rightKey.setPressed(false);
        } else {
            double dx = target.x - mc.player.getX();
            double dz = target.z - mc.player.getZ();
            double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
            double diff = MathHelper.wrapDegrees(targetYaw - mc.player.getYaw());

            mc.options.forwardKey.setPressed(Math.abs(diff) <= 67.5);
            mc.options.backKey.setPressed(Math.abs(diff) >= 112.5);
            mc.options.rightKey.setPressed(diff >= 22.5 && diff <= 157.5);
            mc.options.leftKey.setPressed(diff <= -22.5 && diff >= -157.5);
        }
        mc.options.sprintKey.setPressed(sprint);
        mc.options.sneakKey.setPressed(false);
        mc.options.jumpKey.setPressed(mc.player.horizontalCollision);
    }

    private PlayerEntity findNearestThreat() {
        PlayerEntity closest = null;
        double closestDistSq = Double.MAX_VALUE;

        for (PlayerEntity player : mc.world.getPlayers()) {
            if (player == mc.player) continue;
            if (player.isSpectator()) continue;
            if (ignoreFriends.get() && Friends.get().isFriend(player)) continue;

            double dSq = mc.player.squaredDistanceTo(player);
            if (dSq < closestDistSq) {
                closestDistSq = dSq;
                closest = player;
            }
        }
        return closest;
    }

    private void handleAvoidance(PlayerEntity threat) {
        switch (avoidMode.get()) {
            case Flee -> {
                Vec3d playerPos = new Vec3d(mc.player.getX(), mc.player.getY(), mc.player.getZ());
                Vec3d threatPos = new Vec3d(threat.getX(), threat.getY(), threat.getZ());
                Vec3d away = playerPos.subtract(threatPos);
                Vec3d fleeTarget = playerPos.add(away.normalize().multiply(10.0));
                moveTowards(fleeTarget, true);
            }
            case PauseAndSneak -> {
                releaseKeys();
                mc.options.sneakKey.setPressed(true);
            }
            case Disconnect -> {
                releaseKeys();
                if (mc.player.networkHandler != null) {
                    mc.player.networkHandler.getConnection().disconnect(
                        Text.literal("[AutoWoodcutter] Phát hiện người chơi gần bạn: " + threat.getName().getString())
                    );
                }
                toggle();
            }
        }
    }

    private BlockPos findNearestLog() {
        BlockPos playerPos = mc.player.getBlockPos();
        int r = scanRadius.get();
        int maxH = maxHeight.get();
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;

        for (int x = -r; x <= r; x++) {
            for (int y = -2; y <= maxH; y++) {
                for (int z = -r; z <= r; z++) {
                    BlockPos pos = playerPos.add(x, y, z);
                    if (isLog(pos) && isReachableHeight(pos)) {
                        double dSq = playerPos.getSquaredDistance(pos);
                        if (dSq < bestDistSq) {
                            bestDistSq = dSq;
                            best = pos;
                        }
                    }
                }
            }
        }
        return best;
    }

    private boolean isReachableHeight(BlockPos pos) {
        double verticalDist = Math.abs((pos.getY() + 0.5) - mc.player.getEyeY());
        int dy = pos.getY() - mc.player.getBlockPos().getY();
        return dy >= -2 && dy <= maxHeight.get() && verticalDist <= chopRange.get();
    }

    private boolean isLog(BlockPos pos) {
        return mc.world.getBlockState(pos).isIn(BlockTags.LOGS);
    }

    private boolean isOutOfScan(BlockPos pos) {
        int r = scanRadius.get() + 4;
        return mc.player.getBlockPos().getSquaredDistance(pos) > r * r;
    }

    private void releaseKeys() {
        if (mc.options == null) return;
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
        mc.options.sneakKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
    }
}
