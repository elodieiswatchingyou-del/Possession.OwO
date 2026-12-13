
package com.enigma.possession;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

public class NetworkInputProbe implements Listener {

    private static final String HANDLER_NAME =
            "possession_input_probe";

    private final PossessionPlugin plugin;

    private final ConcurrentLinkedQueue<PacketRecord> pendingPackets =
            new ConcurrentLinkedQueue<>();

    private final ConcurrentHashMap<UUID, PlayerInputState> inputStates =
            new ConcurrentHashMap<>();

    private final ConcurrentHashMap<UUID, PlayerLookState> lookStates =
            new ConcurrentHashMap<>();

    private final ConcurrentHashMap<UUID, Integer> attackCounts =
            new ConcurrentHashMap<>();

    private final AtomicBoolean closed = new AtomicBoolean(false);

    private BukkitTask processingTask;

    private static class PacketRecord {

        private final UUID playerId;
        private final String playerName;
        private final String packetName;
        private final PlayerInputState inputState;
        private final PlayerLookState lookState;
        private final String packetData;
        private final boolean attacking;

        private PacketRecord(
                UUID playerId,
                String playerName,
                String packetName,
                PlayerInputState inputState,
                PlayerLookState lookState,
                String packetData,
                boolean attacking
        ) {
            this.playerId = playerId;
            this.playerName = playerName;
            this.packetName = packetName;
            this.inputState = inputState;
            this.lookState = lookState;
            this.packetData = packetData;
            this.attacking = attacking;
        }
    }

    public NetworkInputProbe(PossessionPlugin plugin) {
        this.plugin = plugin;

        Bukkit.getPluginManager().registerEvents(this, plugin);

        processingTask = Bukkit.getScheduler().runTaskTimer(
                plugin,
                this::processPendingPackets,
                1L,
                1L
        );

        for (Player player : Bukkit.getOnlinePlayers()) {
            scheduleInstall(player);
        }
    }

    public PlayerInputState getInputState(Player player) {
        if (player == null || !plugin.isPossessing(player)) {
            return PlayerInputState.empty();
        }

        return inputStates.getOrDefault(
                player.getUniqueId(),
                PlayerInputState.empty()
        );
    }

    public PlayerLookState getLookState(Player player) {
        if (player == null || !plugin.isPossessing(player)) {
            return PlayerLookState.empty();
        }

        return lookStates.getOrDefault(
                player.getUniqueId(),
                new PlayerLookState(
                        player.getLocation().getYaw(),
                        player.getLocation().getPitch()
                )
        );
    }

