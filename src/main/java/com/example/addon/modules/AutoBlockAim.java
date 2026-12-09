package com.example.addon.modules;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class AutoBlockAim extends Module {
    public enum ClickMode {
        LeftClick,
        RightClick
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgAim = settings.createGroup("Smooth Aim");
    private final SettingGroup sgMove = settings.createGroup("Auto Move");

    // General
    private final Setting<List<Block>> targetBlocks = sgGeneral.add(new BlockListSetting.Builder()
        .name("target-blocks")
        .description("Chọn các loại block cần tự động nhắm vào (mặc định: Len đỏ).")
        .defaultValue(Blocks.RED_WOOL)
        .build()
    );

    private final Setting<ClickMode> clickMode = sgGeneral.add(new EnumSetting.Builder<ClickMode>()
        .name("click-mode")
        .description("Chọn Chuột trái (ném rìu) hoặc Chuột phải.")
        .defaultValue(ClickMode.LeftClick)
        .build()
    );

    private final Setting<Integer> scanRadius = sgGeneral.add(new IntSetting.Builder()
        .name("scan-radius")
        .description("Bán kính quét block xung quanh.")
        .defaultValue(36)
        .min(5)
        .max(64)
        .sliderRange(5, 64)
        .build()
    );

    private final Setting<Integer> actionDelayTicks = sgGeneral.add(new IntSetting.Builder()
        .name("delay-ticks")
        .description("Độ trễ giữa mỗi lần ném/click (20 ticks = 1 giây).")
        .defaultValue(15)
        .min(1)
        .max(100)
        .sliderRange(1, 100)
        .build()
    );

    private final Setting<Integer> targetCooldownSec = sgGeneral.add(new IntSetting.Builder()
        .name("target-cooldown-sec")
        .description("Tạm bỏ qua block vừa ném trong vài giây để chuyển sang block khác.")
        .defaultValue(3)
        .min(0)
        .max(30)
        .sliderRange(0, 30)
        .build()
    );

    private final Setting<Boolean> onlyWhenHoldingAxe = sgGeneral.add(new BoolSetting.Builder()
        .name("only-when-holding-axe")
        .description("Chỉ tự động ném khi trên tay đang cầm rìu.")
        .defaultValue(false)
        .build()
    );

    // Smooth Aim
    private final Setting<Double> rotateSpeed = sgAim.add(new DoubleSetting.Builder()
        .name("rotate-speed")
        .description("Tốc độ xoay đầu mỗi tick (độ/tick). Càng nhỏ xoay càng mượt và chậm.")
        .defaultValue(10.0)
        .min(1.0)
        .max(45.0)
        .sliderRange(1.0, 45.0)
        .build()
    );

    private final Setting<Double> aimTolerance = sgAim.add(new DoubleSetting.Builder()
        .name("aim-tolerance")
        .description("Sai số góc cho phép (độ) để bắt đầu ném khi đã xoay tới mục tiêu.")
        .defaultValue(2.5)
        .min(0.5)
        .max(10.0)
        .sliderRange(0.5, 10.0)
        .build()
    );

    private final Setting<Double> gravityComp = sgAim.add(new DoubleSetting.Builder()
        .name("gravity-compensation")
        .description("Nhích tâm ngắm lên cao một chút khi ném xa (0 = bay thẳng).")
        .defaultValue(0.02)
        .min(0.0)
        .max(0.15)
        .sliderRange(0.0, 0.15)
        .build()
    );

    // Auto Move
    private final Setting<Boolean> autoMove = sgMove.add(new BoolSetting.Builder()
        .name("auto-move")
        .description("Tự động đi tới gần nếu block ở xa hoặc bị che khuất tầm nhìn.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> throwRange = sgMove.add(new DoubleSetting.Builder()
        .name("throw-range")
        .description("Khoảng cách tối đa có thể đứng yên để ném/click.")
        .defaultValue(22.0)
        .min(3.0)
        .max(48.0)
        .sliderRange(3.0, 48.0)
        .visible(autoMove::get)
        .build()
    );

    private final Setting<Double> minDistance = sgMove.add(new DoubleSetting.Builder()
        .name("min-distance")
        .description("Khoảng cách tối thiểu, không đi quá sát chân cây.")
        .defaultValue(4.0)
        .min(1.0)
        .max(12.0)
        .sliderRange(1.0, 12.0)
        .visible(autoMove::get)
        .build()
    );

    private int delayTicks = 0;
    private BlockPos currentTarget = null;
    private Vec3d lastPos = null;
    private int stuckTicks = 0;
    private int recoveryTicks = 0;
    private final Map<BlockPos, Long> recentTargets = new HashMap<>();

    public AutoBlockAim() {
        super(Categories.Misc, "auto-block-aim", "Tự động di chuyển, xoay đầu mượt về block đã chọn rồi chuột trái/phải.");
    }

    @Override
    public void onActivate() {
        resetState();
    }

    @Override
    public void onDeactivate() {
        releaseMoveKeys();
        resetState();
    }

    private void resetState() {
        delayTicks = 0;
        currentTarget = null;
        lastPos = null;
        stuckTicks = 0;
        recoveryTicks = 0;
        recentTargets.clear();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;

        if (delayTicks > 0) delayTicks--;

        if (onlyWhenHoldingAxe.get() && !mc.player.getMainHandStack().isIn(ItemTags.AXES)) {
            releaseMoveKeys();
            return;
        }

        List<Block> allowed = targetBlocks.get();
        if (allowed.isEmpty()) {
            releaseMoveKeys();
            return;
        }

        long now = System.currentTimeMillis();
        recentTargets.entrySet().removeIf(e -> now > e.getValue());

        // Đang gỡ kẹt khi di chuyển
        if (recoveryTicks > 0) {
            handleStuckRecovery(now);
            return;
        }

        // Kiểm tra mục tiêu hiện tại còn tồn tại / chưa vào cooldown
        if (currentTarget != null) {
            if (recentTargets.containsKey(currentTarget) || !allowed.contains(mc.world.getBlockState(currentTarget).getBlock())) {
                currentTarget = null;
            }
        }

        if (currentTarget == null) {
            currentTarget = findBestBlock(allowed);
            stuckTicks = 0;
            lastPos = posOf(mc.player);
        }

        if (currentTarget == null) {
            releaseMoveKeys();
            return;
        }

        Vec3d eyePos = new Vec3d(mc.player.getX(), mc.player.getEyeY(), mc.player.getZ());
        Vec3d aimPoint = Vec3d.ofCenter(currentTarget);
        double dist = eyePos.distanceTo(aimPoint);
        boolean canSee = hasLineOfSight(eyePos, aimPoint, currentTarget);

        // Nếu đang bật autoMove và chưa vào tầm hoặc bị che khuất -> di chuyển lại gần
        if (autoMove.get() && (!canSee || dist > throwRange.get()) && dist > minDistance.get()) {
            moveTowards(aimPoint);
            // Vừa đi vừa xoay đầu từ từ về hướng block cho tự nhiên
            smoothRotateTowards(aimPoint.add(0, dist * gravityComp.get(), 0), rotateSpeed.get() * 0.6);
            checkIfStuck();
            return;
        }

        releaseMoveKeys();
        stuckTicks = 0;

        // Nếu không bật autoMove mà bị che tầm nhìn thì bỏ qua để tìm block khác nhìn thấy được
        if (!canSee) {
            recentTargets.put(currentTarget, now + 2000L);
            currentTarget = null;
            return;
        }

        // Xoay đầu mượt tới block
        Vec3d compensatedAim = aimPoint.add(0, dist * gravityComp.get(), 0);
        boolean aimed = smoothRotateTowards(compensatedAim, rotateSpeed.get());

        // Chỉ click khi đầu đã xoay chuẩn vào block và hết delay
        if (aimed && delayTicks == 0) {
            performClick(currentTarget);
            if (targetCooldownSec.get() > 0) {
                recentTargets.put(currentTarget, now + targetCooldownSec.get() * 1000L);
            }
            currentTarget = null;
            delayTicks = actionDelayTicks.get();
        }
    }

    private boolean smoothRotateTowards(Vec3d targetVec, double maxStepDeg) {
        float targetYaw = (float) Rotations.getYaw(targetVec);
        float targetPitch = (float) Rotations.getPitch(targetVec);

        float currentYaw = mc.player.getYaw();
        float currentPitch = mc.player.getPitch();

        float diffYaw = MathHelper.wrapDegrees(targetYaw - currentYaw);
        float diffPitch = targetPitch - currentPitch;

        float stepYaw = (float) MathHelper.clamp(diffYaw, -maxStepDeg, maxStepDeg);
        float stepPitch = (float) MathHelper.clamp(diffPitch, -maxStepDeg, maxStepDeg);

        mc.player.setYaw(currentYaw + stepYaw);
        mc.player.setPitch(MathHelper.clamp(currentPitch + stepPitch, -90.0f, 90.0f));

        double tol = aimTolerance.get();
        return Math.abs(diffYaw) <= tol && Math.abs(diffPitch) <= tol;
    }

    private BlockPos findBestBlock(List<Block> allowed) {
        BlockPos origin = mc.player.getBlockPos();
        Vec3d eyePos = new Vec3d(mc.player.getX(), mc.player.getEyeY(), mc.player.getZ());
        int r = scanRadius.get();

        BlockPos bestVisible = null;
        double bestVisibleDistSq = Double.MAX_VALUE;

        BlockPos bestAny = null;
        double bestAnyDistSq = Double.MAX_VALUE;

        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                for (int dy = -8; dy <= r; dy++) {
                    BlockPos pos = origin.add(dx, dy, dz);
                    if (recentTargets.containsKey(pos)) continue;

                    BlockState state = mc.world.getBlockState(pos);
                    if (!allowed.contains(state.getBlock())) continue;

                    Vec3d center = Vec3d.ofCenter(pos);
                    double distSq = eyePos.squaredDistanceTo(center);

                    if (hasLineOfSight(eyePos, center, pos)) {
                        if (distSq < bestVisibleDistSq) {
                            bestVisibleDistSq = distSq;
                            bestVisible = pos;
                        }
                    } else if (autoMove.get() && distSq < bestAnyDistSq) {
                        bestAnyDistSq = distSq;
                        bestAny = pos;
                    }
                }
            }
        }
        // Ưu tiên block đang nhìn thấy trực tiếp trước; nếu không có mới chạy tìm block bị che
        return bestVisible != null ? bestVisible : bestAny;
    }

    private boolean hasLineOfSight(Vec3d eyePos, Vec3d targetVec, BlockPos targetPos) {
        RaycastContext ctx = new RaycastContext(
            eyePos,
            targetVec,
            RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE,
            mc.player
        );
        BlockHitResult hit = mc.world.raycast(ctx);
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(targetPos);
    }

    private void performClick(BlockPos target) {
        if (mc.player == null || mc.interactionManager == null) return;

        if (clickMode.get() == ClickMode.LeftClick) {
            if (mc.crosshairTarget instanceof BlockHitResult bhr
                && bhr.getType() == HitResult.Type.BLOCK
                && bhr.getBlockPos().equals(target)) {
                mc.interactionManager.attackBlock(bhr.getBlockPos(), bhr.getSide());
            }
            mc.player.swingHand(Hand.MAIN_HAND);
        } else {
            if (mc.crosshairTarget instanceof BlockHitResult bhr
                && bhr.getType() == HitResult.Type.BLOCK
                && bhr.getBlockPos().equals(target)) {
                mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, bhr);
            } else {
                mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            }
            mc.player.swingHand(Hand.MAIN_HAND);
        }
    }

    private void moveTowards(Vec3d target) {
        Vec3d myPos = posOf(mc.player);
        double dx = target.x - myPos.x;
        double dz = target.z - myPos.z;
        double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));

        double diff = Math.toRadians(MathHelper.wrapDegrees((float) (targetYaw - mc.player.getYaw())));
        double forward = Math.cos(diff);
        double strafe = -Math.sin(diff);

        mc.options.forwardKey.setPressed(forward > 0.35);
        mc.options.backKey.setPressed(forward < -0.35);
        mc.options.rightKey.setPressed(strafe > 0.35);
        mc.options.leftKey.setPressed(strafe < -0.35);

        Vec3d dir = new Vec3d(dx, 0, dz).normalize();
        BlockPos frontFeet = BlockPos.ofFloored(myPos.x + dir.x * 0.85, myPos.y + 0.1, myPos.z + dir.z * 0.85);
        BlockPos frontHead = frontFeet.up(2);
        boolean blockedAtFeet = !mc.world.getBlockState(frontFeet).getCollisionShape(mc.world, frontFeet).isEmpty();
        boolean clearAbove = mc.world.getBlockState(frontHead).getCollisionShape(mc.world, frontHead).isEmpty();

        mc.options.jumpKey.setPressed((blockedAtFeet && clearAbove) || mc.player.isTouchingWater());
    }

    private void checkIfStuck() {
        Vec3d nowPos = posOf(mc.player);
        if (lastPos != null && nowPos.squaredDistanceTo(lastPos) < 0.0025) {
            stuckTicks++;
            if (stuckTicks >= 30) {
                recoveryTicks = 15;
                stuckTicks = 0;
            }
        } else {
            stuckTicks = 0;
        }
        lastPos = nowPos;
    }

    private void handleStuckRecovery(long now) {
        recoveryTicks--;
        if (recoveryTicks > 1) {
            mc.options.forwardKey.setPressed(false);
            mc.options.backKey.setPressed(true);
            mc.options.leftKey.setPressed(true);
            mc.options.rightKey.setPressed(false);
            mc.options.jumpKey.setPressed(true);
        } else {
            releaseMoveKeys();
            if (currentTarget != null) {
                recentTargets.put(currentTarget, now + 8000L);
                currentTarget = null;
            }
        }
    }

    private Vec3d posOf(net.minecraft.entity.Entity e) {
        return new Vec3d(e.getX(), e.getY(), e.getZ());
    }

    private void releaseMoveKeys() {
        if (mc.options == null) return;
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
    }
}
