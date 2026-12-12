
package com.enigma.possession;

public record PlayerActionState(
        boolean attacking,
        boolean usingItem
) {
    public static PlayerActionState empty() {
        return new PlayerActionState(
                false,
                false
        );
    }
}
