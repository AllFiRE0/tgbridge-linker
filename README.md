# TgBridgeLinker

Аддон для Paper и [tgbridge](https://github.com/vanutp/tgbridge), который привязывает Telegram-аккаунт к Minecraft-аккаунту.

## Что делает

- Не пропускает в игровой чат сообщения из Telegram, если аккаунт не привязан.
- Даёт игроку короткий код в игре (`/tg link`). Игрок отправляет `/link CODE` боту в Telegram, и привязка готова.
- Если Telegram-аккаунт привязан, сообщение в игре и Discord отправляется от имени привязанного Minecraft-ника.
- Если указан Discord webhook, сообщение в Discord уходит с именем и скином этого Minecraft-аккаунта.

Привязка хранится по Telegram ID, поэтому смена username в Telegram её не ломает.

## Требования

- Paper (или форк Paper) 1.19+
- Установленный [tgbridge](https://modrinth.com/plugin/tgbridge) (проверялось на 0.9.14)

## Установка

1. Положи jar в `plugins/`.
2. Запусти сервер один раз, чтобы появился `plugins/TgBridgeLinker/config.yml`.
3. Укажи `discord-webhook-url`, если нужен аватар со скином в Discord.
4. Если используешь webhook-режим, поставь `integrations.discord.toDiscordFmt: ""` в конфиге tgbridge. Так не будет дублей сообщений из Telegram в Discord.
5. Перезагрузи плагин.

## Команды

Для игроков (`tgbridgelinker.use`):

- `/tg link` - получить код привязки
- `/tg status` - посмотреть статус привязки
- `/tg unlink` - отвязать свой аккаунт

Для админа (`tgbridgelinker.admin`):

- `/tg reload` - перезагрузить конфиг и ссылки
- `/tg info <ник|tgId|uuid>` - посмотреть данные привязки
- `/tg unlink <ник|tgId|uuid>` - отвязать аккаунт

Алиасы: `/tglink`, `/tglinkadmin`.

## Конфиг

`plugins/TgBridgeLinker/config.yml`:

```yml
code-ttl-seconds: 600
notify-unlinked: true
notify-cooldown-seconds: 60

# Какие чаты Minecraft отправлять в Telegram.
# Пустой список = все чаты.
mc-chat-allowlist:
  - global

forward-as-linked-mc: true
minecraft-format: "&#4DB8D9%mc_name% &#1E6E87› &#8FD3E8%text%"

discord-webhook-url: ""
discord-avatar-url: "https://mc-heads.net/avatar/%uuid%/128.png"
discord-message-format: "%text%\n-# из Telegram"
```

Плейсхолдеры для `minecraft-format` и `discord-message-format`: `%mc_name%`, `%text%`, `%tg_name%`, `%tg_id%`.

## Сборка

В репозитории нет Maven/Gradle wrapper. Компиляция идёт против Paper API и jar tgbridge:

```bash
javac --release 17 -cp "paper-api.jar:tgbridge.jar" -d build/classes src/main/java/dev/lantern/tgbridgelinker/TgBridgeLinkerPlugin.java
cp -r src/main/resources/* build/classes/
jar cf TgBridgeLinker-1.0.0.jar -C build/classes .
```

## Примечания

- Обработчик `/link` в Telegram регистрируется через bot handler tgbridge. У TelegramBot нет API для снятия handler'а, поэтому частые PlugMan reload на живом сервере лучше не делать.
- В webhook-режиме пересылаются текстовые сообщения и обычные плейсхолдеры медиа. Сами файлы в Discord webhook не загружаются.
