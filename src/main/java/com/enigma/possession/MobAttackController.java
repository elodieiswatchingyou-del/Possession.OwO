package com.enigma.possession;

import org.bukkit.Location;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class MobAttackController {

    private static final double ATTACK_RANGE = 3.5;
    private static final double ATTACK_DAMAGE = 3.0;
    private static final long ATTACK_COOLDOWN_NANOS =
            600_000_000L;

    private static final Map<UUID, Long> lastAttackTimes =
            new ConcurrentHashMap<>();

    private MobAttackController() {
    }

    /**
     * Performs one attack input.
     *
     * The mob swings even when no target is hit. The return value indicates
     * whether a living target actually received damage.
     */
    public static boolean attack(Mob mob) {
        if (mob == null || !mob.isValid() || mob.isDead()) {
            return false;
        }

        UUID mobId = mob.getUniqueId();
        long now = System.nanoTime();

        Long lastAttack = lastAttackTimes.get(mobId);
        if (lastAttack != null
                && now - lastAttack < ATTACK_COOLDOWN_NANOS) {
            return false;
        }

        // Start the cooldown for every accepted click, including a miss.
        lastAttackTimes.put(mobId, now);
        mob.swingMainHand();

        Location eyeLocation = mob.getEyeLocation();
        Vector direction = eyeLocation.getDirection();

        RayTraceResult result = mob.getWorld().rayTraceEntities(
                eyeLocation,
                direction,
                ATTACK_RANGE,
                0.3,
                entity -> entity instanceof LivingEntity
                        && entity != mob
                        && !entity.isDead()
        );

        if (result == null
                || !(result.getHitEntity() instanceof LivingEntity target)) {
            return false;
        }

        target.damage(ATTACK_DAMAGE, mob);
        return true;
    }

    public static void clear(Mob mob) {
        if (mob != null) {
            lastAttackTimes.remove(mob.getUniqueId());
        }
    }
}
