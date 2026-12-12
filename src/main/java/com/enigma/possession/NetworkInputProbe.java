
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

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public class NetworkInputProbe implements Listener {

    private static final String HANDLER_NAME = "possession_input_probe";

    private final PossessionPlugin plugin;

    private final Set<String> detectedPackets =
            ConcurrentHashMap.newKeySet();

    private final AtomicBoolean closed = new AtomicBoolean(false);

    public NetworkInputProbe(PossessionPlugin plugin) {
        this.plugin = plugin;

        Bukkit.getPluginManager().registerEvents(this, plugin);

        for (Player player : Bukkit.getOnlinePlayers()) {
            scheduleInstall(player);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        scheduleInstall(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        String prefix = event.getPlayer().getUniqueId().toString();

        detectedPackets.removeIf(key -> key.startsWith(prefix));
    }

    public void shutdown() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }

        HandlerList.unregisterAll(this);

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

        detectedPackets.clear();
    }

    private void scheduleInstall(Player player) {
        if (closed.get()) {
            return;
        }

        plugin.getServer().getScheduler().runTaskLater(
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

                                    String packetName =
                                            msg.getClass().getSimpleName();

                                    if (packetName.contains("PlayerInput")
                                            || packetName.contains("MovePlayer")) {

                                        String key = playerId
                                                + ":" + packetName;

                                        if (detectedPackets.add(key)) {
                                            plugin.getLogger().info(
                                                    "[InputProbe] "
                                                            + playerName
                                                            + " -> "
                                                            + packetName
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