    public boolean consumeAttack(Player player) {
        if (player == null || !plugin.isPossessing(player)) {
            return false;
        }

        UUID playerId = player.getUniqueId();

        Integer count = attackCounts.get(playerId);

        if (count == null || count <= 0) {
            return false;
        }

        attackCounts.computeIfPresent(playerId, (id, oldCount) ->
                oldCount <= 1 ? null : oldCount - 1
        );

        return true;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        scheduleInstall(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();

        inputStates.remove(playerId);
        lookStates.remove(playerId);
        attackCounts.remove(playerId);

        pendingPackets.removeIf(
                record -> record.playerId.equals(playerId)
        );
    }

    private void processPendingPackets() {
        if (closed.get()) {
            return;
        }

        PacketRecord record;

        while ((record = pendingPackets.poll()) != null) {

            Player player = Bukkit.getPlayer(record.playerId);

            if (player == null || !player.isOnline()) {
                continue;
            }

            if (!plugin.isPossessing(player)) {
                inputStates.remove(record.playerId);
                lookStates.remove(record.playerId);
                attackCounts.remove(record.playerId);
                continue;
            }

            if (record.lookState != null) {
                lookStates.put(record.playerId, record.lookState);
            }

            if (record.inputState != null) {
                inputStates.put(record.playerId, record.inputState);
            }

            if (record.packetName.contains("PlayerCommand")) {
                processSprintCommand(record);
            }

            if (record.attacking) {
                attackCounts.merge(
                        record.playerId,
                        1,
                        (oldCount, newCount) ->
                                Math.min(oldCount + newCount, 4)
                );
            }
        }
    }

    private void processSprintCommand(PacketRecord record) {
        String action = record.packetData.toUpperCase();

        if (action.contains("START_SPRINTING")) {
            updateSprintState(record.playerId, true);
        } else if (action.contains("STOP_SPRINTING")) {
            updateSprintState(record.playerId, false);
        }
    }

    private void updateSprintState(
            UUID playerId,
            boolean sprinting
    ) {
        inputStates.compute(playerId, (id, previous) -> {

            PlayerInputState oldState = previous == null
                    ? PlayerInputState.empty()
                    : previous;

            return new PlayerInputState(
                    oldState.sideways(),
                    oldState.forward(),
                    oldState.jumping(),
                    oldState.sneaking(),
                    sprinting
            );
        });
    }

    private void scheduleInstall(Player player) {
        scheduleInstall(player, 20);
    }

    private void scheduleInstall(Player player, int retriesLeft) {
        if (closed.get() || player == null) {
            return;
        }

        Bukkit.getScheduler().runTaskLater(
                plugin,
                () -> {
                    if (closed.get()
                            || !player.isOnline()) {
                        return;
                    }

                    install(player, retriesLeft);
                },
                retriesLeft == 20 ? 2L : 10L
        );
    }

    private void install(Player player, int retriesLeft) {
        if (closed.get() || !player.isOnline()) {
            return;
        }

        try {
            Channel channel = findChannel(player);

            if (channel == null || !channel.isOpen()) {

                if (retriesLeft > 0) {
                    scheduleInstall(player, retriesLeft - 1);
                } else {
                    plugin.getLogger().warning(
                            "[InputProbe] Could not find an open channel for "
                                    + player.getName()
                    );
                }

                return;
            }

            UUID playerId = player.getUniqueId();
            String playerName = player.getName();

            channel.eventLoop().execute(() -> {

                if (closed.get()) {
                    return;
                }

                if (!channel.isActive()) {
                    if (retriesLeft > 0) {
                        scheduleInstall(player, retriesLeft - 1);
                    }
                    return;
                }

                if (channel.pipeline().get(HANDLER_NAME) != null) {
                    return;
                }

                if (channel.pipeline().get("packet_handler") == null) {
                    if (retriesLeft > 0) {
                        scheduleInstall(player, retriesLeft - 1);
                    } else {
                        plugin.getLogger().warning(
                                "[InputProbe] packet_handler not found for "
                                        + playerName
                        );
                    }
                    return;
                }

                try {
                    channel.pipeline().addBefore(
                            "packet_handler",
                            HANDLER_NAME,
                            new ChannelInboundHandlerAdapter() {

                                @Override
                                public void channelRead(
                                        ChannelHandlerContext ctx,
                                        Object msg
                                ) throws Exception {

                                    try {
                                        if (!closed.get()) {
                                            capturePacket(
                                                    playerId,
                                                    playerName,
                                                    msg
                                            );
                                        }
                                    } catch (Throwable error) {
                                        plugin.getLogger().warning(
                                                "[InputProbe] Packet parsing failed: "
                                                        + error.getClass().getSimpleName()
                                        );
                                    } finally {
                                        ctx.fireChannelRead(msg);
                                    }
                                }
                            }
                    );

                    plugin.getLogger().info(
                            "[InputProbe] Listening to " + playerName
                    );

                } catch (Exception e) {
                    plugin.getLogger().warning(
                            "[InputProbe] Install failed for "
                                    + playerName + ": " + e.getMessage()
                    );

                    if (retriesLeft > 0) {
                        scheduleInstall(player, retriesLeft - 1);
                    }
                }
            });

        } catch (Exception e) {
            plugin.getLogger().warning(
                    "[InputProbe] Channel lookup failed for "
                            + player.getName() + ": " + e.getMessage()
            );

            if (retriesLeft > 0) {
                scheduleInstall(player, retriesLeft - 1);
            }
        }
    }

    private void capturePacket(
            UUID playerId,
            String playerName,
            Object packet
    ) {
        String packetName = getPacketHierarchy(packet.getClass());

        PlayerInputState inputState = null;
        PlayerLookState lookState = null;
        String packetData = "";
        boolean attacking = false;

        if (packetName.contains("PlayerInput")) {
            inputState = parseInputPacket(packet);

        } else if (packetName.contains("MovePlayer")) {
            lookState = parseLookPacket(packet);

        } else if (packetName.contains("PlayerCommand")) {
            Object action = readMember(
                    packet,
                    "getAction",
                    "action"
            );

            packetData = action == null
                    ? packet.toString()
                    : action.toString();

        } else if (packetName.contains("Interact")) {
            Object action = readMember(
                    packet,
                    "getAction",
                    "action"
            );

            if (action != null) {
                String actionName =
                        action.getClass().getSimpleName();

                String actionText =
                        actionName + " " + action;

                attacking = actionText
                        .toUpperCase()
                        .contains("ATTACK");
            }
        } else {
            return;
        }

        if (inputState == null
                && lookState == null
                && !attacking
                && !packetName.contains("PlayerCommand")) {
            return;
        }

        pendingPackets.offer(
                new PacketRecord(
                        playerId,
                        playerName,
                        packetName,
                        inputState,
                        lookState,
                        packetData,
                        attacking
                )
        );
    }

    private String getPacketHierarchy(Class<?> type) {
        StringBuilder result = new StringBuilder();

        while (type != null && type != Object.class) {
            result.append(type.getSimpleName()).append(" ");
            type = type.getSuperclass();
        }

        return result.toString();
    }

    private PlayerInputState parseInputPacket(Object packet) {
        Object input = readMember(
                packet,
                "input",
                "getInput"
        );

        if (input == null) {
            return null;
        }

        boolean forward = readBoolean(
                input, "forward", "isForward"
        );

        boolean backward = readBoolean(
                input, "backward", "isBackward"
        );

        boolean left = readBoolean(
                input, "left", "isLeft"
        );

        boolean right = readBoolean(
                input, "right", "isRight"
        );

        boolean jumping = readBoolean(
                input, "jump", "jumping", "isJumping"
        );

        boolean sneaking = readBoolean(
                input, "shift", "sneaking", "isShiftKeyDown"
        );

        boolean sprinting = readBoolean(
                input, "sprint", "sprinting", "isSprinting"
        );

        float sideways =
                (right ? 1.0f : 0.0f)
                        - (left ? 1.0f : 0.0f);

        float forwardValue =
                (forward ? 1.0f : 0.0f)
                        - (backward ? 1.0f : 0.0f);

        return new PlayerInputState(
                sideways,
                forwardValue,
                jumping,
                sneaking,
                sprinting
        );
    }

    private PlayerLookState parseLookPacket(Object packet) {
        Object yaw = readMember(
                packet,
                "getYRot",
                "yRot"
        );

        Object pitch = readMember(
                packet,
                "getXRot",
                "xRot"
        );

        if (!(yaw instanceof Number)
                || !(pitch instanceof Number)) {
            return null;
        }

        return new PlayerLookState(
                ((Number) yaw).floatValue(),
                ((Number) pitch).floatValue()
        );
    }

    private boolean readBoolean(
            Object owner,
            String... names
    ) {
        Object value = readMember(owner, names);

        return value instanceof Boolean
                && (Boolean) value;
    }

    private Object readMember(
            Object owner,
            String... names
    ) {
        if (owner == null) {
            return null;
        }

        for (String name : names) {

            Class<?> type = owner.getClass();

            while (type != null && type != Object.class) {

                try {
                    Method method = type.getDeclaredMethod(name);

                    if (method.trySetAccessible()) {
                        return method.invoke(owner);
                    }
                } catch (Exception ignored) {
                }

                type = type.getSuperclass();
            }

            type = owner.getClass();

            while (type != null && type != Object.class) {

                try {
                    Field field = type.getDeclaredField(name);

                    if (!Modifier.isStatic(field.getModifiers())
                            && field.trySetAccessible()) {
                        return field.get(owner);
                    }

                } catch (Exception ignored) {
                }

                type = type.getSuperclass();
            }
        }

        return null;
    }

    /*
     * Find the player's Netty channel.
     *
     * The connection field may itself already be a Connection object.
     * We first try the known Minecraft connection structure, then use
     * a limited object traversal as a fallback.
     */
    private Channel findChannel(Player player) throws Exception {

        Object handle = player.getClass()
                .getMethod("getHandle")
                .invoke(player);

        if (handle == null) {
            return null;
        }

        Object packetListener = findObjectByTypeName(
                handle,
                "ServerGamePacketListenerImpl"
        );

        if (packetListener == null) {
            packetListener = findFieldValue(
                    handle,
                    "connection"
            );
        }

        if (packetListener != null) {
            Channel channel = findChannelDeep(packetListener);

            if (channel != null) {
                return channel;
            }

            Object connection = findObjectByTypeName(
                    packetListener,
                    "Connection"
            );

            if (connection == null
                    && packetListener.getClass()
                    .getSimpleName()
                    .contains("Connection")) {
                connection = packetListener;
            }

            if (connection == null) {
                connection = findFieldValue(
                        packetListener,
                        "connection"
                );
            }

            if (connection != null) {
                channel = findChannelDeep(connection);

                if (channel != null) {
                    return channel;
                }
            }
        }

        // Final fallback: search the Minecraft player object graph.
        return findChannelDeep(handle);
    }

    /*
     * Searches a limited number of Minecraft network objects.
     * It does not recursively inspect arbitrary Bukkit or Java objects.
     */
    private Channel findChannelDeep(Object owner) {

        if (owner == null) {
            return null;
        }

        Queue<Object> queue = new ArrayDeque<>();

        Set<Object> visited = Collections.newSetFromMap(
                new IdentityHashMap<>()
        );

        queue.offer(owner);

        int inspected = 0;
        final int MAX_OBJECTS = 100;

        while (!queue.isEmpty() && inspected < MAX_OBJECTS) {

            Object current = queue.poll();

            if (current == null || !visited.add(current)) {
                continue;
            }

            inspected++;

            if (current instanceof Channel) {
                return (Channel) current;
            }

            for (Field field : getAllFields(current.getClass())) {

                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }

                Class<?> fieldType = field.getType();

                // First look for a direct Netty Channel field.
                if (Channel.class.isAssignableFrom(fieldType)) {

                    try {
                        if (field.trySetAccessible()) {
                            Object value = field.get(current);

                            if (value instanceof Channel) {
                                return (Channel) value;
                            }
                        }
                    } catch (Exception ignored) {
                    }

                    continue;
                }

                // Only traverse Minecraft objects.
                if (!isMinecraftClass(fieldType)) {
                    continue;
                }

                try {
                    if (!field.trySetAccessible()) {
                        continue;
                    }

                    Object value = field.get(current);

                    if (value == null) {
                        continue;
                    }

                    if (value instanceof Channel) {
                        return (Channel) value;
                    }

                    if (isMinecraftClass(value.getClass())
                            && !visited.contains(value)) {
                        queue.offer(value);
                    }

                } catch (Exception ignored) {
                }
            }
        }

        return null;
    }

