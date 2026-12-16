package dev.lantern.tgbridgelinker.telegram;

import dev.lantern.tgbridgelinker.TgBridgeLinkerPlugin;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;

import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Меню в Telegram, которые описываются в menus.yml: кнопки, переходы между меню, назад/закрыть,
 * просмотр игрока, список игроков онлайн по страницам.
 */
public final class MenuService {
    private static final class State {
        String menuId;
        int page;
        String player;       // выбранный игрок (%player%)
        String overrideText; // для экранов с результатом (/playerinfo, /stats)
        List<String> actions = new ArrayList<>();

        State copy(String id) {
            State s = new State();
            s.menuId = id;
            s.player = player;
            return s;
        }
    }

    private static final class Session {
        final String id = Long.toString(java.util.concurrent.ThreadLocalRandom.current().nextLong(Long.MAX_VALUE), 36);
        long chatId;
        Integer threadId;
        volatile int messageId;
        long openerId;
        State current;
        final Deque<State> history = new ArrayDeque<>();
        volatile long expiresAt = Long.MAX_VALUE;
    }

    private final TgBridgeLinkerPlugin plugin;
    private final TelegramBotService bot;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private YamlConfiguration cfg;

    MenuService(TgBridgeLinkerPlugin plugin, TelegramBotService bot) {
        this.plugin = plugin;
        this.bot = bot;
        reload();
    }

    public void reload() {
        File f = new File(plugin.getDataFolder(), "menus.yml");
        if (!f.exists()) plugin.saveResource("menus.yml", false);
        cfg = YamlConfiguration.loadConfiguration(f);
    }

    public YamlConfiguration config() { return cfg; }

    /* ---------- открытие ---------- */

    public void open(long chatId, Integer threadId, long fromId, String menuId) {
        if (cfg.getConfigurationSection("menus." + menuId) == null) {
            bot.sendAutoDelete(chatId, threadId, "Меню «" + esc(menuId) + "» не найдено в menus.yml");
            return;
        }
        Session s = new Session();
        s.chatId = chatId;
        s.threadId = threadId;
        s.openerId = fromId;
        s.current = new State();
        s.current.menuId = menuId;
        s.current.player = linkedName(fromId);
        try {
            String text = render(s);
            SendMessage sm = new SendMessage();
            sm.setChatId(String.valueOf(chatId));
            if (threadId != null) sm.setMessageThreadId(threadId);
            sm.setText(text);
            sm.setParseMode("HTML");
            sm.setDisableWebPagePreview(true);
            sm.setReplyMarkup(keyboard(s));
            Message sent = bot.execute(sm);
            s.messageId = sent.getMessageId();
            touch(s);
            sessions.put(s.id, s);
        } catch (Throwable t) {
            plugin.getLogger().log(Level.WARNING, "Menu open failed: " + t, t);
        }
    }

    public void sweep() {
        long now = System.currentTimeMillis();
        for (Session s : sessions.values()) {
            if (now > s.expiresAt) {
                sessions.remove(s.id);
                bot.deleteMessage(s.chatId, s.messageId);
            }
        }
        if (sessions.size() > 300) sessions.keySet().stream().limit(sessions.size() - 300).toList().forEach(sessions::remove);
    }

    private void touch(Session s) {
        int seconds = plugin.getConfig().getInt("telegram-bot.auto-delete-seconds", 60);
        s.expiresAt = seconds <= 0 ? Long.MAX_VALUE : System.currentTimeMillis() + seconds * 1000L;
    }

    private String linkedName(long tgId) {
        UUID uuid = plugin.getLinkedMinecraftUuid(tgId);
        if (uuid == null) return null;
        OfflinePlayer p = Bukkit.getOfflinePlayer(uuid);
        return p.getName();
    }

    /* ---------- отрисовка ---------- */

