# TgBridgeLinker

Paper addon for [tgbridge](https://github.com/vanutp/tgbridge) that links Telegram accounts to Minecraft accounts.

## What it does

- Blocks messages from Telegram users who have not linked a Minecraft account.
- Gives the player a short code in game (`/tg link`). The player sends `/link CODE` to the Telegram bot to confirm.
- When a linked Telegram user writes in chat, the plugin forwards the message as the linked Minecraft player name.
- If a Discord webhook is set, the message is posted to Discord with that Minecraft name and skin avatar.

The link is stored by Telegram user ID, so changing a Telegram username does not break it.

## Requirements

- Paper (or a Paper fork) 1.19+
- [tgbridge](https://modrinth.com/plugin/tgbridge) installed (tested with 0.9.14)

## Setup

1. Put the jar into `plugins/`.
2. Start the server once to create `plugins/TgBridgeLinker/config.yml`.
3. Set `discord-webhook-url` if you want Discord messages to use the Minecraft skin avatar.
4. If you use the webhook mode, set `integrations.discord.toDiscordFmt` to `""` in tgbridge config. This avoids duplicate Telegram messages in Discord.
5. Reload the plugin.

## Commands

Player commands (`tgbridgelinker.use`):

- `/tg link` - create a link code
- `/tg status` - show current link
- `/tg unlink` - remove your link

Admin commands (`tgbridgelinker.admin`):

- `/tg reload` - reload config and links
- `/tg info <nick|tgId|uuid>` - show link details
- `/tg unlink <nick|tgId|uuid>` - remove a link

Aliases: `/tglink`, `/tglinkadmin`.

## Config

`plugins/TgBridgeLinker/config.yml`:

```yml
code-ttl-seconds: 600
notify-unlinked: true
notify-cooldown-seconds: 60

# Only these Minecraft chat names are forwarded to Telegram.
# Empty list means all chats.
mc-chat-allowlist:
  - global

forward-as-linked-mc: true
minecraft-format: "&#4DB8D9%mc_name% &#1E6E87› &#8FD3E8%text%"

discord-webhook-url: ""
discord-avatar-url: "https://mc-heads.net/avatar/%uuid%/128.png"
discord-message-format: "%text%\n-# из Telegram"
```

`minecraft-format` and `discord-message-format` placeholders: `%mc_name%`, `%text%`, `%tg_name%`, `%tg_id%`.

## Build

The project has no Maven/Gradle wrapper in this repository. Compile against a Paper API jar and the tgbridge jar:

```bash
javac --release 17 -cp "paper-api.jar:tgbridge.jar" -d build/classes src/main/java/dev/lantern/tgbridgelinker/TgBridgeLinkerPlugin.java
cp -r src/main/resources/* build/classes/
jar cf TgBridgeLinker-1.0.0.jar -C build/classes .
```

## Notes

- Telegram `/link` handling is registered through tgbridge's bot handler. TelegramBot has no API to remove a handler, so avoid frequent PlugMan reloads on a live server.
- With webhook mode enabled, text messages and common media placeholders are forwarded. Files themselves are not uploaded to the Discord webhook.
