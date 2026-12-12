
package com.enigma.possession;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class MobAttackController {

    private static final double ATTACK_RANGE = 3.5;
    private static final double ATTACK_DAMAGE = 3.0;
    private static final long ATTACK_COOLDOWN = 600L;

    private static final Map<UUID, Long> lastAttackTimes =
            new ConcurrentHashMap<>();

    private MobAttackController() {
    }

    public static boolean attack(Mob mob) {
        if (mob == null || !mob.isValid() || mob.isDead()) {
            return false;
        }

        UUID mobId = mob.getUniqueId();
        long now = System.currentTimeMillis();

        Long lastAttack = lastAttackTimes.get(mobId);

        if (lastAttack != null
                && now - lastAttack < ATTACK_COOLDOWN) {
            return false;
        }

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

        if (result == null || result.getHitEntity() == null) {
            return false;
        }

        Entity hitEntity = result.getHitEntity();

        if (!(hitEntity instanceof LivingEntity target)) {
            return false;
        }

        mob.swingMainHand();

        target.damage(ATTACK_DAMAGE, mob);

        lastAttackTimes.put(mobId, now);

        return true;
    }

    public static void clear(Mob mob) {
        if (mob != null) {
            lastAttackTimes.remove(mob.getUniqueId());
        }
    }
}
