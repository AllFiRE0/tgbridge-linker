# TgBridgeLinker

Аддон для Paper и [tgbridge](https://github.com/vanutp/tgbridge), который связывает Telegram-аккаунты с Minecraft-аккаунтами.

## Что делает

- Не пропускает в игровой чат сообщения из Telegram, если аккаунт не привязан.
- Выдаёт игроку код в игре (`/tg link`). Игрок отправляет `/link CODE` боту в Telegram, и привязка готова.
- Пересылает сообщения привязанного Telegram-аккаунта от имени Minecraft-ника.
- Может отправлять сообщения в Discord через webhook с именем и скином Minecraft-аккаунта.
- Поддерживает Telegram-команды бота (`/playerinfo`, `/inv`, `/ender`, `/item`, `/playerlist`) и кнопки меню.
- Может обрабатывать плейсхолдеры InteractiveChat (`[item]`, `[inv]`, `[ender]`) и отправлять рендеры в Telegram.
- Может заменять упоминания вида `!@Ник` на Telegram-упоминание привязанного игрока.

Привязка хранится по Telegram ID, поэтому смена username в Telegram её не ломает.

## Требования

- Paper (или форк Paper) 1.19+
- Установленный [tgbridge](https://modrinth.com/plugin/tgbridge)
- Для рендера `[item]/[inv]/[ender]` и расширенных функций: InteractiveChat / InteractiveChatDiscordSrvAddon / PlaceholderAPI (по необходимости)

## Установка

1. Положи jar в `plugins/`.
2. Запусти сервер один раз, чтобы появились файлы конфигурации (`config.yml`, `menus.yml`).
3. Настрой `config.yml`.
4. Если используешь webhook-режим для Discord, поставь `integrations.discord.toDiscordFmt: ""` в конфиге tgbridge. Так не будет дублей сообщений из Telegram в Discord.
5. Перезагрузи плагин.

## Команды в игре

Для игроков (`tgbridgelinker.use`):

- `/tg link` - получить код привязки
- `/tg status` - посмотреть статус привязки
- `/tg unlink` - отвязать свой аккаунт

Для админа (`tgbridgelinker.admin`):

- `/tg reload` - перезагрузить конфиг и ссылки
- `/tg info <ник|tgId|uuid>` - посмотреть данные привязки
- `/tg unlink <ник|tgId|uuid>` - отвязать аккаунт

Алиасы: `/tglink`, `/tglinkadmin`.

## Telegram

Привязка:
- в игре: `/tg link`
- в Telegram: `/link CODE`

Команды Telegram-бота настраиваются в `config.yml` (`telegram-bot`, `telegram-commands`). Для отдельного бота лучше указать отдельный token, чтобы не было конфликта с polling у tgbridge.

## Конфиг

Основные параметры (`config.yml`):

```yml
code-ttl-seconds: 600
notify-unlinked: true
notify-cooldown-seconds: 60

mc-chat-allowlist:
  - global

forward-as-linked-mc: true
minecraft-format: "&#4DB8D9%mc_name% &#1E6E87► &#8FD3E8%text%"

discord-webhook-url: ""
discord-avatar-url: "https://mc-heads.net/avatar/%uuid%/128.png"
discord-message-format: "%text%\n-# из Telegram"
```

Дополнительно в конфиге настраиваются:
- отдельный Telegram-бот (`telegram-bot`)
- команды `/playerinfo`, `/inv`, `/ender`, `/item`, `/playerlist` (`telegram-commands`)
- упоминания `!@Ник` и обработка `[item]/[inv]/[ender]` (`interactive`)

Плейсхолдеры для форматов сообщений: `%mc_name%`, `%text%`, `%tg_name%`, `%tg_id%`.

## Сборка

В проекте есть `pom.xml` (Maven).

```bash
mvn clean package
```

Готовый jar появится в `target/`.

## Примечания

- Обработчик `/link` в Telegram регистрируется через bot handler tgbridge. У TelegramBot нет API для снятия handler'а, поэтому частые PlugMan reload на живом сервере лучше не делать.
- В webhook-режиме пересылаются текстовые сообщения и плейсхолдеры медиа. Сами файлы в Discord webhook не загружаются.
