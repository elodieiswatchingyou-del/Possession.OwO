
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

    private final ConcurrentHashMap<UUID, Long> lastAttackPacketTimes =
            new ConcurrentHashMap<>();

    private final ConcurrentHashMap<UUID, Long> lastUsePacketTimes =
            new ConcurrentHashMap<>();

    private final Set<UUID> listeningPlayers =
            ConcurrentHashMap.newKeySet();

    private static final long ATTACK_PACKET_DEBOUNCE_NANOS =
            100_000_000L;

    private static final long USE_SWING_SUPPRESSION_NANOS =
            75_000_000L;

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

    public boolean isListening(Player player) {
        return player != null
                && listeningPlayers.contains(player.getUniqueId());
    }

    public void resetForPossession(Player player) {
        if (player == null) {
            return;
        }

        UUID playerId = player.getUniqueId();

        // Discard packets captured before this possession started.
        pendingPackets.removeIf(
                record -> record.playerId.equals(playerId)
        );

        inputStates.remove(playerId);
        lookStates.put(
                playerId,
                new PlayerLookState(
                        player.getLocation().getYaw(),
                        player.getLocation().getPitch()
                )
        );
        attackCounts.remove(playerId);
        lastAttackPacketTimes.remove(playerId);
        lastUsePacketTimes.remove(playerId);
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
        lastInputUpdateTimes.remove(playerId);
        lookStates.remove(playerId);
        attackCounts.remove(playerId);
        lastAttackPacketTimes.remove(playerId);
        lastUsePacketTimes.remove(playerId);
        listeningPlayers.remove(playerId);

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
                PlayerInputState previous = inputStates.getOrDefault(
                        record.playerId,
                        PlayerInputState.empty()
                );

                // PlayerInput packets do not carry sprint state in 1.21.1.
                // Preserve the separate PlayerCommand sprint state.
                inputStates.put(
                        record.playerId,
                        new PlayerInputState(
                                record.inputState.sideways(),
                                record.inputState.forward(),
                                record.inputState.jumping(),
                                record.inputState.sneaking(),
                                previous.sprinting()
                        )
                );
            }

            if (record.packetName.contains("PlayerCommand")) {
                processSprintCommand(record);
            }

            if (record.attacking) {
                // One pending click is enough; never build an attack backlog.
                attackCounts.put(record.playerId, 1);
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
                    listeningPlayers.add(playerId);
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

                    listeningPlayers.add(playerId);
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
            inputState = parseInputPacket(packet, playerId);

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
        } else if (packetName.contains("UseItem")) {
            /*
             * Right-click item/block use can be followed by a swing packet.
             * Remember the use packet so that its animation is not treated
             * as a left-click attack.
             */
            lastUsePacketTimes.put(playerId, System.nanoTime());
            return;

        } else if (packetName.contains("Swing")) {
            /*
             * A left click against air may send only ServerboundSwingPacket,
             * without an Interact packet. Count it as an attack input too.
             * Ignore swings immediately following a right-click use packet.
             */
            Long lastUse = lastUsePacketTimes.get(playerId);
            long now = System.nanoTime();

            if (lastUse != null
                    && now - lastUse < USE_SWING_SUPPRESSION_NANOS) {
                return;
            }

            attacking = true;
        } else {
            return;
        }

        if (inputState == null
                && lookState == null
                && !attacking
                && !packetName.contains("PlayerCommand")) {
            return;
        }

        if (attacking) {
            long now = System.nanoTime();
            Long previous = lastAttackPacketTimes.put(playerId, now);

            // Entity-attack and swing packets can represent the same click.
            // Collapse them into one input event.
            if (previous != null
                    && now - previous < ATTACK_PACKET_DEBOUNCE_NANOS) {
                return;
            }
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

    private PlayerInputState parseInputPacket(
            Object packet,
            UUID playerId
    ) {
        /*
         * Minecraft 1.21.1 ServerboundPlayerInputPacket does NOT contain
         * a nested Input record. It carries xxa/zza floats plus jump/sneak
         * booleans. xxa is positive for A/left and negative for D/right.
         */
        Object sidewaysValue = readMember(
                packet,
                "getXxa",
                "xxa"
        );
        Object forwardValue = readMember(
                packet,
                "getZza",
                "zza"
        );

        if (sidewaysValue instanceof Number
                && forwardValue instanceof Number) {
            PlayerInputState previous = inputStates.getOrDefault(
                    playerId,
                    PlayerInputState.empty()
            );

            return new PlayerInputState(
                    -((Number) sidewaysValue).floatValue(),
                    ((Number) forwardValue).floatValue(),
                    readBoolean(packet, "isJumping"),
                    readBoolean(packet, "isShiftKeyDown"),
                    previous.sprinting()
            );
        }

        // Compatibility fallback for packet variants exposing Input directly.
        Object input = readMember(packet, "input", "getInput");
        if (input == null) {
            return null;
        }

        boolean forward = readBoolean(input, "forward", "isForward");
        boolean backward = readBoolean(input, "backward", "isBackward");
        boolean left = readBoolean(input, "left", "isLeft");
        boolean right = readBoolean(input, "right", "isRight");
        boolean jumping = readBoolean(input, "jump", "jumping", "isJumping");
        boolean sneaking = readBoolean(
                input, "shift", "sneaking", "isShiftKeyDown"
        );

        PlayerInputState previous = inputStates.getOrDefault(
                playerId,
                PlayerInputState.empty()
        );

        return new PlayerInputState(
                (right ? 1.0f : 0.0f) - (left ? 1.0f : 0.0f),
                (forward ? 1.0f : 0.0f) - (backward ? 1.0f : 0.0f),
                jumping,
                sneaking,
                previous.sprinting()
        );
    }

    private PlayerLookState parseLookPacket(Object packet) {
        /*
         * ServerboundMovePlayerPacket has position-only variants as well as
         * rotation variants. Do not interpret the default yaw/pitch values
         * of a position-only packet as the player's actual camera direction.
         */
        Object hasRotation = readMember(
                packet,
                "hasRotation",
                "hasRot"
        );

        if (hasRotation instanceof Boolean
                && !((Boolean) hasRotation)) {
            return null;
        }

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
     * Resolve the live Netty channel from Bukkit's CraftPlayer handle.
     *
     * Minecraft 1.21.1 normally uses:
     * CraftPlayer -> ServerPlayer.connection
     *              -> ServerGamePacketListenerImpl.connection
     *              -> Connection.channel
     *
     * Youer may subclass or wrap these objects, so this resolver checks
     * inherited fields, channel accessors, and connection-named wrappers.
     */
    private Channel findChannel(Player player) {
        if (player == null) {
            return null;
        }

        Object handle = invokeHandle(player);
        if (handle == null) {
            plugin.getLogger().fine(
                    "[InputProbe] Could not resolve server handle for "
                            + player.getName()
            );
            return null;
        }

        Channel channel = findChannelDeep(handle);
        if (channel != null && channel.isOpen() && channel.isActive()) {
            return channel;
        }

        return null;
    }

    private Object invokeHandle(Player player) {
        Class<?> type = player.getClass();

        while (type != null && type != Object.class) {
            try {
                Method method = type.getDeclaredMethod("getHandle");
                if (method.trySetAccessible()) {
                    Object handle = method.invoke(player);
                    if (handle != null) {
                        return handle;
                    }
                }
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable error) {
                plugin.getLogger().fine(
                        "[InputProbe] getHandle reflection failed: "
                                + error.getClass().getSimpleName()
                );
            }
            type = type.getSuperclass();
        }

        try {
            Method method = player.getClass().getMethod("getHandle");
            return method.invoke(player);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /*
     * Searches a bounded connection object graph. Unlike the previous
     * implementation, it also follows non-Minecraft wrapper classes when
     * the field name or runtime type identifies a network connection.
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
        final int MAX_OBJECTS = 500;

        while (!queue.isEmpty() && inspected < MAX_OBJECTS) {
            Object current = queue.poll();

            if (current == null || !visited.add(current)) {
                continue;
            }

            inspected++;

            if (current instanceof Channel channel) {
                if (channel.isOpen() && channel.isActive()) {
                    return channel;
                }
                continue;
            }

            Channel accessorChannel = invokeChannelAccessor(current);
            if (accessorChannel != null
                    && accessorChannel.isOpen()
                    && accessorChannel.isActive()) {
                return accessorChannel;
            }

            for (Field field : getAllFields(current.getClass())) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }

                Class<?> fieldType = field.getType();
                if (fieldType.isPrimitive() || fieldType.isEnum()) {
                    continue;
                }

                try {
                    if (!field.trySetAccessible()) {
                        continue;
                    }

                    Object value = field.get(current);
                    if (value == null || value == current) {
                        continue;
                    }

                    if (value instanceof Channel channel) {
                        if (channel.isOpen() && channel.isActive()) {
                            return channel;
                        }
                        continue;
                    }

                    String fieldName = field.getName().toLowerCase();
                    String declaredType = fieldType.getName().toLowerCase();
                    String runtimeType =
                            value.getClass().getName().toLowerCase();

                    boolean connectionNamed =
                            fieldName.contains("connection")
                                    || fieldName.contains("channel")
                                    || fieldName.contains("listener")
                                    || fieldName.contains("network");

                    boolean networkObject =
                            declaredType.startsWith("net.minecraft.")
                                    || declaredType.startsWith("io.netty.")
                                    || declaredType.contains("connection")
                                    || declaredType.contains("packetlistener")
                                    || runtimeType.startsWith("net.minecraft.")
                                    || runtimeType.startsWith("io.netty.")
                                    || runtimeType.contains("connection")
                                    || runtimeType.contains("packetlistener");

                    if ((connectionNamed || networkObject)
                            && !visited.contains(value)) {
                        queue.offer(value);
                    }
                } catch (Throwable ignored) {
                    // Some server implementation fields are inaccessible.
                }
            }
        }

        return null;
    }

    /*
     * Some server builds expose the channel through getChannel()/channel()
     * rather than a field. Only methods explicitly returning Netty Channel
     * and named as channel accessors are considered.
     */
    private Channel invokeChannelAccessor(Object owner) {
        if (owner == null) {
            return null;
        }

        Class<?> type = owner.getClass();

        while (type != null && type != Object.class) {
            for (Method method : type.getDeclaredMethods()) {
                if (method.getParameterCount() != 0
                        || !Channel.class.isAssignableFrom(
                                method.getReturnType())) {
                    continue;
                }

                String name = method.getName().toLowerCase();
                if (!name.contains("channel")) {
                    continue;
                }

                try {
                    if (!method.trySetAccessible()) {
                        continue;
                    }

                    Object result = method.invoke(owner);
                    if (result instanceof Channel channel) {
                        return channel;
                    }
                } catch (Throwable ignored) {
                }
            }

            type = type.getSuperclass();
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
        lastAttackPacketTimes.clear();
        lastUsePacketTimes.clear();
        listeningPlayers.clear();
    }
}
