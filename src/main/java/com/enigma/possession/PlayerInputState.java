
package com.enigma.possession;

public record PlayerInputState(
        float sideways,
        float forward,
        boolean jumping,
        boolean sneaking,
        boolean sprinting
) {
    public static PlayerInputState empty() {
        return new PlayerInputState(
                0.0f,
                0.0f,
                false,
                false,
                false
        );
    }
}