    private boolean isMinecraftClass(Class<?> type) {
        if (type == null || type.isPrimitive() || type.isEnum()) {
            return false;
        }

        Package objectPackage = type.getPackage();

        if (objectPackage == null) {
            return false;
        }

        return objectPackage.getName().startsWith("net.minecraft");
    }

    private Object findObjectByTypeName(
            Object owner,
            String simpleName
    ) {
        if (owner == null) {
            return null;
        }

        for (Field field : getAllFields(owner.getClass())) {
            if (field.getType().getSimpleName()
                    .equals(simpleName)) {

                try {
                    if (field.trySetAccessible()) {
                        return field.get(owner);
                    }
                } catch (Exception ignored) {
                }
            }
        }

        return null;
    }

    private Object findFieldValue(
            Object owner,
            String name
    ) {
        if (owner == null) {
            return null;
        }

        for (Field field : getAllFields(owner.getClass())) {
            if (field.getName().equals(name)) {

                try {
                    if (field.trySetAccessible()) {
                        return field.get(owner);
                    }
                } catch (Exception ignored) {
                }
            }
        }

        return null;
    }

    private Object findObjectByType(
            Object owner,
            Class<?> targetType
    ) {
        if (owner == null) {
            return null;
        }

        for (Field field : getAllFields(owner.getClass())) {
            if (targetType.isAssignableFrom(field.getType())) {

                try {
                    if (field.trySetAccessible()) {
                        return field.get(owner);
                    }
                } catch (Exception ignored) {
                }
            }
        }

        return null;
    }

    private Set<Field> getAllFields(Class<?> type) {
        Set<Field> fields = new HashSet<>();

        while (type != null && type != Object.class) {
            for (Field field : type.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) {
                    fields.add(field);
                }
            }

            type = type.getSuperclass();
        }

        return fields;
    }

    public void shutdown() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }

        HandlerList.unregisterAll(this);

        if (processingTask != null) {
            processingTask.cancel();
            processingTask = null;
        }

        for (Player player : Bukkit.getOnlinePlayers()) {
            try {
                Channel channel = findChannel(player);

                if (channel != null && channel.isOpen()) {
                    channel.eventLoop().execute(() -> {
                        if (channel.pipeline().get(HANDLER_NAME) != null) {
                            channel.pipeline().remove(HANDLER_NAME);
                        }
                    });
                }
            } catch (Exception e) {
                plugin.getLogger().warning(
                        "[InputProbe] Could not remove handler for "
                                + player.getName()
                );
            }
        }

        pendingPackets.clear();
        inputStates.clear();
        lookStates.clear();
        attackCounts.clear();
    }
}
