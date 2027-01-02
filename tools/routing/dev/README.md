# Правила ИИ для OpenWrt

В [ai.json](ai.json) каждому сервису соответствует отдельный набор `ai/<имя>.srs`.
`domain` сопоставляет точное имя, `domain_suffix` охватывает также поддомены.
В 37 наборах ИИ у каждого имени один владелец. Сборка обоих каналов останавливается
при повторе имени, пересечении с суффиксом или появлении неразобранного домена
в [базовом наборе](../ai/domain.json), [itdoginfo](https://github.com/itdoginfo/allow-domains/blob/main/Services/google_ai.lst)
или [дополнениях Google](../google_ai/extra.lst).

## Как выбрать маршрут

Откройте «Маршрутизация → Правила прокси», добавьте правило и выберите
сервис и VPN-узел. Если важен постоянный выход, укажите конкретный узел.
Узел с балансировкой на стороне провайдера может менять внешний IP.

Можно выбрать «Все ИИ-сервисы» (`ai.all`) или один из 37 сервисов. Отдельная
строка исключает сервис из всех групп, даже когда её выключили. Удалите её,
чтобы сервис снова использовал группу. Включённые старые группы `ai` (ChatGPT
и Claude) и `google_ai` (десять сервисов Google) сохраняют свой узел или пул
и имеют приоритет перед «Все ИИ-сервисы». Выключенная старая группа не мешает
использовать общий маршрут. Более широкие списки и пользовательские правила
по-прежнему могут охватывать эти адреса.

В stable без новых правил используются прежние объединённые файлы.
При появлении правил из каталога старые группы используют отдельные наборы
сервисов, как в dev. При смене канала сохраняются ключи UCI, а URL и кэш
наборов зависят от канала.

У одного приложения бывают запросы к нескольким сервисам. Если два приложения
обращаются к одному хосту, доменное правило направит оба запроса одинаково.

| Набор | Какие запросы к нему относятся |
| --- | --- |
| `gemini` | Веб, приложения, интеграции с Chrome и Workspace, Gemini API на `generativelanguage.googleapis.com`, в том числе запросы по API-ключу из других программ |
| `aistudio` | Интерфейс AI Studio, MakerSuite и публикации на `*.ai.studio`. Для вызовов Gemini API действует маршрут `gemini` |
| `antigravity` | [Antigravity и Gemini Code Assist](https://antigravity.google/docs/business/networking/), включая `cloudcode-pa`, `daily-cloudcode-pa`, `aicode` и `businessaicode` |
| `flow` | Flow, Flow Music и генерация через `aisandbox-pa.googleapis.com`, даже при запуске из Google Labs |
| `chatgpt` | [ChatGPT, Codex](https://help.openai.com/en/articles/9247338-network-recommendations-for-chatgpt-errors-on-web-and-apps), Sora, OpenAI API и сайты на `*.chatgpt.site` |
| `claude` | [Claude, Claude Code, предпросмотр и MCP](https://code.claude.com/docs/en/desktop#network-access-requirements) |
| `microsoft_copilot` | [Точки входа Copilot](https://learn.microsoft.com/ru-ru/copilot/manage) на `copilot.com`, `copilot.ai`, `copilot.microsoft.com` и `copilot.cloud.microsoft`, а также два отдельных узла Bing. Общий вход Microsoft и остальные приложения Microsoft 365 не включены |
| `github_copilot` | [Узлы Copilot](https://docs.github.com/en/copilot/reference/copilot-allowlist-reference). Для входа на `github.com` действует маршрут GitHub |
| `jetbrains` | [JetBrains AI Assistant и Junie](https://youtrack.jetbrains.com/articles/SUPPORT-A-297), включая Grazie. Общие сайты JetBrains, вход и магазин плагинов не включены |

Для Google выбрали восемь конкретных имён под `clients6.google.com`.
Всю зону и общий узел `firebaseinstallations.googleapis.com` исключили.
Узлы `ogs.google.com` и `clientservices.googleapis.com` из базового списка
остались за Gemini, поэтому его маршрут затронет и другие обращения Google
к ним. То же относится к `edgeservices.bing.com` у [Copilot в Edge](https://learn.microsoft.com/en-us/troubleshoot/microsoft-edge/experience/copilot-chat-loading-issues).
Для [Firefly](https://helpx.adobe.com/business/enterprise/manage-services/configure-services/network-endpoints.html)
выбраны отдельные хосты Adobe и S3. Общие зоны Adobe, Xbox и CDN не добавлены.

## Остальные сервисы

В [services.json](services.json) собраны дополнения для Spotify, GitHub, Epic Games,
Discord, Roblox и TikTok. Для сверки использовались
[списки v2fly](https://github.com/v2fly/domain-list-community/tree/master/data).
При сборке dev из правил GitHub исключаются узлы Copilot, а из правила X исключается
`grok.x.com`. Ограничения протоколов и портов в IP-списках сохраняются.
Сервисы, категории сайтов и общие сети CDN могут использовать одни IP-адреса.
Для таких случаев более точные сервисные правила идут раньше общих.

[Re:filter](https://github.com/1andrevich/Re-filter-lists) загружается из последнего
релиза автора. Доменный набор и IP-набор используются как общее правило с самым
низким приоритетом. Повторно добавлять `community.lst` не требуется. При проверке
релиза `25112026` доменный набор уже покрывал этот список.

## Сверка

28 декабря 2026 года сверили [20 карточек нейросетей Zapret DNS](https://dns.zapret.moe/services.json),
[список зон](https://dns.zapret.moe/zones.json) и [домены Google в v2fly](https://github.com/v2fly/domain-list-community/blob/master/data/google-deepmind).
Правила совпали с 237 из 257 имён в карточках. Это число отражает покрытие
списка. Доступность сервисов через конкретный VPN проверяется отдельно.