    private List<String> onlineNames() {
        List<String> names = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) if (!PlayerCommands.vanished(p)) names.add(p.getName());
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    private String render(Session s) {
        State st = s.current;
        if (st.overrideText != null) return st.overrideText;
        var def = cfg.getConfigurationSection("menus." + st.menuId);
        String text = def == null ? "?" : def.getString("text", "");
        int online = onlineNames().size();
        int size = Math.max(1, cfg.getInt("menus." + st.menuId + ".page-size", 10));
        int pages = Math.max(1, (online + size - 1) / size);
        st.page = Math.max(0, Math.min(st.page, pages - 1));
        return text.replace("\\n", "\n")
                .replace("%online%", String.valueOf(online))
                .replace("%max%", String.valueOf(Bukkit.getMaxPlayers()))
                .replace("%page%", String.valueOf(st.page + 1))
                .replace("%pages%", String.valueOf(pages))
                .replace("%player%", esc(st.player == null ? "?" : st.player));
    }

    private static InlineKeyboardButton btn(String text, String data, String url) {
        InlineKeyboardButton b = new InlineKeyboardButton();
        b.setText(text);
        if (url != null) b.setUrl(url);
        else b.setCallbackData(data);
        return b;
    }

    private InlineKeyboardMarkup keyboard(Session s) {
        State st = s.current;
        st.actions = new ArrayList<>();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        if (st.overrideText != null) {
            rows.add(List.of(add(s, "⬅ Назад", "back"), add(s, "✖ Закрыть", "close")));
        } else {
            var def = cfg.getConfigurationSection("menus." + st.menuId);
            if (def != null && "players".equalsIgnoreCase(def.getString("type"))) {
                List<String> names = onlineNames();
                int size = Math.max(1, def.getInt("page-size", 10));
                int pages = Math.max(1, (names.size() + size - 1) / size);
                st.page = Math.max(0, Math.min(st.page, pages - 1));
                List<InlineKeyboardButton> row = new ArrayList<>();
                for (int i = st.page * size; i < Math.min(names.size(), (st.page + 1) * size); i++) {
                    row.add(add(s, names.get(i), "pick:" + names.get(i)));
                    if (row.size() == 2) {
                        rows.add(row);
                        row = new ArrayList<>();
                    }
                }
                if (!row.isEmpty()) rows.add(row);
                if (pages > 1) {
                    List<InlineKeyboardButton> nav = new ArrayList<>();
                    if (st.page > 0) nav.add(add(s, def.getString("prev-text", "◀ Назад"), "page:" + (st.page - 1)));
                    nav.add(add(s, (st.page + 1) + "/" + pages, "noop"));
                    if (st.page < pages - 1) nav.add(add(s, def.getString("next-text", "Далее ▶"), "page:" + (st.page + 1)));
                    rows.add(nav);
                }
            }
            if (def != null) {
                for (Object rowObj : def.getList("buttons", List.of())) {
                    List<InlineKeyboardButton> row = new ArrayList<>();
                    if (rowObj instanceof List<?> list) {
                        for (Object o : list) button(s, row, o);
                    } else {
                        button(s, row, rowObj);
                    }
                    if (!row.isEmpty()) rows.add(row);
                }
            }
        }
        InlineKeyboardMarkup m = new InlineKeyboardMarkup();
        m.setKeyboard(rows);
        return m;
    }

    private void button(Session s, List<InlineKeyboardButton> row, Object o) {
        if (!(o instanceof Map<?, ?> map)) return;
        String text = String.valueOf(map.get("text"));
        String action = String.valueOf(map.get("action"));
        if (action.startsWith("url:")) row.add(btn(text, null, action.substring(4)));
        else row.add(add(s, text, action));
    }

    private InlineKeyboardButton add(Session s, String text, String action) {
        s.current.actions.add(action);
        return btn(text, "m:" + s.id + ":" + (s.current.actions.size() - 1), null);
    }

    /* ---------- нажатия ---------- */

