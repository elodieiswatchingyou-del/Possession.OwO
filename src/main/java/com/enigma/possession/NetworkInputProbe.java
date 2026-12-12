
package com.enigma.possession;

import io.netty.channel.Channel;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelHandlerContext;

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
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

public class NetworkInputProbe implements Listener {

    private static final String HANDLER_NAME = "possession_input_probe";

    private final PossessionPlugin plugin;

    private final Set<String> detectedPackets =
            ConcurrentHashMap.newKeySet();

    private final ConcurrentLinkedQueue<PacketRecord> pendingPackets =
            new ConcurrentLinkedQueue<>();

    private final ConcurrentHashMap<UUID, PlayerInputState> inputStates =
            new ConcurrentHashMap<>();

    private final ConcurrentHashMap<UUID, PlayerLookState> lookStates =
            new ConcurrentHashMap<>();

    // 已经被主线程确认的攻击请求数量
    private final ConcurrentHashMap<UUID, Integer> attackCounts =
            new ConcurrentHashMap<>();

    // 已经被主线程确认的右键交互请求数量
    private final ConcurrentHashMap<UUID, Integer> interactionCounts =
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
        private final boolean interacting;

        private PacketRecord(
                UUID playerId,
                String playerName,
                String packetName,
                PlayerInputState inputState,
                PlayerLookState lookState,
                String packetData,
                boolean attacking,
                boolean interacting
        ) {
            this.playerId = playerId;
            this.playerName = playerName;
            this.packetName = packetName;
            this.inputState = inputState;
            this.lookState = lookState;
            this.packetData = packetData;
            this.attacking = attacking;
            this.interacting = interacting;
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
                PlayerLookState.empty()
        );
    }

    /**
     * 获取一次攻击请求。
     */
    public boolean consumeAttack(Player player) {
        if (player == null || !plugin.isPossessing(player)) {
            return false;
        }

        UUID playerId = player.getUniqueId();
        AtomicBoolean consumed = new AtomicBoolean(false);

        attackCounts.computeIfPresent(playerId, (id, count) -> {
            if (count > 0) {
                consumed.set(true);

                int remaining = count - 1;
                return remaining > 0 ? remaining : null;
            }

            return null;
        });

        return consumed.get();
    }

    /**
     * 获取一次右键交互请求。
     */
    public boolean consumeInteraction(Player player) {
        if (player == null || !plugin.isPossessing(player)) {
            return false;
        }

        UUID playerId = player.getUniqueId();
        AtomicBoolean consumed = new AtomicBoolean(false);

        interactionCounts.computeIfPresent(playerId, (id, count) -> {
            if (count > 0) {
                consumed.set(true);

                int remaining = count - 1;
                return remaining > 0 ? remaining : null;
            }

            return null;
        });

        return consumed.get();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        scheduleInstall(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();

        detectedPackets.removeIf(
                key -> key.startsWith(playerId.toString())
        );

        inputStates.remove(playerId);
        lookStates.remove(playerId);
        attackCounts.remove(playerId);
        interactionCounts.remove(playerId);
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
                interactionCounts.remove(record.playerId);
                continue;
            }

            if (record.lookState != null) {
                lookStates.put(
                        record.playerId,
                        record.lookState
                );
            }

            if (record.inputState != null) {
                PlayerInputState previous = inputStates.put(
                        record.playerId,
                        record.inputState
                );

                if (!record.inputState.equals(previous)) {
                    plugin.getLogger().info(
                            "[InputProbe] " + record.playerName
                                    + " input: " + record.inputState
                    );
                }
            }

            if (record.attacking) {
                attackCounts.merge(
                        record.playerId,
                        1,
                        Integer::sum
                );
            }

            if (record.interacting) {
                interactionCounts.merge(
                        record.playerId,
                        1,
                        Integer::sum
                );
            }

            if (record.packetName.contains("PlayerCommand")) {
                processSprintCommand(record);
            }

            if (record.inputState == null
                    && record.lookState == null
                    && !record.attacking
                    && !record.interacting
                    && !record.packetName.contains("PlayerCommand")) {

                String key = record.playerId + ":" + record.packetName;

                if (detectedPackets.add(key)) {
                    plugin.getLogger().info(
                            "[InputProbe] " + record.playerName
                                    + " -> " + record.packetName
                    );
                }
            }
        }
    }

    private void processSprintCommand(PacketRecord record) {
        String action = record.packetData.toUpperCase();

        if (action.contains("START_SPRINTING")) {
            updateSprintState(record, true);
        }

        else if (action.contains("STOP_SPRINTING")) {
            updateSprintState(record, false);
        }
    }

    private void updateSprintState(
            PacketRecord record,
            boolean sprinting
    ) {
        inputStates.compute(record.playerId, (id, previous) -> {
            PlayerInputState oldState = previous == null
                    ? PlayerInputState.empty()
                    : previous;

            PlayerInputState newState = new PlayerInputState(
                    oldState.sideways(),
                    oldState.forward(),
                    oldState.jumping(),
                    oldState.sneaking(),
                    sprinting
            );

            if (oldState.sprinting() != sprinting) {
                plugin.getLogger().info(
                        "[InputProbe] " + record.playerName
                                + " sprint: " + sprinting
                );
            }

            return newState;
        });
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
                        "[InputProbe] Failed to remove listener for "
                                + player.getName()
                );
            }
        }

        pendingPackets.clear();
        detectedPackets.clear();
        inputStates.clear();
        lookStates.clear();
        attackCounts.clear();
        interactionCounts.clear();
    }

    private void scheduleInstall(Player player) {
        if (closed.get()) {
            return;
        }

        Bukkit.getScheduler().runTaskLater(
                plugin,
                () -> {
                    if (!closed.get()) {
                        install(player);
                    }
                },
                2L
        );
    }

    private void install(Player player) {
        if (closed.get() || !player.isOnline()) {
            return;
        }

        try {
            Channel channel = findChannel(player);

            if (channel == null || !channel.isOpen()) {
                plugin.getLogger().warning(
                        "[InputProbe] Could not find active channel for "
                                + player.getName()
                );
                return;
            }

            UUID playerId = player.getUniqueId();
            String playerName = player.getName();

            channel.eventLoop().execute(() -> {
                if (closed.get() || !channel.isActive()) {
                    return;
                }

                if (channel.pipeline().get(HANDLER_NAME) != null) {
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

                                    if (!closed.get()) {
                                        String packetName =
                                                msg.getClass().getSimpleName();

                                        if (packetName.contains("PlayerInput")
                                                || packetName.contains("MovePlayer")
                                                || packetName.contains("PlayerCommand")
                                                || packetName.contains("Interact")) {

                                            PlayerInputState state = null;
                                            PlayerLookState lookState = null;
                                            String packetData = "";
                                            boolean attacking = false;
                                            boolean interacting = false;

                                            if (packetName.contains("PlayerInput")) {
                                                state = parseInputPacket(msg);
                                            }

                                            else if (packetName.contains("MovePlayer")) {
                                                lookState = parseLookPacket(msg);
                                            }

                                            else if (packetName.contains("PlayerCommand")) {
                                                Object action = readMember(
                                                        msg,
                                                        "getAction",
                                                        "action"
                                                );

                                                packetData = action == null
                                                        ? msg.toString()
                                                        : action.toString();
                                            }

                                            else if (packetName.contains("Interact")) {
                                                Object action = readMember(
                                                        msg,
                                                        "getAction",
                                                        "action"
                                                );

                                                if (action != null) {
                                                    String actionName =
                                                            action.getClass()
                                                                    .getSimpleName();

                                                    packetData =
                                                            actionName + ": " + action;

                                                    String upperName =
                                                            actionName.toUpperCase();

                                                    attacking =
                                                            upperName.contains("ATTACK");

                                                    interacting =
                                                            upperName.contains("INTERACTION");
                                                }
                                            }

                                            pendingPackets.offer(
                                                    new PacketRecord(
                                                            playerId,
                                                            playerName,
                                                            packetName,
                                                            state,
                                                            lookState,
                                                            packetData,
                                                            attacking,
                                                            interacting
                                                    )
                                            );
                                        }
                                    }

                                    ctx.fireChannelRead(msg);
                                }
                            }
                    );

                    plugin.getLogger().info(
                            "[InputProbe] Listening to " + playerName
                    );

                } catch (Exception e) {
                    plugin.getLogger().warning(
                            "[InputProbe] Failed to install for "
                                    + playerName + ": " + e.getMessage()
                    );
                }
            });

        } catch (Exception e) {
            plugin.getLogger().warning(
                    "[InputProbe] Failed to find channel for "
                            + player.getName() + ": " + e.getMessage()
            );
        }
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

        boolean forward = readBoolean(input, "forward");
        boolean backward = readBoolean(input, "backward");
        boolean left = readBoolean(input, "left");
        boolean right = readBoolean(input, "right");

        boolean jumping = readBoolean(
                input,
                "jump",
                "jumping"
        );

        boolean sneaking = readBoolean(
                input,
                "shift",
                "sneaking"
        );

        boolean sprinting = readBoolean(
                input,
                "sprint",
                "sprinting"
        );

        float sideways = (right ? 1.0f : 0.0f)
                - (left ? 1.0f : 0.0f);

        float forwardValue = (forward ? 1.0f : 0.0f)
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
        Object yawValue = readMember(
                packet,
                "getYRot",
                "yRot"
        );

        Object pitchValue = readMember(
                packet,
                "getXRot",
                "xRot"
        );

        if (!(yawValue instanceof Number)
                || !(pitchValue instanceof Number)) {
            return null;
        }

        return new PlayerLookState(
                ((Number) yawValue).floatValue(),
                ((Number) pitchValue).floatValue()
        );
    }

    private boolean readBoolean(Object owner, String... names) {
        Object value = readMember(owner, names);

        return value instanceof Boolean && (Boolean) value;
    }

    private Object readMember(Object owner, String... names) {
        if (owner == null) {
            return null;
        }

        for (String name : names) {
            Class<?> type = owner.getClass();

            while (type != null && type != Object.class) {
                try {
                    Method method = type.getDeclaredMethod(name);
                    method.setAccessible(true);
                    return method.invoke(owner);
                } catch (Exception ignored) {
                }

                type = type.getSuperclass();
            }

            type = owner.getClass();

            while (type != null && type != Object.class) {
                try {
                    Field field = type.getDeclaredField(name);

                    if (Modifier.isStatic(field.getModifiers())) {
                        type = type.getSuperclass();
                        continue;
                    }

                    field.setAccessible(true);
                    return field.get(owner);

                } catch (Exception ignored) {
                }

                type = type.getSuperclass();
            }
        }

        return null;
    }

    private Channel findChannel(Player player) throws Exception {
        Object handle = player.getClass()
                .getMethod("getHandle")
                .invoke(player);

        Object packetListener = findObjectByTypeName(
                handle, "ServerGamePacketListenerImpl"
        );

        if (packetListener == null) {
            packetListener = findFieldValue(handle, "connection");
        }

        if (packetListener == null) {
            return null;
        }

        Object connection = findObjectByTypeName(
                packetListener, "Connection"
        );

        if (connection == null) {
            connection = findFieldValue(packetListener, "connection");
        }

        if (connection == null) {
            return null;
        }

        Object channel = findObjectByType(connection, Channel.class);

        return channel instanceof Channel ? (Channel) channel : null;
    }

    private Object findObjectByTypeName(
            Object owner,
            String simpleName
    ) {
        if (owner == null) {
            return null;
        }

        for (Field field : getAllFields(owner.getClass())) {
            if (field.getType().getSimpleName().equals(simpleName)) {
                try {
                    field.setAccessible(true);
                    return field.get(owner);
                } catch (Exception ignored) {
                }
            }
        }

        return null;
    }

    private Object findFieldValue(Object owner, String name) {
        if (owner == null) {
            return null;
        }

        for (Field field : getAllFields(owner.getClass())) {
            if (field.getName().equals(name)) {
                try {
                    field.setAccessible(true);
                    return field.get(owner);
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
                    field.setAccessible(true);
                    return field.get(owner);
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
}

