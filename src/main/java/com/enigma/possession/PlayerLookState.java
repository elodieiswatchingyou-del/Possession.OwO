package com.enigma.possession;

public record PlayerLookState(
        float yaw,
        float pitch
) {
    public static PlayerLookState empty() {
        return new PlayerLookState(
                0.0f,
                0.0f
        );
    }
}