    public void onCallback(CallbackQuery cq) {
        String[] p = cq.getData().split(":");
        Session s = p.length == 3 ? sessions.get(p[1]) : null;
        if (s == null || cq.getMessage() == null || cq.getMessage().getChatId() != s.chatId) {
            answer(cq, "Это меню уже закрыто", true);
            return;
        }
        if (cfg.getBoolean("only-opener", true) && cq.getFrom().getId() != s.openerId) {
            answer(cq, "Это меню открыл другой участник. Откройте своё: /menu", true);
            return;
        }
        String toast = null;
        synchronized (s) {
            touch(s);
            try {
                int idx = Integer.parseInt(p[2]);
                if (idx < 0 || idx >= s.current.actions.size()) {
                    toast = "Кнопка устарела";
                } else {
                    toast = exec(s, cq.getFrom().getId(), s.current.actions.get(idx), 0);
                }
            } catch (Throwable t) {
                if (!String.valueOf(t.getMessage()).contains("message is not modified")) {
                    plugin.getLogger().log(Level.WARNING, "Menu button failed: " + t, t);
                    toast = "Ошибка";
                }
            }
        }
        answer(cq, toast, false);
    }

    private String exec(Session s, long presserId, String action, int depth) throws Exception {
        if (depth > 4) return null;
        State st = s.current;
        String arg = action.contains(":") ? action.substring(action.indexOf(':') + 1) : "";
        String cmd = action.contains(":") ? action.substring(0, action.indexOf(':')) : action;
        String player = st.player;
        if (!arg.isEmpty()) arg = arg.replace("%player%", player == null ? "" : player);

        switch (cmd) {
            case "noop" -> { return null; }
            case "close" -> {
                sessions.remove(s.id);
                bot.deleteMessage(s.chatId, s.messageId);
            }
            case "back" -> {
                if (s.history.isEmpty()) {
                    sessions.remove(s.id);
                    bot.deleteMessage(s.chatId, s.messageId);
                } else {
                    s.current = s.history.pop();
                    refresh(s);
                }
            }
            case "page" -> {
                st.page = Integer.parseInt(arg);
                refresh(s);
            }
            case "menu" -> {
                if (cfg.getConfigurationSection("menus." + arg) == null) return "Меню не найдено";
                s.history.push(st);
                s.current = st.copy(arg);
                refresh(s);
            }
            case "pick" -> {
                st.player = arg;
                var def = cfg.getConfigurationSection("menus." + st.menuId);
                String next = def == null ? "menu:player" : def.getString("player-action", "menu:player");
                return exec(s, presserId, next, depth + 1);
            }
            case "playerinfo", "stats" -> {
                String name = arg.isEmpty() ? player : arg;
                if (name == null) return "Аккаунт не привязан";
                OfflinePlayer target = bot.commands().lookup(name);
                if (target == null) return "Игрок не найден";
                String html = bot.commands().sync(() -> cmd.equals("stats") ? bot.commands().statsHtml(target) : bot.commands().infoHtml(target));
                s.history.push(st);
                State r = st.copy("_result");
                r.overrideText = html;
                s.current = r;
                refresh(s);
            }
            case "inv", "ender", "item" -> {
                String[] args = arg.isEmpty() ? new String[0] : arg.split("\\s+");
                String command = (cmd.equals("inv") ? "inv" : cmd) + (args.length > 0 ? "asuser" : "");
                bot.commands().run(s.chatId, s.threadId, presserId, command, args);
                return "Отправил";
            }
            default -> { return "Неизвестное действие: " + cmd; }
        }
        return null;
    }

    private void refresh(Session s) throws Exception {
        String text = render(s);
        InlineKeyboardMarkup kb = keyboard(s);
        EditMessageText em = new EditMessageText();
        em.setChatId(String.valueOf(s.chatId));
        em.setMessageId(s.messageId);
        em.setText(text);
        em.setParseMode("HTML");
        em.setDisableWebPagePreview(true);
        em.setReplyMarkup(kb);
        bot.execute(em);
    }

    private void answer(CallbackQuery cq, String text, boolean alert) {
        try {
            AnswerCallbackQuery a = new AnswerCallbackQuery();
            a.setCallbackQueryId(cq.getId());
            if (text != null) a.setText(text);
            a.setShowAlert(alert);
            bot.execute(a);
        } catch (Throwable ignored) {
        }
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
