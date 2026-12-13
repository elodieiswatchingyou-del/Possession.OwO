
package com.enigma.possession;

import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class MobMovementController {

    private static final double WALK_SPEED = 0.22;
    private static final double SPRINT_SPEED = 0.34;
    private static final double SNEAK_SPEED = 0.10;
    private static final double JUMP_POWER = 0.42;

    private static final double GROUND_ACCELERATION = 0.45;
    private static final double AIR_ACCELERATION = 0.20;

    private static final Map<UUID, Boolean> jumpLocks =
            new ConcurrentHashMap<>();

    private MobMovementController() {
    }

    public static void applyInput(
            Mob mob,
            Player player,
            PlayerInputState input
    ) {
        if (player == null) {
            return;
        }

        applyInput(
                mob,
                player,
                input,
                new PlayerLookState(
                        player.getLocation().getYaw(),
                        player.getLocation().getPitch()
                )
        );
    }

    public static void applyInput(
            Mob mob,
            Player player,
            PlayerInputState input,
            PlayerLookState lookState
    ) {
        if (mob == null || player == null
                || input == null || lookState == null) {
            return;
        }

        if (!mob.isValid() || mob.isDead() || !player.isOnline()) {
            return;
        }

        UUID playerId = player.getUniqueId();

        float yaw = lookState.yaw();
        float pitch = Math.max(
                -90.0f,
                Math.min(90.0f, lookState.pitch())
        );

        mob.setRotation(yaw, pitch);

        double radians = Math.toRadians(yaw);

        Vector forward = new Vector(
                -Math.sin(radians),
                0,
                Math.cos(radians)
        );

        // Positive sideways input means the player's D/right key.
        // Minecraft yaw 0 faces +Z, so right is -X at that yaw.
        Vector right = new Vector(
                -Math.cos(radians),
                0,
                -Math.sin(radians)
        );

        double sideways = Math.max(
                -1.0,
                Math.min(1.0, input.sideways())
        );

        double forwardInput = Math.max(
                -1.0,
                Math.min(1.0, input.forward())
        );

        Vector desiredMovement = forward
                .multiply(forwardInput)
                .add(right.multiply(sideways));

        if (desiredMovement.lengthSquared() > 1.0) {
            desiredMovement.normalize();
        }

        double speed;

        if (input.sneaking()) {
            speed = SNEAK_SPEED;
        } else if (input.sprinting()) {
            speed = SPRINT_SPEED;
        } else {
            speed = WALK_SPEED;
        }

        desiredMovement.multiply(speed);

        Vector currentVelocity = mob.getVelocity();

        double acceleration = mob.isOnGround()
                ? GROUND_ACCELERATION
                : AIR_ACCELERATION;

        double horizontalX = currentVelocity.getX()
                + (desiredMovement.getX() - currentVelocity.getX())
                * acceleration;

        double horizontalZ = currentVelocity.getZ()
                + (desiredMovement.getZ() - currentVelocity.getZ())
                * acceleration;

        double verticalVelocity = currentVelocity.getY();

        boolean jumpLocked = jumpLocks.getOrDefault(
                playerId,
                false
        );

        if (!input.jumping()) {
            jumpLocks.remove(playerId);

        } else if (!jumpLocked && mob.isOnGround()) {
            verticalVelocity = JUMP_POWER;
            jumpLocks.put(playerId, true);
        }

        mob.setVelocity(new Vector(
                horizontalX,
                verticalVelocity,
                horizontalZ
        ));
    }

    public static void clear(Player player) {
        if (player != null) {
            jumpLocks.remove(player.getUniqueId());
        }
    }
}
