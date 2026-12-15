package dev.lantern.tgbridgelinker.telegram;

import dev.lantern.tgbridgelinker.TgBridgeLinkerPlugin;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class TelegramBotService extends TelegramLongPollingBot {
    private final TgBridgeLinkerPlugin plugin;
    private final String token;
    private final String username;
    private TelegramBotsApi api;
    private DefaultBotSession session;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "tgbridge-linker-tg");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, MenuSession> menus = new ConcurrentHashMap<>();

    public TelegramBotService(TgBridgeLinkerPlugin plugin, String token, String username) {
        super(token);
        this.plugin = plugin;
        this.token = token;
        this.username = username == null ? "" : username;
    }

    public void start() throws Exception {
        if (token == null || token.isBlank()) throw new IllegalArgumentException("Telegram bot token is empty");
        api = new TelegramBotsApi(DefaultBotSession.class);
        session = (DefaultBotSession) api.registerBot(this);
        plugin.getLogger().info("Telegram bot started.");
    }

    public void shutdown() {
        try { if (session != null) session.stop(); } catch (Throwable ignored) {}
        scheduler.shutdownNow();
    }

    @Override
    public String getBotUsername() {
        return username == null || username.isBlank() ? "tgbridge_linker_bot" : username;
    }

    @Override
    public void onUpdateReceived(Update update) {
        try {
            if (update.hasCallbackQuery()) {
                handleCallback(update);
                return;
            }
            if (!update.hasMessage() || !update.getMessage().hasText()) return;
            Message msg = update.getMessage();
            String text = msg.getText().trim();
            if (!text.startsWith("/")) return;
            String cmd = text.split("\\s+")[0].toLowerCase(Locale.ROOT);
            int at = cmd.indexOf('@');
            if (at > 0) cmd = cmd.substring(0, at);
            long chatId = msg.getChatId();
            Integer threadId = msg.getMessageThreadId();
            long fromId = msg.getFrom() == null ? 0 : msg.getFrom().getId();

            if (plugin.getConfig().getBoolean("telegram-bot.delete-user-command", true)) {
                scheduleDelete(String.valueOf(chatId), msg.getMessageId(), plugin.getConfig().getInt("telegram-bot.auto-delete-seconds", 60));
            }
            if (!isAllowedChat(chatId, threadId)) return;
            if (!plugin.getConfig().getBoolean("telegram-commands.enabled", true)) return;

            switch (cmd) {
                case "/playerinfo" -> handlePlayerInfo(chatId, threadId, fromId, msg);
                case "/playerlist", "/online" -> handlePlayerList(chatId, threadId, fromId);
                case "/inv", "/invplayer", "/inventory" -> handleInv(chatId, threadId, fromId, msg, false);
                case "/ender", "/enderchest" -> handleInv(chatId, threadId, fromId, msg, true);
                case "/item", "/itemplayer" -> handleItem(chatId, threadId, fromId, msg);
                default -> { }
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("Telegram update error: " + t.getMessage());
        }
    }

    private boolean isAllowedChat(long chatId, Integer threadId) {
        java.util.List<TgBridgeLinkerPlugin.ChatTarget> allowed = plugin.parseChatTargets("telegram-bot.allowed-chat-ids");
        if (allowed == null || allowed.isEmpty()) return true;
        for (TgBridgeLinkerPlugin.ChatTarget t : allowed) {
            if (t.chatId() != chatId) continue;
            if (t.threadId() == null) return true; // whole chat allowed
            if (threadId != null && t.threadId().equals(threadId)) return true;
        }
        return false;
    }

    private Player resolveLinkedOnlinePlayer(long tgId) {
        UUID uuid = plugin.getLinkedMinecraftUuid(tgId);
        if (uuid == null) return null;
        return Bukkit.getPlayer(uuid);
    }

    private boolean ensureLinked(long chatId, Integer threadId, long fromId) {
        String mode = plugin.getConfig().getString("telegram-commands.access", "linked");
        if (!"linked".equalsIgnoreCase(mode)) return true;
        if (plugin.getLinkedMinecraftUuid(fromId) != null) return true;
        sendAutoDelete(chatId, threadId, plugin.msgPlain("tg-cmd-not-linked"));
        return false;
    }

    private boolean isAdmin(long fromId) {
        return plugin.getConfig().getLongList("telegram-commands.admin-ids").contains(fromId);
    }

    private Player resolveTargetPlayer(long chatId, Integer threadId, long fromId, Message msg, boolean allowOthersPath) {
        String[] parts = msg.getText().trim().split("\\s+", 2);
        if (parts.length > 1) {
            String wanted = parts[1].trim();
            if (!allowOthersPath) {
                sendAutoDelete(chatId, threadId, "Only self lookup is allowed.");
                return null;
            }
            if (!isAdmin(fromId)) {
                Player self = resolveLinkedOnlinePlayer(fromId);
                if (self != null && self.getName().equalsIgnoreCase(wanted)) return self;
                sendAutoDelete(chatId, threadId, "Only admins can query other players.");
                return null;
            }
            Player p = Bukkit.getPlayerExact(wanted);
            if (p != null) return p;
            sendAutoDelete(chatId, threadId, plugin.msgPlain("tg-cmd-player-not-found"));
            return null;
        }
        Player self = resolveLinkedOnlinePlayer(fromId);
        if (self == null) sendAutoDelete(chatId, threadId, plugin.msgPlain("tg-cmd-player-not-found"));
        return self;
    }

    private void handlePlayerInfo(long chatId, Integer threadId, long fromId, Message msg) {
        if (!plugin.getConfig().getBoolean("telegram-commands.playerinfo.enabled", true)) { sendAutoDelete(chatId, threadId, plugin.msgPlain("tg-cmd-disabled")); return; }
        if (!ensureLinked(chatId, threadId, fromId)) return;
        Player target = resolveTargetPlayer(chatId, threadId, fromId, msg, plugin.getConfig().getBoolean("telegram-commands.playerinfo.allow-others", true));
        if (target == null) {
            String[] parts = msg.getText().trim().split("\\s+", 2);
            if (parts.length > 1 && isAdmin(fromId)) {
                OfflinePlayer off = Bukkit.getOfflinePlayer(parts[1].trim());
                if (off != null && (off.getName() != null || off.hasPlayedBefore())) {
                    sendAutoDelete(chatId, threadId, "<b>" + escape(off.getName() == null ? parts[1].trim() : off.getName()) + "</b>\n" + (off.isOnline() ? "Online" : "Offline"));
                }
            }
            return;
        }
        sendAutoDelete(chatId, threadId, plugin.getInteractiveRenderService().formatPlayerInfo(target));
    }

    private void handlePlayerList(long chatId, Integer threadId, long fromId) {
        if (!plugin.getConfig().getBoolean("telegram-commands.playerlist.enabled", true)) { sendAutoDelete(chatId, threadId, plugin.msgPlain("tg-cmd-disabled")); return; }
        if (!ensureLinked(chatId, threadId, fromId)) return;
        java.util.Collection<? extends Player> online = Bukkit.getOnlinePlayers();
        StringBuilder sb = new StringBuilder();
        sb.append("<b>Online players (").append(online.size()).append(")</b>");
        int i = 0;
        for (Player p : online) {
            sb.append("\n").append(++i).append(". ").append(escape(p.getName()));
            if (i >= 80) { sb.append("\n..."); break; }
        }
        if (online.isEmpty()) sb.append("\n<i>No players online</i>");
        if (plugin.getConfig().getBoolean("telegram-commands.playerlist.auto-delete", true)) {
            sendAutoDelete(chatId, threadId, sb.toString());
        } else {
            sendPlain(chatId, threadId, sb.toString());
        }
    }

    private void handleItem(long chatId, Integer threadId, long fromId, Message msg) {
        if (!plugin.getConfig().getBoolean("telegram-commands.item.enabled", true)) { sendAutoDelete(chatId, threadId, plugin.msgPlain("tg-cmd-disabled")); return; }
        if (!ensureLinked(chatId, threadId, fromId)) return;
        Player p = resolveTargetPlayer(chatId, threadId, fromId, msg, plugin.getConfig().getBoolean("telegram-commands.item.allow-others", true));
        if (p == null) return;
        ItemStack item = p.getInventory().getItemInMainHand();
        if (item == null || item.getType().isAir()) {
            sendAutoDelete(chatId, threadId, "Hand is empty.");
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            try {
                byte[] png = plugin.getInteractiveRenderService().renderItem(p, item);
                String caption = "[item] " + escape(prettyItemName(item)) + " x" + item.getAmount() + "\nPlayer: " + escape(p.getName());
                if (png != null) sendPhotoAutoDelete(chatId, threadId, png, caption, null);
                else sendAutoDelete(chatId, threadId, caption + "\n\n<i>(Image render unavailable: InteractiveChatDiscordSrvAddon required)</i>");
            } catch (Throwable t) {
                sendAutoDelete(chatId, threadId, "Render error: " + escape(String.valueOf(t.getMessage())));
            }
        });
    }

    private void handleInv(long chatId, Integer threadId, long fromId, Message msg, boolean ender) {
        String base = ender ? "telegram-commands.ender" : "telegram-commands.inv";
        if (!plugin.getConfig().getBoolean(base + ".enabled", true)) { sendAutoDelete(chatId, threadId, plugin.msgPlain("tg-cmd-disabled")); return; }
        if (!ensureLinked(chatId, threadId, fromId)) return;
        Player p = resolveTargetPlayer(chatId, threadId, fromId, msg, plugin.getConfig().getBoolean(base + ".allow-others", true));
        if (p == null) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            try {
                byte[] png = plugin.getInteractiveRenderService().renderInventory(p, ender ? p.getEnderChest() : p.getInventory(), ender);
                String caption = (ender ? "Ender chest: " : "Inventory: ") + escape(p.getName());
                InlineKeyboardMarkup markup = buildInventoryKeyboard(p.getUniqueId(), ender);
                if (png != null) {
                    Message sent = sendPhotoAutoDelete(chatId, threadId, png, caption, markup);
                    if (sent != null) menus.put(menuKey(chatId, sent.getMessageId()), new MenuSession(fromId, p.getUniqueId(), ender, System.currentTimeMillis()));
                } else {
                    sendTextInventoryFallback(chatId, threadId, p, ender);
                }
            } catch (Throwable t) {
                sendAutoDelete(chatId, threadId, "Render error: " + escape(String.valueOf(t.getMessage())));
            }
        });
    }

    private void sendTextInventoryFallback(long chatId, Integer threadId, Player p, boolean ender) {
        org.bukkit.inventory.Inventory inv = ender ? p.getEnderChest() : p.getInventory();
        StringBuilder sb = new StringBuilder();
        sb.append("<b>").append(ender ? "Ender chest: " : "Inventory: ").append(escape(p.getName())).append("</b>");
        int count = 0;
        int max = ender ? inv.getSize() : Math.min(inv.getSize(), 36);
        for (int slot = 0; slot < max; slot++) {
            ItemStack it = inv.getItem(slot);
            if (it == null || it.getType().isAir()) continue;
            if (count++ < 40) sb.append("\n").append(slot + 1).append(". ").append(escape(prettyItemName(it))).append(" x").append(it.getAmount());
        }
        if (count == 0) sb.append("\n<i>Empty</i>");
        if (count > 40) sb.append("\n...");
        sb.append("\n\n<i>(Image render unavailable: InteractiveChatDiscordSrvAddon required)</i>");
        sendAutoDelete(chatId, threadId, sb.toString());
    }
    private InlineKeyboardMarkup buildInventoryKeyboard(UUID ownerUuid, boolean ender) {
        if (!plugin.getConfig().getBoolean("telegram-bot.interactive-buttons", true)) return null;
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        List<InlineKeyboardButton> row = new ArrayList<>();
        int max = ender ? 27 : 36;
        for (int slot = 0; slot < max; slot++) {
            InlineKeyboardButton b = new InlineKeyboardButton();
            b.setText(String.valueOf(slot + 1));
            b.setCallbackData((ender ? "e:" : "i:") + ownerUuid + ":" + slot);
            row.add(b);
            if (row.size() == 9) { rows.add(row); row = new ArrayList<>(); }
        }
        if (!row.isEmpty()) rows.add(row);
        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        markup.setKeyboard(rows);
        return markup;
    }

    private void handleCallback(Update update) {
        var cq = update.getCallbackQuery();
        String data = cq.getData();
        if (data == null) return;
        long fromId = cq.getFrom().getId();
        try {
            String[] parts = data.split(":");
            if (parts.length != 3) { answer(cq.getId(), "Expired button", false); return; }
            boolean ender = "e".equals(parts[0]);
            UUID owner = UUID.fromString(parts[1]);
            int slot = Integer.parseInt(parts[2]);

            Integer threadId = (cq.getMessage() instanceof Message mmsg && mmsg.isTopicMessage()) ? mmsg.getMessageThreadId() : null;
            if (!isAllowedChat(cq.getMessage().getChatId(), threadId)) { answer(cq.getId(), "Not allowed here", true); return; }

            UUID linked = plugin.getLinkedMinecraftUuid(fromId);
            if (linked == null || !linked.equals(owner)) {
                answer(cq.getId(), "This menu is not for you", true);
                return;
            }
            Player p = Bukkit.getPlayer(owner);
            if (p == null) { answer(cq.getId(), "Player is offline", true); return; }
            Bukkit.getScheduler().runTask(plugin, () -> {
                try {
                    ItemStack item = (ender ? p.getEnderChest() : p.getInventory()).getItem(slot);
                    if (item == null || item.getType().isAir()) {
                        answer(cq.getId(), "Empty slot", false);
                        return;
                    }
                    answer(cq.getId(), prettyItemName(item) + " x" + item.getAmount(), false);
                    byte[] png = plugin.getInteractiveRenderService().renderItem(p, item);
                    String caption = "Slot " + (slot + 1) + " - " + escape(prettyItemName(item)) + " x" + item.getAmount() + "\nPlayer: " + escape(p.getName());
                    if (png != null) sendPhotoAutoDelete(cq.getMessage().getChatId(), threadId, png, caption, null);
                    else sendAutoDelete(cq.getMessage().getChatId(), threadId, caption);
                } catch (Throwable t) {
                    answer(cq.getId(), "Error", true);
                }
            });
        } catch (Throwable t) {
            answer(cq.getId(), "Error", true);
        }
    }

    private void answer(String callbackId, String text, boolean alert) {
        try {
            AnswerCallbackQuery a = new AnswerCallbackQuery();
            a.setCallbackQueryId(callbackId);
            a.setText(text);
            a.setShowAlert(alert);
            execute(a);
        } catch (Throwable ignored) {}
    }

    public void sendPlain(long chatId, Integer threadId, String html) {
        try {
            SendMessage sm = new SendMessage();
            sm.setChatId(String.valueOf(chatId));
            if (threadId != null) sm.setMessageThreadId(threadId);
            sm.setText(html);
            sm.setParseMode("HTML");
            execute(sm);
        } catch (Throwable t) {
            plugin.getLogger().fine("TG send failed: " + t.getMessage());
        }
    }
    public void sendAutoDelete(long chatId, Integer threadId, String html) {
        try {
            SendMessage sm = new SendMessage();
            sm.setChatId(String.valueOf(chatId));
            if (threadId != null) sm.setMessageThreadId(threadId);
            sm.setText(html);
            sm.setParseMode("HTML");
            Message sent = execute(sm);
            scheduleDelete(String.valueOf(chatId), sent.getMessageId(), plugin.getConfig().getInt("telegram-bot.auto-delete-seconds", 60));
        } catch (Throwable t) {
            plugin.getLogger().fine("TG send failed: " + t.getMessage());
        }
    }

    public Message sendPhotoAutoDelete(long chatId, Integer threadId, byte[] png, String captionHtml, InlineKeyboardMarkup markup) {
        try {
            SendPhoto sp = new SendPhoto();
            sp.setChatId(String.valueOf(chatId));
            if (threadId != null) sp.setMessageThreadId(threadId);
            sp.setPhoto(new InputFile(new ByteArrayInputStream(png), "render.png"));
            if (captionHtml != null) {
                sp.setCaption(captionHtml);
                sp.setParseMode("HTML");
            }
            if (markup != null) sp.setReplyMarkup(markup);
            Message sent = execute(sp);
            scheduleDelete(String.valueOf(chatId), sent.getMessageId(), plugin.getConfig().getInt("telegram-bot.auto-delete-seconds", 60));
            return sent;
        } catch (Throwable t) {
            plugin.getLogger().fine("TG photo send failed: " + t.getMessage());
            return null;
        }
    }

    public void scheduleDelete(String chatId, int messageId, int seconds) {
        if (seconds <= 0) return;
        scheduler.schedule(() -> {
            try {
                DeleteMessage dm = new DeleteMessage();
                dm.setChatId(chatId);
                dm.setMessageId(messageId);
                execute(dm);
            } catch (Throwable ignored) {}
        }, seconds, TimeUnit.SECONDS);
    }

    private static String menuKey(long chatId, int messageId) { return chatId + ":" + messageId; }

    private static String prettyItemName(ItemStack item) {
        if (item.hasItemMeta() && item.getItemMeta().hasDisplayName()) return item.getItemMeta().getDisplayName();
        String n = item.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ');
        if (n.isEmpty()) return "item";
        return Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    public static String escapeHtml(String s) { return escape(s); }
    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private record MenuSession(long telegramUserId, UUID ownerUuid, boolean ender, long createdAt) {}
}
