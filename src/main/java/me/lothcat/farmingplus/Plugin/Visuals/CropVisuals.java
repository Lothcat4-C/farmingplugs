package me.lothcat.farmingplus.Plugin.Visuals;

import me.lothcat.farmingplus.Plugin.Managers.CropManager;
import org.bukkit.block.Block;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.Random;

public final class CropVisuals {
    private CropVisuals() {}

    // ---- tweak these ----
    public static final float SCALE_FIRST = 0.7f;      // size at stage 0
    public static final float SCALE_LAST = 1.0f;       // size at the final stage
    public static final float SIZE_VARIATION = 0.1f;   // +/- per crop (0.1 = 10%)
    public static final double OFFSET = 0.15;          // max shift from block center, in blocks
    public static final float HALF_HEIGHT = 0.5f;      // half the height of your model, so it stands on the ground
    public static final int GROW_TICKS = 20;           // how long a stage change animates

    /** A crop's fixed random look, derived from its position (nothing needs saving). */
    public record Look(double dx, double dz, float yaw, float size) {}

    public static Look lookFor(Block b) {
        long seed = ((long) b.getX() * 3129871L) ^ ((long) b.getZ() * 116129781L) ^ (long) b.getY();
        Random r = new Random(mix(seed));
        double dx = (r.nextDouble() * 2 - 1) * OFFSET;
        double dz = (r.nextDouble() * 2 - 1) * OFFSET;
        float yaw = r.nextFloat() * 360f;
        float size = 1f + (r.nextFloat() * 2 - 1) * SIZE_VARIATION;
        return new Look(dx, dz, yaw, size);
    }

    /** Scale for a stage: grows from SCALE_FIRST to SCALE_LAST, times this crop's own size. */
    public static float scaleFor(CropManager.CropType type, int stage, Look look) {
        float progress = type.maxStage() <= 0 ? 1f : (float) stage / type.maxStage();
        return (SCALE_FIRST + (SCALE_LAST - SCALE_FIRST) * progress) * look.size();
    }

    public static Transformation transform(float scale) {
        // Shift down as it shrinks so the bottom of the model stays on the ground.
        float lift = -HALF_HEIGHT * (1f - scale);
        return new Transformation(new Vector3f(0f, lift, 0f), new AxisAngle4f(),
                new Vector3f(scale), new AxisAngle4f());
    }

    public static void setScale(ItemDisplay d, float scale, boolean animate) {
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(animate ? GROW_TICKS : 0);
        d.setTransformation(transform(scale));
    }

    // Scrambles nearby coordinates so neighbouring crops don't look alike.
    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
