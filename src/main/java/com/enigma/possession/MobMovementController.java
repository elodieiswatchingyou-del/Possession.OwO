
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
        if (mob == null || player == null || input == null) {
            return;
        }

        if (!mob.isValid() || !player.isOnline()) {
            return;
        }

        Location look = player.getLocation();

        double yaw = Math.toRadians(look.getYaw());

        Vector forward = new Vector(
                -Math.sin(yaw),
                0,
                Math.cos(yaw)
        );

        Vector right = new Vector(
                Math.cos(yaw),
                0,
                Math.sin(yaw)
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
