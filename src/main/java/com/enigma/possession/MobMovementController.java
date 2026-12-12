
package com.enigma.possession;

import org.bukkit.Location;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

public class MobMovementController {

    private static final double WALK_SPEED = 0.22;
    private static final double SPRINT_SPEED = 0.34;
    private static final double SNEAK_SPEED = 0.10;
    private static final double JUMP_POWER = 0.42;

    private MobMovementController() {
    }

    public static void applyInput(
            Mob mob,
            Player player,
            PlayerInputState input
    ) {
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

        if (!mob.isValid() || !player.isOnline()) {
            return;
        }

        float yaw = lookState.yaw();

        Location mobLocation = mob.getLocation();

        mobLocation.setYaw(yaw);
        mob.setRotation(yaw, 0.0f);

        double radians = Math.toRadians(yaw);

        Vector forward = new Vector(
                -Math.sin(radians),
                0,
                Math.cos(radians)
        );

        Vector right = new Vector(
                Math.cos(radians),
                0,
                Math.sin(radians)
        );

        Vector movement = forward.multiply(input.forward())
                .add(right.multiply(input.sideways()));

        if (movement.lengthSquared() > 1.0) {
            movement.normalize();
        }

        double speed;

        if (input.sneaking()) {
            speed = SNEAK_SPEED;
        } else if (input.sprinting()) {
            speed = SPRINT_SPEED;
        } else {
            speed = WALK_SPEED;
        }

        movement.multiply(speed);

        Vector currentVelocity = mob.getVelocity();

        double verticalVelocity = currentVelocity.getY();

        if (input.jumping() && mob.isOnGround()) {
            verticalVelocity = JUMP_POWER;
        }

        mob.setVelocity(new Vector(
                movement.getX(),
                verticalVelocity,
                movement.getZ()
        ));
    }
}
