package dev.lantern.tgbridgelinker;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.logging.Level;

public final class TgBridgeLinkerPlugin extends JavaPlugin implements TabCompleter {

    private final Map<String, PendingLink> pendingByCode = new ConcurrentHashMap<>();
    private final Map<Long, LinkRecord> linksByTgId = new ConcurrentHashMap<>();
    private final Map<UUID, Long> tgIdByUuid = new ConcurrentHashMap<>();
    private final Map<Long, Long> lastUnlinkedNoticeAt = new ConcurrentHashMap<>();

    private File linksFile;
    private YamlConfiguration linksConfig;
    private volatile boolean eventHooked = false;
    private volatile boolean commandHooked = false;
    private volatile boolean reloadHooked = false;
    private Consumer<Object> tgChatConsumer;
    private Consumer<Object> mcChatConsumer;
    private Consumer<Object> tgRawMessageConsumer;
    private Consumer<Object> reloadConsumer;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadLinks();
        hookTgBridge();
        // tgbridge may initialize later; retry a few times.
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            if (!eventHooked || !commandHooked) {
                hookTgBridge();
            }
        }, 40L, 100L);
        if (getCommand("tg") != null) getCommand("tg").setTabCompleter(this);
        getLogger().info("TgBridgeLinker enabled. Links: " + linksByTgId.size());
    }

    @Override
    public void onDisable() {
        unregisterTgHooks();
        saveLinks();
    }

    /* ------------------------- Commands ------------------------- */

    @Override
    public java.util.List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (!name.equals("tg") && !name.equals("tglink") && !name.equals("tglinkadmin")) return java.util.Collections.emptyList();
        if (args.length == 1) {
            java.util.List<String> base = new java.util.ArrayList<>();
            base.add("link");
            base.add("status");
            base.add("unlink");
            if (sender.hasPermission("tgbridgelinker.admin")) {
                base.add("reload");
                base.add("info");
            }
            String p = args[0].toLowerCase(Locale.ROOT);
            java.util.List<String> out = new java.util.ArrayList<>();
            for (String s : base) if (s.startsWith(p)) out.add(s);
            return out;
        }
        if (args.length == 2 && sender.hasPermission("tgbridgelinker.admin")) {
            String sub = args[0].toLowerCase(Locale.ROOT);
            if (sub.equals("info") || sub.equals("unlink")) {
                String p = args[1].toLowerCase(Locale.ROOT);
                java.util.List<String> out = new java.util.ArrayList<>();
                for (Player pl : Bukkit.getOnlinePlayers()) {
                    if (pl.getName().toLowerCase(Locale.ROOT).startsWith(p)) out.add(pl.getName());
                }
                return out;
            }
        }
        return java.util.Collections.emptyList();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (!name.equals("tg") && !name.equals("tglink") && !name.equals("tglinkadmin")) return false;

        // Support legacy /tglink and /tglinkadmin
        if (name.equals("tglinkadmin")) {
            return handleAdmin(sender, args);
        }
        if (name.equals("tglink")) {
            // /tglink status|unlink|link or just /tglink
            if (args.length == 0) return handleLink(sender);
            String sub = args[0].toLowerCase(Locale.ROOT);
            if (sub.equals("status")) return handleStatus(sender);
            if (sub.equals("unlink")) return handleUnlink(sender);
            if (sub.equals("link")) return handleLink(sender);
            return handleLink(sender);
        }

        // /tg ...
        if (args.length == 0) {
            sender.sendMessage(colorize("&#1E6E87› &#8FD3E8Использование: &#4DB8D9/tg link&#8FD3E8, &#4DB8D9/tg status&#8FD3E8, &#4DB8D9/tg unlink"));
            if (sender.hasPermission("tgbridgelinker.admin")) {
                sender.sendMessage(colorize("&#1E6E87› &#8FD3E8Админ: &#4DB8D9/tg reload&#8FD3E8, &#4DB8D9/tg info <ник|tgId>&#8FD3E8, &#4DB8D9/tg unlink <ник|tgId>"));
            }
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "link" -> { return handleLink(sender); }
            case "status" -> { return handleStatus(sender); }
            case "unlink" -> {
                if (args.length >= 2 && sender.hasPermission("tgbridgelinker.admin")) {
                    return handleAdminUnlink(sender, args[1]);
                }
                return handleUnlink(sender);
            }
            case "reload" -> { return handleAdminReload(sender); }
            case "info" -> {
                if (args.length < 2) {
                    sender.sendMessage(colorize("&#1E6E87› &#8FD3E8Использование: &#4DB8D9/tg info <ник|tgId|uuid>"));
                    return true;
                }
                return handleAdminInfo(sender, args[1]);
            }
            default -> {
                sender.sendMessage(colorize("&#1E6E87› &#8FD3E8Неизвестная команда. Используй &#4DB8D9/tg link&#8FD3E8."));
                return true;
            }
        }
    }

    private boolean handleLink(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(msg("only-player"));
            return true;
        }
        if (!player.hasPermission("tgbridgelinker.use")) {
            player.sendMessage(msg("no-permission"));
            return true;
        }
        cleanupExpiredCodes();
        Long existingTg = tgIdByUuid.get(player.getUniqueId());
        if (existingTg != null) {
            LinkRecord rec = linksByTgId.get(existingTg);
            if (rec != null) {
                player.sendMessage(msg("already-linked")
                        .replace("%tg_name%", safe(rec.tgName))
                        .replace("%tg_id%", String.valueOf(existingTg)));
                return true;
            }
        }
        String code = generateCode();
        long expiresAt = Instant.now().getEpochSecond() + getConfig().getLong("code-ttl-seconds", 600);
        pendingByCode.put(code, new PendingLink(player.getUniqueId(), player.getName(), expiresAt));
        long minutes = Math.max(1, (expiresAt - Instant.now().getEpochSecond()) / 60);
        player.sendMessage(msg("code-created")
                .replace("%code%", code)
                .replace("%minutes%", String.valueOf(minutes)));
        return true;
    }

    private boolean handleStatus(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(msg("only-player"));
            return true;
        }
        if (!sender.hasPermission("tgbridgelinker.use")) {
            sender.sendMessage(msg("no-permission"));
            return true;
        }
        Long tgId = tgIdByUuid.get(player.getUniqueId());
        LinkRecord rec = tgId == null ? null : linksByTgId.get(tgId);
        if (rec == null) {
            player.sendMessage(msg("status-not-linked"));
        } else {
            player.sendMessage(msg("status-linked")
                    .replace("%tg_name%", safe(rec.tgName))
                    .replace("%tg_id%", String.valueOf(rec.tgId)));
        }
        return true;
    }

    private boolean handleUnlink(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(msg("only-player"));
            return true;
        }
        if (!sender.hasPermission("tgbridgelinker.use")) {
            sender.sendMessage(msg("no-permission"));
            return true;
        }
        Long tgId = tgIdByUuid.remove(player.getUniqueId());
        if (tgId == null) {
            player.sendMessage(msg("not-linked"));
        } else {
            linksByTgId.remove(tgId);
            saveLinksAsync();
            player.sendMessage(msg("unlinked"));
        }
        return true;
    }

    private boolean handleAdminReload(CommandSender sender) {
        if (!sender.hasPermission("tgbridgelinker.admin")) {
            sender.sendMessage(msg("no-permission"));
            return true;
        }
        reloadConfig();
        loadLinks();
        sender.sendMessage(msg("reload"));
        return true;
    }

    private boolean handleAdminUnlink(CommandSender sender, String target) {
        if (!sender.hasPermission("tgbridgelinker.admin")) {
            sender.sendMessage(msg("no-permission"));
            return true;
        }
        LinkRecord rec = findRecord(target);
        if (rec == null) {
            sender.sendMessage(msg("admin-not-found").replace("%target%", target));
        } else {
            linksByTgId.remove(rec.tgId);
            tgIdByUuid.remove(rec.uuid);
            saveLinksAsync();
            sender.sendMessage(msg("admin-unlinked").replace("%target%", rec.lastKnownName));
        }
        return true;
    }

    private boolean handleAdminInfo(CommandSender sender, String target) {
        if (!sender.hasPermission("tgbridgelinker.admin")) {
            sender.sendMessage(msg("no-permission"));
            return true;
        }
        LinkRecord rec = findRecord(target);
        if (rec == null) {
            sender.sendMessage(msg("admin-not-found").replace("%target%", target));
        } else {
            sender.sendMessage(msg("admin-info")
                    .replace("%target%", target)
                    .replace("%tg_id%", String.valueOf(rec.tgId))
                    .replace("%tg_name%", safe(rec.tgName))
                    .replace("%uuid%", rec.uuid.toString())
                    .replace("%name%", safe(rec.lastKnownName)));
        }
        return true;
    }

    private boolean handleAdmin(CommandSender sender, String[] args) {
        if (args.length == 0) {
            return handleAdminReload(sender);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("reload")) return handleAdminReload(sender);
        if (sub.equals("info") && args.length >= 2) return handleAdminInfo(sender, args[1]);
        if (sub.equals("unlink") && args.length >= 2) return handleAdminUnlink(sender, args[1]);
        sender.sendMessage(colorize("&#1E6E87› &#8FD3E8Использование: &#4DB8D9/tg reload&#8FD3E8, &#4DB8D9/tg info <ник|tgId>&#8FD3E8, &#4DB8D9/tg unlink <ник|tgId>"));
        return true;
    }

    private void unregisterTgHooks() {
        try {
            if (tgChatConsumer != null) {
                Class<?> eventsClass = Class.forName("dev.vanutp.tgbridge.common.TgbridgeEvents");
                Object eventsInstance = eventsClass.getField("INSTANCE").get(null);
                Object handler = eventsClass.getMethod("getTG_CHAT_MESSAGE").invoke(eventsInstance);
                for (Method m : handler.getClass().getMethods()) {
                    if (m.getName().equals("removeListener") && m.getParameterCount() == 1 && m.getParameterTypes()[0] == Consumer.class) {
                        m.invoke(handler, tgChatConsumer);
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            if (mcChatConsumer != null) {
                Class<?> eventsClass = Class.forName("dev.vanutp.tgbridge.common.TgbridgeEvents");
                Object eventsInstance = eventsClass.getField("INSTANCE").get(null);
                Object handler = eventsClass.getMethod("getMC_CHAT_MESSAGE").invoke(eventsInstance);
                for (Method m : handler.getClass().getMethods()) {
                    if (m.getName().equals("removeListener") && m.getParameterCount() == 1 && m.getParameterTypes()[0] == Consumer.class) {
                        m.invoke(handler, mcChatConsumer);
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            if (reloadConsumer != null) {
                Class<?> eventsClass = Class.forName("dev.vanutp.tgbridge.common.TgbridgeEvents");
                Object eventsInstance = eventsClass.getField("INSTANCE").get(null);
                Object handler = eventsClass.getMethod("getPOST_RELOAD").invoke(eventsInstance);
                for (Method m : handler.getClass().getMethods()) {
                    if (m.getName().equals("removeListener") && m.getParameterCount() == 1 && m.getParameterTypes()[0] == Consumer.class) {
                        m.invoke(handler, reloadConsumer);
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {}
        // TelegramBot has no removeListener API; guard handlers with isEnabled().
        tgChatConsumer = null;
        mcChatConsumer = null;
        reloadConsumer = null;
        tgRawMessageConsumer = null;
        eventHooked = false;
        commandHooked = false;
        reloadHooked = false;
    }

    /* ------------------------- TG hook ------------------------- */

    private void hookTgBridge() {
        try {
            if (!eventHooked) {
                Class<?> eventsClass = Class.forName("dev.vanutp.tgbridge.common.TgbridgeEvents");
                Field instanceField = eventsClass.getField("INSTANCE");
                Object eventsInstance = instanceField.get(null);
                Class<?> eventPriorityClass = Class.forName("dev.vanutp.tgbridge.common.EventPriority");
                Object priority = Enum.valueOf((Class<Enum>) eventPriorityClass.asSubclass(Enum.class), "NORMAL");

                Method getTgChatMessage = eventsClass.getMethod("getTG_CHAT_MESSAGE");
                Object tgHandler = getTgChatMessage.invoke(eventsInstance);
                if (tgHandler != null) {
                    Method addListener = null;
                    for (Method m : tgHandler.getClass().getMethods()) {
                        if (m.getName().equals("addListener") && m.getParameterCount() == 2
                                && m.getParameterTypes()[0] == eventPriorityClass
                                && m.getParameterTypes()[1] == Consumer.class) {
                            addListener = m; break;
                        }
                    }
                    if (addListener != null) {
                        tgChatConsumer = this::onTgChatMessage;
                        addListener.invoke(tgHandler, priority, tgChatConsumer);
                    }
                }

                Method getMcChatMessage = eventsClass.getMethod("getMC_CHAT_MESSAGE");
                Object mcHandler = getMcChatMessage.invoke(eventsInstance);
                if (mcHandler != null) {
                    Method addListener = null;
                    for (Method m : mcHandler.getClass().getMethods()) {
                        if (m.getName().equals("addListener") && m.getParameterCount() == 2
                                && m.getParameterTypes()[0] == eventPriorityClass
                                && m.getParameterTypes()[1] == Consumer.class) {
                            addListener = m; break;
                        }
                    }
                    if (addListener != null) {
                        mcChatConsumer = this::onMcChatMessage;
                        addListener.invoke(mcHandler, priority, mcChatConsumer);
                    }
                }

                eventHooked = true;
                getLogger().info("Hooked into tgbridge TG_CHAT_MESSAGE/MC_CHAT_MESSAGE.");
            }

            if (!commandHooked) {
                hookTelegramCommandHandler();
            }

            hookReloadEvent();
        } catch (ClassNotFoundException e) {
            // tgbridge not loaded yet
        } catch (Throwable t) {
            getLogger().log(Level.WARNING, "Failed to hook tgbridge: " + t.getMessage(), t);
        }
    }

    private void hookReloadEvent() {
        if (reloadHooked) return;
        try {
            Class<?> eventsClass = Class.forName("dev.vanutp.tgbridge.common.TgbridgeEvents");
            Field instanceField = eventsClass.getField("INSTANCE");
            Object eventsInstance = instanceField.get(null);
            Method getPostReload = eventsClass.getMethod("getPOST_RELOAD");
            Object handler = getPostReload.invoke(eventsInstance);
            if (handler == null) return;
            Class<?> eventPriorityClass = Class.forName("dev.vanutp.tgbridge.common.EventPriority");
            Object priority = Enum.valueOf((Class<Enum>) eventPriorityClass.asSubclass(Enum.class), "NORMAL");
            Method addListener = null;
            for (Method m : handler.getClass().getMethods()) {
                if (m.getName().equals("addListener") && m.getParameterCount() == 2
                        && m.getParameterTypes()[0] == eventPriorityClass
                        && m.getParameterTypes()[1] == Consumer.class) {
                    addListener = m;
                    break;
                }
            }
            if (addListener == null) return;
            reloadConsumer = e -> {
                if (!isEnabled()) return;
                // Do NOT reset commandHooked here: TelegramBot has no removeListener API,
                // and re-registering would create duplicate /link handlers.
                Bukkit.getScheduler().runTaskLater(this, this::hookTgBridge, 40L);
            };
            addListener.invoke(handler, priority, reloadConsumer);
            reloadHooked = true;
        } catch (Throwable t) {
            getLogger().log(Level.FINE, "Could not hook POST_RELOAD: " + t.getMessage());
        }
    }

    private void hookTelegramCommandHandler() {
        try {
            Class<?> bridgeClass = Class.forName("dev.vanutp.tgbridge.common.TelegramBridge");
            Field companionField = bridgeClass.getField("Companion");
            Object companion = companionField.get(null);
            Method getInstance = companion.getClass().getMethod("getINSTANCE");
            Object bridge = getInstance.invoke(companion);
            if (bridge == null) return;
            Method getBot = bridge.getClass().getMethod("getBot");
            Object bot = getBot.invoke(bridge);
            if (bot == null) {
                getLogger().info("tgbridge bot not ready yet; /link command hook will be retried.");
                return;
            }
            Method registerMessageHandler = null;
            for (Method m : bot.getClass().getMethods()) {
                if (m.getName().equals("registerMessageHandler") && m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == Consumer.class) {
                    registerMessageHandler = m;
                    break;
                }
            }
            if (registerMessageHandler == null) {
                getLogger().warning("Could not find TelegramBot.registerMessageHandler(Consumer)");
                return;
            }
            tgRawMessageConsumer = this::onTelegramRawMessage;
            registerMessageHandler.invoke(bot, tgRawMessageConsumer);
            commandHooked = true;
            getLogger().info("Registered Telegram /link message handler.");
        } catch (Throwable t) {
            getLogger().log(Level.WARNING, "Failed to register Telegram /link handler: " + t.getMessage(), t);
        }
    }

    private void onTgChatMessage(Object event) {
        if (!isEnabled()) return;
        try {
            Method isCancelled = event.getClass().getMethod("isCancelled");
            if ((boolean) isCancelled.invoke(event)) return;

            Method getMessage = event.getClass().getMethod("getMessage");
            Object tgMessage = getMessage.invoke(event);
            if (tgMessage == null) return;

            Method getFrom = tgMessage.getClass().getMethod("getFrom");
            Object from = getFrom.invoke(tgMessage);
            if (from == null) {
                // channel/anonymous sender - block to be safe
                cancelEvent(event);
                return;
            }

            Method getId = from.getClass().getMethod("getId");
            long tgId = (long) getId.invoke(from);

            Method getText = tgMessage.getClass().getMethod("getText");
            Object textObj = getText.invoke(tgMessage);
            String text = textObj == null ? null : String.valueOf(textObj);

            // Allow /link command messages to be consumed by our handler without forwarding
            if (text != null && text.trim().toLowerCase(Locale.ROOT).startsWith("/link")) {
                cancelEvent(event);
                return;
            }

            LinkRecord rec = linksByTgId.get(tgId);
            if (rec == null) {
                cancelEvent(event);
                maybeNotifyUnlinked(tgMessage, from);
                return;
            }

            // linked
            updateTgName(rec, from);

            if (!getConfig().getBoolean("forward-as-linked-mc", true)) {
                return; // let tgbridge handle as before
            }

            String effective = extractEffectiveText(tgMessage);
            String tgName = safe(rec.tgName);
            try { tgName = extractTgName(from); } catch (Throwable ignored) {}

            // Always replace sender placeholder so tgbridge formats use MC name.
            replaceSenderPlaceholder(event, rec.lastKnownName);

            String webhook = getConfig().getString("discord-webhook-url", "");
            boolean hasText = effective != null && !effective.isBlank();
            String contentText = hasText ? effective : detectMediaPlaceholder(tgMessage);

            if (contentText == null || contentText.isBlank()) {
                // unsupported payload: let tgbridge handle (will use replaced name)
                return;
            }

            if (webhook == null || webhook.isBlank()) {
                // No webhook configured: let tgbridge forward with replaced MC name.
                // (Nick will be MC name, but Discord avatar won't be MC skin.)
                return;
            }

            // Webhook configured: full control (MC broadcast + Discord webhook with skin).
            cancelEvent(event);
            String replyPrefixMc = buildReplyPrefix(tgMessage, false);
            String replyPrefixDiscord = buildReplyPrefix(tgMessage, true);
            forwardAsLinkedPlayer(rec, tgName, contentText, replyPrefixMc, replyPrefixDiscord);
        } catch (Throwable t) {
            getLogger().log(Level.WARNING, "Error in TG message hook: " + t.getMessage(), t);
        }
    }

    private void onMcChatMessage(Object event) {
        if (!isEnabled()) return;
        try {
            Method getChatName = event.getClass().getMethod("getChatName");
            Object chatNameObj = getChatName.invoke(event);
            String chatName = chatNameObj == null ? null : String.valueOf(chatNameObj);

            java.util.List<String> allow = getConfig().getStringList("mc-chat-allowlist");
            if (allow == null || allow.isEmpty()) return; // empty = allow all

            boolean ok = false;
            for (String a : allow) {
                if (a != null && chatName != null && a.equalsIgnoreCase(chatName)) { ok = true; break; }
            }
            if (!ok) {
                Method setCancelled = event.getClass().getMethod("setCancelled", boolean.class);
                setCancelled.invoke(event, true);
            }
        } catch (Throwable t) {
            getLogger().log(Level.FINE, "MC chat filter error: " + t.getMessage());
        }
    }

    private void onTelegramRawMessage(Object tgMessage) {
        if (!isEnabled()) return;
        try {
            Method getText = tgMessage.getClass().getMethod("getText");
            Object textObj = getText.invoke(tgMessage);
            if (textObj == null) return;
            String text = String.valueOf(textObj).trim();
            if (text.isEmpty()) return;

            String lower = text.toLowerCase(Locale.ROOT);
            String code = null;
            if (lower.startsWith("/link")) {
                String[] parts = text.split("\\s+", 2);
                if (parts.length < 2) {
                    replyToTelegram(tgMessage, "Использование: /link КОД (код можно получить в игре: /tglink)");
                    return;
                }
                code = parts[1].trim().toUpperCase(Locale.ROOT);
            } else if (isPendingCode(text)) {
                // allow plain code only as convenience (e.g. in private with bot)
                code = text.trim().toUpperCase(Locale.ROOT);
            } else {
                return;
            }

            Method getFrom = tgMessage.getClass().getMethod("getFrom");
            Object from = getFrom.invoke(tgMessage);
            if (from == null) return;
            Method getId = from.getClass().getMethod("getId");
            long tgId = (long) getId.invoke(from);
            String tgName = extractTgName(from);

            LinkRecord existing = linksByTgId.get(tgId);
            if (existing != null) {
                replyToTelegram(tgMessage, formatTg("tg-link-already")
                        .replace("%mc_name%", existing.lastKnownName));
                return;
            }

            cleanupExpiredCodes();
            PendingLink pending = pendingByCode.remove(code);
            if (pending == null || pending.expiresAtEpochSeconds < Instant.now().getEpochSecond()) {
                replyToTelegram(tgMessage, formatTg("tg-link-invalid"));
                return;
            }

            // Ensure MC player is not already linked to another TG
            Long oldTg = tgIdByUuid.get(pending.uuid);
            if (oldTg != null) {
                linksByTgId.remove(oldTg);
            }

            LinkRecord rec = new LinkRecord(tgId, tgName, pending.uuid, pending.playerName, Instant.now().getEpochSecond());
            linksByTgId.put(tgId, rec);
            tgIdByUuid.put(pending.uuid, tgId);
            saveLinksAsync();

            replyToTelegram(tgMessage, formatTg("tg-link-success").replace("%mc_name%", pending.playerName));

            final String tgNameFinal = tgName;
            Bukkit.getScheduler().runTask(this, () -> {
                Player online = Bukkit.getPlayer(pending.uuid);
                if (online != null && online.isOnline()) {
                    online.sendMessage(colorize("&#1E6E87› &#8FD3E8Telegram привязан: &#4DB8D9" + tgNameFinal + " &#1E6E87(id " + tgId + ")"));
                }
            });
            getLogger().info("Linked TG " + tgId + " (" + tgName + ") to MC " + pending.playerName + " (" + pending.uuid + ")");
        } catch (Throwable t) {
            getLogger().log(Level.WARNING, "Error handling Telegram /link message: " + t.getMessage(), t);
        }
    }

    private String extractEffectiveText(Object tgMessage) {
        try {
            Method getEffectiveText = tgMessage.getClass().getMethod("getEffectiveText");
            Object v = getEffectiveText.invoke(tgMessage);
            if (v != null && !String.valueOf(v).isBlank()) return String.valueOf(v);
        } catch (Throwable ignored) {}
        try {
            Method getText = tgMessage.getClass().getMethod("getText");
            Object v = getText.invoke(tgMessage);
            if (v != null) return String.valueOf(v);
        } catch (Throwable ignored) {}
        try {
            Method getCaption = tgMessage.getClass().getMethod("getCaption");
            Object v = getCaption.invoke(tgMessage);
            if (v != null && !String.valueOf(v).isBlank()) return String.valueOf(v);
        } catch (Throwable ignored) {}
        return null;
    }

    private String detectMediaPlaceholder(Object tgMessage) {
        try {
            if (invokeNoArg(tgMessage, "getPhoto") != null) return "[Фото]";
            if (invokeNoArg(tgMessage, "getVideo") != null) return "[Видео]";
            if (invokeNoArg(tgMessage, "getVideoNote") != null) return "[Кружок]";
            if (invokeNoArg(tgMessage, "getVoice") != null) return "[Голосовое]";
            if (invokeNoArg(tgMessage, "getAudio") != null) return "[Аудио]";
            if (invokeNoArg(tgMessage, "getDocument") != null) return "[Файл]";
            if (invokeNoArg(tgMessage, "getSticker") != null) return "[Стикер]";
            if (invokeNoArg(tgMessage, "getAnimation") != null) return "[GIF]";
            Object poll = invokeNoArg(tgMessage, "getPoll");
            if (poll != null) {
                try {
                    Object q = poll.getClass().getMethod("getQuestion").invoke(poll);
                    if (q != null && !String.valueOf(q).isBlank()) return "[Опрос: " + q + "]";
                } catch (Throwable ignored) {}
                return "[Опрос]";
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object invokeNoArg(Object obj, String method) {
        try {
            Method m = obj.getClass().getMethod(method);
            Object v = m.invoke(obj);
            if (v instanceof java.util.Collection<?> c && c.isEmpty()) return null;
            return v;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void forwardAsLinkedPlayer(LinkRecord rec, String tgName, String text, String replyPrefixMc, String replyPrefixDiscord) {
        final String tgNameFinal = safe(tgName);
        final String mcName = safe(rec.lastKnownName);
        final String uuid = rec.uuid.toString();

        String mcText = (replyPrefixMc == null || replyPrefixMc.isBlank()) ? text : (replyPrefixMc + " " + text);
        String dcText = (replyPrefixDiscord == null || replyPrefixDiscord.isBlank()) ? text : (replyPrefixDiscord + "\n" + text);

        String mcFormat = getConfig().getString("minecraft-format", "&#4DB8D9%mc_name% &#1E6E87› &#8FD3E8%text%");
        String mcMsg = colorize(mcFormat
                .replace("%mc_name%", mcName)
                .replace("%text%", mcText)
                .replace("%tg_name%", tgNameFinal)
                .replace("%tg_id%", String.valueOf(rec.tgId)));

        Bukkit.getScheduler().runTask(this, () -> {
            Bukkit.broadcastMessage(mcMsg);
            // Refresh stored MC name if the player is online under a new name.
            try {
                Player online = Bukkit.getPlayer(rec.uuid());
                if (online != null && online.getName() != null && !online.getName().isBlank()
                        && !online.getName().equals(rec.lastKnownName())) {
                    LinkRecord updated = new LinkRecord(rec.tgId(), rec.tgName(), rec.uuid(), online.getName(), rec.linkedAt());
                    linksByTgId.put(rec.tgId(), updated);
                    tgIdByUuid.put(rec.uuid(), rec.tgId());
                    saveLinksAsync();
                }
            } catch (Throwable ignored) {}
        });

        String webhook = getConfig().getString("discord-webhook-url", "");
        if (webhook != null && !webhook.isBlank()) {
            String avatar = getConfig().getString("discord-avatar-url", "https://mc-heads.net/avatar/%uuid%/128.png")
                    .replace("%uuid%", uuid)
                    .replace("%name%", mcName);
            String content = getConfig().getString("discord-message-format", "%text%\n-# из Telegram")
                    .replace("%mc_name%", mcName)
                    .replace("%text%", dcText)
                    .replace("%tg_name%", tgNameFinal)
                    .replace("%tg_id%", String.valueOf(rec.tgId));
            final String w = webhook.trim();
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> sendDiscordWebhook(w, mcName, avatar, content));
        }
    }

    private String buildReplyPrefix(Object tgMessage, boolean forDiscord) {
        try {
            Method getReply = tgMessage.getClass().getMethod("getReplyToMessage");
            Object reply = getReply.invoke(tgMessage);
            if (reply == null || reply == tgMessage) return null;

            // Guard against non-reply messages where API may return an empty/placeholder object
            try {
                Method getMessageId = reply.getClass().getMethod("getMessageId");
                Object ridObj = getMessageId.invoke(reply);
                Method getMessageId2 = tgMessage.getClass().getMethod("getMessageId");
                Object midObj = getMessageId2.invoke(tgMessage);
                int rid = (ridObj instanceof Number) ? ((Number) ridObj).intValue() : -1;
                int mid = (midObj instanceof Number) ? ((Number) midObj).intValue() : -2;
                // Real reply must point to a different, valid message id.
                if (rid <= 0 || rid == mid) {
                    return null;
                }
                // In forum topics, normal messages may reference the topic root message as reply.
                try {
                    Method getThreadId = tgMessage.getClass().getMethod("getMessageThreadId");
                    Object tidObj = getThreadId.invoke(tgMessage);
                    if (tidObj instanceof Number && ((Number) tidObj).intValue() == rid) {
                        return null;
                    }
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {
                // If we can't confirm it's a real reply, don't show a fake prefix.
                return null;
            }

            Method getSenderName = reply.getClass().getMethod("getSenderName");
            String sender = String.valueOf(getSenderName.invoke(reply));
            if (sender == null || sender.isBlank() || "null".equals(sender)) sender = "сообщение";
            sender = sender.replace("\n", " ").trim();

            // If replying to a bridged bot message (e.g. "Player › text"), show the original player name.
            String replyText = extractEffectiveText(reply);
            if (replyText != null) {
                String rt = replyText.replace("\n", " ").trim();
                int sep = rt.indexOf(" › ");
                if (sep > 0 && sep <= 48) {
                    String maybeName = rt.substring(0, sep).trim();
                    // avoid false positives on long/freeform text
                    if (!maybeName.isEmpty() && !maybeName.contains("  ")) {
                        sender = maybeName;
                    }
                }
            }

            if (forDiscord) {
                return "> ↩ **" + sender + "**";
            }
            return "&#1E6E87↩ &#4DB8D9" + sender + "&#1E6E87: &#8FD3E8";
        } catch (Throwable ignored) {}
        return null;
    }

    private void replaceSenderPlaceholder(Object event, String mcName) {
        try {
            Method getPlaceholders = event.getClass().getMethod("getPlaceholders");
            Object placeholders = getPlaceholders.invoke(event);
            if (placeholders == null) return;

            Object updated = placeholders;
            // tgbridge Placeholders is immutable-style: addPlain(key,val) returns new Placeholders
            try {
                Method addPlain = placeholders.getClass().getMethod("addPlain", String.class, String.class);
                updated = addPlain.invoke(updated, "sender", mcName);
                // also override username if present in plain map semantics
                updated = addPlain.invoke(updated, "username", mcName);
            } catch (NoSuchMethodException e) {
                // fallback: mutate plain map if exposed
                try {
                    Method getPlain = placeholders.getClass().getMethod("getPlain");
                    Object plain = getPlain.invoke(placeholders);
                    if (plain instanceof java.util.Map) {
                        ((java.util.Map<String, String>) plain).put("sender", mcName);
                        ((java.util.Map<String, String>) plain).put("username", mcName);
                    }
                } catch (Throwable ignored) {}
            }

            Method setPlaceholders = event.getClass().getMethod("setPlaceholders", placeholders.getClass());
            setPlaceholders.invoke(event, updated);
        } catch (Throwable t) {
            getLogger().warning("Could not replace sender placeholder: " + t.getMessage());
        }
    }

    private void sendDiscordWebhook(String webhookUrl, String username, String avatarUrl, String content) {
        try {
            if (content != null && content.length() > 1950) {
                content = content.substring(0, 1947) + "...";
            }
            String payload = "{\"username\":" + jsonString(username)
                    + ",\"avatar_url\":" + jsonString(avatarUrl)
                    + ",\"content\":" + jsonString(content)
                    + ",\"allowed_mentions\":{\"parse\":[]}}";
            java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
            java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create(webhookUrl))
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            java.net.http.HttpResponse<String> resp = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 300) {
                getLogger().warning("Discord webhook failed: " + resp.statusCode() + " " + resp.body());
            }
        } catch (Throwable t) {
            getLogger().log(Level.WARNING, "Discord webhook error: " + t.getMessage());
        }
    }

    private static String jsonString(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20) sb.append(String.format("\\u%04x", (int) ch));
                    else sb.append(ch);
                }
            }
        }
        sb.append("\"");
        return sb.toString();
    }

    private void cancelEvent(Object event) {
        try {
            Method setCancelled = event.getClass().getMethod("setCancelled", boolean.class);
            setCancelled.invoke(event, true);
        } catch (Throwable t) {
            getLogger().log(Level.WARNING, "Failed to cancel TG event: " + t.getMessage());
        }
    }

    private void maybeNotifyUnlinked(Object tgMessage, Object from) {
        if (!getConfig().getBoolean("notify-unlinked", true)) return;
        try {
            Method getId = from.getClass().getMethod("getId");
            long tgId = (long) getId.invoke(from);
            long now = System.currentTimeMillis();
            long cooldownMs = getConfig().getLong("notify-cooldown-seconds", 60) * 1000L;
            Long last = lastUnlinkedNoticeAt.get(tgId);
            if (last != null && (now - last) < cooldownMs) return;
            lastUnlinkedNoticeAt.put(tgId, now);
            replyToTelegram(tgMessage, formatTg("tg-not-linked"));
        } catch (Throwable t) {
            // ignore
        }
    }

    private void replyToTelegram(Object tgMessage, String text) {
        try {
            Method getChat = tgMessage.getClass().getMethod("getChat");
            Object chat = getChat.invoke(tgMessage);
            if (chat == null) return;
            Method getChatId = chat.getClass().getMethod("getId");
            long chatId = (long) getChatId.invoke(chat);

            Method getMessageId = tgMessage.getClass().getMethod("getMessageId");
            int messageId = (int) getMessageId.invoke(tgMessage);

            Class<?> bridgeClass = Class.forName("dev.vanutp.tgbridge.common.TelegramBridge");
            Field companionField = bridgeClass.getField("Companion");
            Object companion = companionField.get(null);
            Method getInstance = companion.getClass().getMethod("getINSTANCE");
            Object bridge = getInstance.invoke(companion);
            if (bridge == null) return;
            Method getBot = bridge.getClass().getMethod("getBot");
            Object bot = getBot.invoke(bridge);
            if (bot == null) return;

            // sendMessageAsync(chatId, text, entities, replyToMessageId, threadId, disableNotification)
            Method send = null;
            for (Method m : bot.getClass().getMethods()) {
                if (m.getName().equals("sendMessageAsync") && m.getParameterCount() == 6) {
                    send = m;
                    break;
                }
            }
            if (send == null) return;
            send.invoke(bot, chatId, text, null, Integer.valueOf(messageId), null, Boolean.FALSE);
        } catch (Throwable t) {
            getLogger().log(Level.FINE, "Could not reply in Telegram: " + t.getMessage());
        }
    }

    private void updateTgName(LinkRecord rec, Object from) {
        try {
            String name = extractTgName(from);
            if (name != null && !name.isBlank() && !name.equals(rec.tgName)) {
                LinkRecord updated = new LinkRecord(rec.tgId, name, rec.uuid, rec.lastKnownName, rec.linkedAt);
                linksByTgId.put(rec.tgId, updated);
                saveLinksAsync();
            }
        } catch (Throwable ignored) {
        }
    }

    private static String extractTgName(Object from) throws Exception {
        Method getUsername = from.getClass().getMethod("getUsername");
        Object username = getUsername.invoke(from);
        if (username != null && !String.valueOf(username).isBlank()) {
            return "@" + username;
        }
        Method getFullName = from.getClass().getMethod("getFullName");
        Object fullName = getFullName.invoke(from);
        if (fullName != null && !String.valueOf(fullName).isBlank()) {
            return String.valueOf(fullName);
        }
        return "unknown";
    }

    /* ------------------------- Storage ------------------------- */

    private void loadLinks() {
        linksByTgId.clear();
        tgIdByUuid.clear();
        linksFile = new File(getDataFolder(), "links.yml");
        if (!getDataFolder().exists()) getDataFolder().mkdirs();
        if (!linksFile.exists()) {
            linksConfig = new YamlConfiguration();
            saveLinks();
        }
        linksConfig = YamlConfiguration.loadConfiguration(linksFile);
        if (linksConfig.getConfigurationSection("links") == null) return;
        for (String key : linksConfig.getConfigurationSection("links").getKeys(false)) {
            try {
                long tgId = Long.parseLong(key);
                String uuidStr = linksConfig.getString("links." + key + ".uuid");
                String name = linksConfig.getString("links." + key + ".name", "unknown");
                String tgName = linksConfig.getString("links." + key + ".tgName", "unknown");
                long linkedAt = linksConfig.getLong("links." + key + ".linkedAt", 0L);
                if (uuidStr == null) continue;
                UUID uuid = UUID.fromString(uuidStr);
                LinkRecord rec = new LinkRecord(tgId, tgName, uuid, name, linkedAt);
                linksByTgId.put(tgId, rec);
                tgIdByUuid.put(uuid, tgId);
            } catch (Exception e) {
                getLogger().warning("Bad link entry " + key + ": " + e.getMessage());
            }
        }
    }

    private void saveLinks() {
        if (linksConfig == null) linksConfig = new YamlConfiguration();
        linksConfig.set("links", null);
        for (Map.Entry<Long, LinkRecord> e : linksByTgId.entrySet()) {
            String key = String.valueOf(e.getKey());
            LinkRecord r = e.getValue();
            linksConfig.set("links." + key + ".uuid", r.uuid.toString());
            linksConfig.set("links." + key + ".name", r.lastKnownName);
            linksConfig.set("links." + key + ".tgName", r.tgName);
            linksConfig.set("links." + key + ".linkedAt", r.linkedAt);
        }
        try {
            linksConfig.save(linksFile);
        } catch (IOException e) {
            getLogger().log(Level.SEVERE, "Failed to save links.yml", e);
        }
    }

    private void saveLinksAsync() {
        Bukkit.getScheduler().runTaskAsynchronously(this, this::saveLinks);
    }

    /* ------------------------- Utils ------------------------- */

    private void cleanupExpiredCodes() {
        long now = Instant.now().getEpochSecond();
        pendingByCode.entrySet().removeIf(e -> e.getValue().expiresAtEpochSeconds < now);
    }

    private boolean isPendingCode(String text) {
        if (text == null) return false;
        String normalized = text.trim().toUpperCase(Locale.ROOT);
        PendingLink p = pendingByCode.get(normalized);
        return p != null && p.expiresAtEpochSeconds >= Instant.now().getEpochSecond();
    }

    private String generateCode() {
        String chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        for (int attempt = 0; attempt < 20; attempt++) {
            StringBuilder sb = new StringBuilder(6);
            for (int i = 0; i < 6; i++) sb.append(chars.charAt(rnd.nextInt(chars.length())));
            String code = sb.toString();
            if (!pendingByCode.containsKey(code)) return code;
        }
        return String.valueOf(System.currentTimeMillis() % 1000000);
    }

    private LinkRecord findRecord(String target) {
        // tgId
        try {
            long tgId = Long.parseLong(target);
            LinkRecord rec = linksByTgId.get(tgId);
            if (rec != null) return rec;
        } catch (NumberFormatException ignored) {}
        // uuid
        try {
            UUID uuid = UUID.fromString(target);
            Long tgId = tgIdByUuid.get(uuid);
            if (tgId != null) return linksByTgId.get(tgId);
        } catch (IllegalArgumentException ignored) {}
        // player name (last known)
        for (LinkRecord rec : linksByTgId.values()) {
            if (rec.lastKnownName != null && rec.lastKnownName.equalsIgnoreCase(target)) {
                return rec;
            }
        }
        return null;
    }

    private String msg(String key) {
        String raw = getConfig().getString("messages." + key, key);
        return colorize(raw);
    }

    private String formatTg(String key) {
        return getConfig().getString("messages." + key, key);
    }

    private static String colorize(String s) {
        if (s == null) return "";
        // support &#RRGGBB
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("&#([A-Fa-f0-9]{6})").matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String hex = m.group(1);
            StringBuilder rep = new StringBuilder("§x");
            for (char c : hex.toCharArray()) rep.append('§').append(c);
            m.appendReplacement(sb, rep.toString());
        }
        m.appendTail(sb);
        return ChatColor.translateAlternateColorCodes('&', sb.toString());
    }

    private static String safe(String s) {
        return s == null ? "unknown" : s;
    }

    private record PendingLink(UUID uuid, String playerName, long expiresAtEpochSeconds) {}
    private record LinkRecord(long tgId, String tgName, UUID uuid, String lastKnownName, long linkedAt) {}
}
