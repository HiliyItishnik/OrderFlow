# OrderFlow

OrderFlow — серверная часть интернет-магазина на Java. Проект охватывает весь путь заказа от корзины до доставки. Главная задача — согласовать работу склада и платёжного сервиса, когда покупатели одновременно оформляют заказы или связь с провайдером оплаты прерывается.

[План разработки](docs/roadmap.md) включает 200 пунктов и 24 обязательных сценария проверки. Номера этапов в ранних коммитах могут отличаться от исходного плана.

[API Gateway](#api-gateway) проверяет [JWT Access Token](#проверка-access-token) и направляет запросы [регистрации](#регистрация-пользователей), [входа](#вход-и-выдача-jwt), [обновления токенов](#обновление-токенов) и [выхода](#выход-из-сессии) в Auth Service.

## Проверка сборки

Для сборки используйте JDK 21 или более новый JDK с поддержкой `--release 21`. Этот параметр ограничивает версию языка, доступные API Java и формат байткода уровнем Java 21.

Выполните команду из корня репозитория. При первом запуске Maven Wrapper загрузит Maven 3.10.0, поэтому потребуется доступ к Maven Central.

| Оболочка | Команда |
| --- | --- |
| Windows PowerShell | `.\mvnw.cmd verify` |
| Linux, macOS или Git Bash | `./mvnw verify` |

Команда проверяет родительский POM и собирает все модули. Для сборки отдельного модуля и его зависимостей из репозитория укажите каталог в параметре `-pl` и добавьте `-am`. Например, для Order Service в PowerShell выполните `.\mvnw.cmd -pl order-service -am verify`.

## API Gateway

[API Gateway](api-gateway/src/main/java/io/orderflow/gateway/ApiGatewayApplication.java) использует Spring Cloud Gateway, WebFlux и Reactor Netty. Для запуска нужны JDK 21, [открытый ключ Access Token](#ключи-jwt) и Redis. После настройки [переменных окружения](#переменные-окружения) выполните `docker compose up -d --wait redis`. Для регистрации, входа, обновления токенов и выхода запустите также [Auth Service](#auth-service) в отдельном терминале.

Соберите шлюз из корня проекта в PowerShell командой `.\mvnw.cmd -pl api-gateway -am clean verify`. В Linux, macOS или Git Bash используйте `./mvnw -pl api-gateway -am clean verify`. Тесты генерируют временный ключ. Передайте шлюзу параметры JWT и Redis из `.env` в формате `KEY=value` без кавычек.

```powershell
Get-Content .env | ForEach-Object {
    if ($_ -match '^(AUTH_JWT_ACCESS_PUBLIC_KEY|AUTH_JWT_ISSUER|REDIS_HOST|REDIS_PORT|REDIS_PASSWORD)=(.+)$') {
        Set-Item -Path "Env:$($Matches[1])" -Value $Matches[2]
    }
}
```

Запустите JAR в том же терминале из корня проекта.

```sh
java -jar api-gateway/target/api-gateway-0.1.0-SNAPSHOT.jar
```

Откройте [проверку состояния](http://127.0.0.1:8080/actuator/health) или выполните в другом терминале команду

```sh
curl -i -H "Correlation-ID: gateway-041" http://127.0.0.1:8080/actuator/health
```

В Windows PowerShell используйте `curl.exe`. Ожидается HTTP 200 с телом `{"status":"UP"}` и одним заголовком `Correlation-ID: gateway-041`. Если порт 8080 занят, добавьте к запуску JAR `--server.port=18080` и измените порт в запросе. Для остановки нажмите Ctrl+C.

### Маршруты к Auth Service

[Маршруты `auth-service` и `current-user`](api-gateway/src/main/resources/application.yaml) пересылают на `http://127.0.0.1:8081` четыре публичных POST-запроса и защищённый GET-запрос профиля. Путь, параметры запроса и JSON сохраняются. Используйте адреса без завершающего слеша.

| Через шлюз | Назначение |
| --- | --- |
| `POST http://127.0.0.1:8080/api/v1/auth/register` | Регистрация |
| `POST http://127.0.0.1:8080/api/v1/auth/login` | Вход |
| `POST http://127.0.0.1:8080/api/v1/auth/refresh` | Обновление токенов |
| `POST http://127.0.0.1:8080/api/v1/auth/logout` | Выход из сессии |
| `GET http://127.0.0.1:8080/api/v1/users/me` | [Текущий профиль](#текущий-профиль) |

Если Auth Service слушает другой порт, перед запуском шлюза задайте переменную окружения процесса, например `$env:AUTH_SERVICE_URL = 'http://127.0.0.1:18081'` в PowerShell. Укажите адрес без пути. Адрес маршрута можно менять независимо от значения `AUTH_JWT_ISSUER`.

Проверка `/actuator/health` на порту 8080 показывает состояние самого шлюза. Для проверки Auth Service используйте его порт. [Интеграционные тесты](api-gateway/src/test/java/io/orderflow/gateway/ApiGatewayApplicationTest.java) проверяют рабочий маршрут с временным HTTP-сервисом.

### Журнал запросов

[Фильтр Gateway](api-gateway/src/main/java/io/orderflow/gateway/GatewayAccessLog.java) записывает JSON-событие `Gateway request` при завершении запроса, ошибке или разрыве соединения. Для поиска по журналу используйте `correlationId`. Поля `httpMethod`, `httpPath`, `httpStatus` и `durationMs` показывают метод, путь без параметров, статус и время обработки в миллисекундах. Заголовки авторизации, параметры запроса и содержимое тела в запись не входят.

Поле `routeId` содержит имя маршрута или `unmatched`, если шлюз не выбрал маршрут, например при отказе в доступе. Поле `outcome` отражает завершение реактивной цепочки. При отмене запроса до отправки статуса в журнале сохраняются `cancelled` и код `0`.

### Ограничение запросов через Redis

Шлюз учитывает только запросы, которые прошли проверку доступа и попали на маршрут к микросервису. Публичные запросы Auth Service используют общий лимит на IP соединения (`GATEWAY_PUBLIC_LIMIT`, 30 запросов в минуту). У защищённых запросов лимит на UUID из проверенного JWT (`GATEWAY_USER_LIMIT`, 120 в минуту). Оба лимита должны быть положительными. Заголовки `Forwarded`, `X-Forwarded-For` и `X-User-Id` не выбирают счётчик. За обратным прокси публичные запросы разделят лимит его IP.

Первый запрос открывает фиксированное окно на 60 секунд. [Атомарный скрипт Redis](api-gateway/src/main/java/io/orderflow/gateway/RedisRequestQuota.java) разделяет счётчики между экземплярами шлюза с одинаковым префиксом `GATEWAY_QUOTA_NAMESPACE`. Отказы не продлевают окно. При превышении лимита клиент получает HTTP 429 с `Retry-After` в секундах. Когда проверка Redis недоступна, шлюз возвращает HTTP 503. В обоих случаях запрос не пересылается.

### CORS для браузера

[Настройки CORS](api-gateway/src/main/java/io/orderflow/gateway/GatewayCorsConfig.java) действуют на `/api/v1/**`. По умолчанию разрешены `http://localhost:3000` и `http://127.0.0.1:3000`. Для другого клиента задайте переменную окружения процесса Gateway, например `GATEWAY_CORS_ORIGINS=https://shop.example.org,https://admin.example.org`. Указывайте точные адреса со схемой и при необходимости портом, без пути и масок.

Шлюз обрабатывает предварительные запросы `OPTIONS` до проверки JWT. Браузер может кешировать разрешение 600 секунд. Для запросов к защищённому API нужен Bearer-токен. Разрешены методы GET, HEAD, POST, PUT, PATCH и DELETE. Клиенту доступны заголовки ответа `Correlation-ID`, `Location`, `ETag`, `Retry-After` и `WWW-Authenticate`. Передача cookie в кросс-доменных запросах отключена.

### Проверка Access Token

Без Access Token доступны только `GET /actuator/health` и четыре POST-маршрута из таблицы. На этих маршрутах шлюз игнорирует Bearer-токен, поэтому истёкший Access Token не мешает обновлению. На остальных маршрутах передавайте заголовок `Authorization: Bearer <accessToken>`.

[Spring Security](api-gateway/src/main/java/io/orderflow/gateway/security/GatewaySecurityConfig.java) проверяет подпись RS256 локально с помощью открытого ключа `AUTH_JWT_ACCESS_PUBLIC_KEY`. Шлюз и Auth Service должны использовать одинаковый `AUTH_JWT_ISSUER`. Закрытые ключи доступны только Auth Service.

[Валидатор](shared/common-security/src/main/java/io/orderflow/common/security/AccessTokenValidator.java) проверяет издателя, аудиторию `orderflow-api`, назначение `access`, время выдачи, срок действия, UUID пользователя и токена, а также формат ролей. Роли из `roles` становятся полномочиями Spring Security без дополнительного префикса. Шлюз не запрашивает актуальные роли и статус пользователя в базе при каждом обращении.

### Доступ по ролям (RBAC)

Шлюз применяет первое подходящее правило. Роли берутся только из проверенного JWT. Клиентский заголовок `X-User-Roles` не влияет на решение.

| Маршрут | Методы | Доступ |
| --- | --- | --- |
| `/actuator/health` | GET | Публичный |
| `/api/v1/auth/register`, `/api/v1/auth/login`, `/api/v1/auth/refresh`, `/api/v1/auth/logout` | POST | Публичный |
| `/actuator/**`, `/api/v1/admin/**` | Все остальные запросы к этим путям | `ROLE_ADMIN` |
| `/api/v1/products/**`, `/api/v1/categories/**` | GET, HEAD | `ROLE_USER` или `ROLE_ADMIN` |
| Те же пути каталога | Остальные методы | `ROLE_ADMIN` |
| Остальные пути | Все | `ROLE_USER` или `ROLE_ADMIN` |

Правила для каталога и административного API подготовлены заранее. Они не добавляют маршрутов к микросервисам и не открывают скрытые точки доступа Actuator. Если проверка пройдена, но маршрут отсутствует, шлюз возвращает HTTP 404. Принадлежность конкретного ресурса пользователю должен проверять соответствующий микросервис.

После [входа](#вход-и-выдача-jwt) проверьте доступ к списку ссылок Actuator в PowerShell 7.

```powershell
$headers = @{Authorization = "Bearer $($tokens.accessToken)"}
(Invoke-WebRequest -Uri http://127.0.0.1:8080/actuator -Headers $headers -SkipHttpErrorCheck).StatusCode
```

Для `ROLE_ADMIN` ожидается HTTP 200. Пользователь с выданной при регистрации ролью `ROLE_USER` получит HTTP 403 (`FORBIDDEN`). Такой же отказ на всех защищённых маршрутах получит владелец действительного токена с пустым списком ролей или только с неизвестными ролями.

Если Access Token отсутствует, недействителен или вместо него передан Refresh Token, шлюз вернёт HTTP 401 (`UNAUTHORIZED`) с заголовком `WWW-Authenticate: Bearer`. Обе ошибки содержат `Correlation-ID` и тело `application/problem+json`.

### Передача пользователя в микросервисы

На защищённых маршрутах [фильтр шлюза](api-gateway/src/main/java/io/orderflow/gateway/security/UserHeadersFilter.java) заменяет входящий `Authorization` одним заголовком `Bearer` с проверенным Access Token. На публичных маршрутах шлюз удаляет `Authorization`, поэтому просроченный токен не попадает в Auth Service. Принимающий сервис проверяет JWT повторно через [AccessTokens.decoder](shared/common-security/src/main/java/io/orderflow/common/security/AccessTokens.java), используя открытый ключ и ожидаемого издателя.

Шлюз также формирует два заголовка с данными пользователя. Имена определены в [UserHeaders](shared/common-security/src/main/java/io/orderflow/common/security/UserHeaders.java) модуля `common-security`.

| Заголовок | Источник и формат | Пример |
| --- | --- | --- |
| `X-User-Id` | UUID пользователя из `sub` | `550e8400-e29b-41d4-a716-446655440000` |
| `X-User-Roles` | Роли из `roles` через запятую без пробелов и повторов. | `ROLE_ADMIN,ROLE_USER` |

Шлюз удаляет все переданные клиентом значения этих заголовков. На публичных маршрутах регистрации, входа, обновления токенов и выхода оба заголовка отсутствуют. Чтобы однозначно разделять роли, шлюз принимает имена длиной от 1 до 64 символов из заглавных латинских букв, цифр, точки, дефиса и подчёркивания. Некорректное имя роли приводит к HTTP 401.

Микросервис может доверять этим заголовкам только при подтверждённом источнике запроса. Если клиент может вызвать сервис в обход шлюза, одних заголовков для авторизации недостаточно. На защищённом маршруте профиля Auth Service сам проверяет JWT. Передачу данных на этом маршруте проверяет [интеграционный тест](api-gateway/src/test/java/io/orderflow/gateway/ApiGatewayApplicationTest.java).

## Auth Service

Для запуска [Auth Service](auth-service/src/main/java/io/orderflow/auth/AuthServiceApplication.java) нужны JDK 21 и PostgreSQL. Из корня репозитория соберите приложение вместе с `common-web`. Локально тесты запускают миграции на H2 в режиме PostgreSQL без Docker. В GitHub Actions те же тесты используют отдельный PostgreSQL 17.

| Оболочка | Команда сборки |
| --- | --- |
| PowerShell | `.\mvnw.cmd -pl auth-service -am clean verify` |
| Linux, macOS или Git Bash | `./mvnw -pl auth-service -am clean verify` |

Подготовьте [файл `.env`](#переменные-окружения) и запустите PostgreSQL и приложение из корня проекта. Для этой команды используйте в `.env` простые записи `KEY=value` без кавычек, как в шаблоне. Spring читает файл как Java Properties.

```sh
docker compose up -d --wait postgres
java -jar auth-service/target/auth-service-0.1.0-SNAPSHOT.jar "--spring.config.additional-location=file:./.env[.properties]"
```

Сервис подключается к `auth_db` от имени `auth_user`. Если запускаете приложение из IDE, задайте `AUTH_DB_PASSWORD`, `AUTH_JWT_ACCESS_PRIVATE_KEY` и `AUTH_JWT_REFRESH_PRIVATE_KEY` из `.env` в окружении процесса. По умолчанию используются `POSTGRES_HOST=127.0.0.1` и `POSTGRES_PORT=15432`.

При старте Liquibase читает [список миграций](auth-service/src/main/resources/db/changelog/db.changelog-master.yaml) и создаёт схему `auth` с четырьмя таблицами. Hibernate проверяет соответствие таблиц сущностям при запуске.

| Таблица | Назначение |
| --- | --- |
| `auth.users` | JPA генерирует UUID. Сущность хранит email в нижнем регистре без пробелов по краям и принимает готовый хеш пароля. По умолчанию пользователь активен. При сохранении сущность задаёт обе временные метки, при обновлении строки меняет только `updated_at` из них. |
| `auth.roles` | База генерирует числовой идентификатор роли. Имя роли должно быть уникальным и в верхнем регистре. |
| `auth.user_roles` | Пользователь может иметь несколько ролей. Составной первичный ключ исключает повторное назначение. Удаление пользователя очищает его назначения. Перед удалением роли её нужно отозвать у всех пользователей. |
| `auth.refresh_sessions` | Одна строка на вход. Содержит идентификаторы сессии, пользователя и текущего Refresh Token, хеш SHA-256 полного Refresh Token и срок действия. Сам JWT в базу не записывается. При удалении пользователя база удаляет все его сессии. |

Связью Many-to-Many управляет [User](auth-service/src/main/java/io/orderflow/auth/entity/User.java). Передавайте в `assignRole` и `revokeRole` уже сохранённые [Role](auth-service/src/main/java/io/orderflow/auth/entity/Role.java). Роли загружаются лениво, поэтому читайте и изменяйте их внутри транзакции. Повторное назначение той же роли возвращает `false`.

[UserRepository](auth-service/src/main/java/io/orderflow/auth/repository/UserRepository.java) ищет пользователя по email через `findByEmail` и проверяет наличие записи через `existsByEmail`. Для чтения ролей за пределами транзакции используйте `findWithRolesByEmail`. Этот метод загружает роли сразу и возвращает пользователя даже при пустом наборе ролей.

[RoleRepository](auth-service/src/main/java/io/orderflow/auth/repository/RoleRepository.java) предоставляет методы `findByName` и `existsByName`. Оба репозитория используют точное совпадение. Перед поиском уберите пробелы по краям, приведите email к нижнему регистру, а имя роли к верхнему.

[Миграция 005](auth-service/src/main/resources/db/changelog/changes/005-seed-base-roles.sql) добавляет в `auth.roles` две базовые роли — `ROLE_USER` и `ROLE_ADMIN`. Она не создаёт пользователей и не назначает им роли. Идентификаторы генерирует база, поэтому ищите роли по имени. Перед откатом этой миграции нужно отозвать обе роли у всех пользователей.

Для изменения схемы добавляйте новые миграции. В тестовом профиле Liquibase применяет изменения, откатывает их и применяет снова. Для `AUTH_TEST_DB_URL` используйте только отдельную тестовую базу.

Проверить историю после запуска можно командой

```sh
docker compose exec postgres psql -U auth_user -d auth_db -c "SELECT id, author, exectype FROM public.databasechangelog;"
```

По умолчанию сервис доступен только на этом компьютере. Откройте [проверку состояния](http://127.0.0.1:8081/actuator/health) и убедитесь, что ответ содержит `{"status":"UP"}`. Доступны [Swagger UI](http://127.0.0.1:8081/swagger-ui.html) и [OpenAPI JSON](http://127.0.0.1:8081/v3/api-docs).

Если порт занят, добавьте к команде запуска `--server.port=18081` и используйте этот порт в адресах. Для остановки нажмите Ctrl+C в терминале приложения.

### Регистрация пользователей

Отправьте `POST /api/v1/auth/register` с JSON в Swagger UI или выполните в PowerShell команду с тестовыми данными. Примеры ниже используют шлюз на порту 8080. Для прямого обращения к Auth Service замените порт на 8081.

```powershell
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8080/api/v1/auth/register `
    -ContentType 'application/json' -Body '{"email":"Buyer@example.org","password":"example-only-038"}'
```

Сервис убирает пробелы по краям email, переводит адрес в нижний регистр и проверяет формат и длину до 254 символов. Пароль должен содержать минимум 8 символов, занимать не более 72 байт в UTF-8 и содержать хотя бы один непробельный символ. Пробелы в пароле сохраняются.

| HTTP | Результат |
| --- | --- |
| `201 Created` | В ответе только `id` (UUID) и нормализованный `email`. Сервер создаёт активного пользователя и назначает только `ROLE_USER` в одной транзакции. |
| `400 Bad Request` | При нарушении правил валидации ответ содержит код `VALIDATION_FAILED` и массив `errors` с полями и причинами. |
| `409 Conflict` | Код `EMAIL_ALREADY_EXISTS` означает, что адрес уже занят. При одновременных запросах с одним адресом уникальность гарантирует ограничение `uq_users_email`. |

### Вход и выдача JWT

После регистрации отправьте `POST /api/v1/auth/login` с email и паролем. [AccountDetailsService](auth-service/src/main/java/io/orderflow/auth/login/AccountDetailsService.java) загружает учётную запись по нормализованному email. Spring Security проверяет пароль через BCrypt и удаляет учётные данные из результата аутентификации. Перед открытием сессии сервис повторно проверяет активность пользователя по UUID.

Пример PowerShell использует тестовую учётную запись из предыдущего раздела и выводит только тип и сроки действия токенов.

```powershell
$tokens = Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8080/api/v1/auth/login `
    -ContentType 'application/json' -Body '{"email":"buyer@example.org","password":"example-only-038"}'
$tokens | Select-Object tokenType, expiresIn, refreshExpiresIn
```

При успешном входе сервис возвращает HTTP 200 и JSON с `tokenType=Bearer`, двумя JWT и сроками действия в секундах. Заголовок `Cache-Control: no-store` запрещает кеширование ответа.

| Поле JWT в ответе | Срок по умолчанию | Переменная | `token_use` | `aud` |
| --- | --- | --- | --- | --- |
| `accessToken` | `expiresIn` = 900 (15 минут) | `AUTH_JWT_ACCESS_TTL` | `access` | `orderflow-api` |
| `refreshToken` | `refreshExpiresIn` = 604800 (7 дней) | `AUTH_JWT_REFRESH_TTL` | `refresh` | `auth-service` |

Для сроков указывайте единицы времени, например `15m` и `7d`. Access Token должен действовать хотя бы секунду и меньше, чем Refresh Token. Издатель `AUTH_JWT_ISSUER` по умолчанию равен `http://127.0.0.1:8081`. Каждый токен содержит UUID пользователя в `sub`, уникальный `jti`, время выдачи `iat` и истечения `exp`. Access Token содержит актуальные на момент выдачи роли в `roles`. Refresh Token содержит идентификатор сессии `sid`.

Неверный формат email или пустой пароль приводит к HTTP 400. Неизвестный адрес, неверный пароль и отключённая учётная запись дают одинаковый HTTP 401 с кодом `INVALID_CREDENTIALS`.

### Обновление токенов

Отправьте `POST /api/v1/auth/refresh` с полем `refreshToken` в JSON. В PowerShell используйте переменную `$tokens` из примера входа. Присвойте ей ответ целиком, чтобы при следующем обмене использовать новый Refresh Token.

```powershell
$tokens = Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8080/api/v1/auth/refresh `
    -ContentType 'application/json' -Body (@{refreshToken = $tokens.refreshToken} | ConvertTo-Json)
$tokens | Select-Object tokenType, expiresIn, refreshExpiresIn
```

| HTTP | Результат |
| --- | --- |
| `200 OK` | Новая пара токенов в формате ответа на вход. Сервис заново читает роли, сохраняет `sid`, меняет оба `jti` и отсчитывает оба срока заново. |
| `400 Bad Request` | Проверьте JSON. Поле `refreshToken` обязательно и ограничено 4096 символами. |
| `401 Unauthorized` | При коде `INVALID_REFRESH_TOKEN` войдите снова. Токен или сессия недействительны. Старые сессии без хеша до миграции 007 требуют нового входа. |

**Отправляйте один запрос обновления на сессию за раз.** После проверки подписи, назначения и срока действия JWT сервис блокирует строку сессии до конца транзакции. Он сверяет идентификатор и хеш токена и атомарно заменяет их при ротации. При двух одновременных запросах с одним токеном только первый получит новую пару. Второй запрос с использованным токеном закроет эту сессию, и обновить даже новую пару будет нельзя. Другие входы останутся активными. Если ответ потерян, войдите снова.

При попытке обновления от отключённого пользователя сервис закрывает сессию. При следующем входе сервис удаляет истёкшие сессии этого пользователя. Закрытие сессии останавливает дальнейший обмен и не отзывает уже выданные Access Token.

### Текущий профиль

После входа запросите профиль через Gateway в PowerShell.

```powershell
Invoke-RestMethod -Uri http://127.0.0.1:8080/api/v1/users/me -Headers @{Authorization = "Bearer $($tokens.accessToken)"}
```

[GET /api/v1/users/me](auth-service/src/main/java/io/orderflow/auth/profile/ProfileController.java) доступен с `ROLE_USER` или `ROLE_ADMIN`. Gateway передаёт Bearer-токен в Auth Service, где подпись и содержимое токена проверяются повторно. UUID берётся из `sub`, клиентские заголовки не выбирают профиль.

Ответ HTTP 200 содержит только `id`, `email` и массив `roles` из базы. Новые полномочия для остальных маршрутов появятся после обновления Access Token или повторного входа. Недействительный или отсутствующий Access Token даёт HTTP 401. Заблокированный или удалённый профиль даёт HTTP 403.

### Выход из сессии

Отправьте `POST /api/v1/auth/logout` с текущим Refresh Token. Access Token для выхода не требуется.

```powershell
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8080/api/v1/auth/logout `
    -ContentType 'application/json' -Body (@{refreshToken = $tokens.refreshToken} | ConvertTo-Json)
Remove-Variable tokens
```

Сервис проверяет подпись, назначение и срок токена, блокирует и удаляет сессию по `sid` и `sub`. Действительный Refresh Token, который клиент успел заменить при параллельном обновлении, закрывает всю эту сессию. Другие входы сохраняются. Выданные Access Token действуют до истечения их срока, поэтому после выхода удалите обе локальные копии токенов.

Успешный и повторный запросы возвращают HTTP 204 без тела. Недействительный токен тоже даёт 204, не изменяя сессии. Пустое поле, строка длиннее 4096 символов или некорректный JSON дают HTTP 400.

### Проверка авторизации

[Интеграционный сценарий](infrastructure/tests/auth-flow.ps1) запускает собранные JAR на временных портах с отдельными RSA-ключами. Он проверяет регистрацию, конфликт email, вход, доступ к профилю, ротацию, повторный выход и отказ после отзыва. Дополнительно проверяются CORS, подмена заголовков, запрет записи в каталог и независимость лимитов двух пользователей после обновления JWT. GitHub Actions выполняет сценарий после сборки. Для ручной проверки используйте отдельные тестовые базы, поскольку сценарий применяет миграции и создаёт двух пользователей.

В PowerShell 7 после `.\mvnw.cmd verify` укажите адрес тестовой PostgreSQL с базой `auth_db` и пользователем `auth_user`. Ниже использован пример порта. При необходимости задайте пароль в `AUTH_TEST_DB_PASSWORD` вместо тестового значения `test`.

```powershell
$env:AUTH_TEST_DB_URL = 'jdbc:postgresql://127.0.0.1:25432/auth_db'
$env:REDIS_TEST_PORT = '26379'
./infrastructure/tests/auth-flow.ps1
```

Укажите порт отдельного тестового Redis в `REDIS_TEST_PORT` и при необходимости пароль в `REDIS_TEST_PASSWORD`. При наличии порта Maven запускает конкурентный тест лимитера. В GitHub Actions Redis запускается автоматически.

### Защита Auth Service

[SecurityConfig](auth-service/src/main/java/io/orderflow/auth/config/SecurityConfig.java) разрешает регистрацию, вход, обмен Refresh Token, выход и GET-запросы к `/actuator/health`, Swagger UI и OpenAPI без Access Token. Остальные маршруты требуют аутентификации. Spring Security не создаёт стандартного пользователя и не сохраняет аутентификацию в HTTP-сессии.

Для закрытого GET-запроса без аутентификации сервис возвращает HTTP 401. Из проверки CSRF исключены только POST-запросы на `/api/v1/auth/register`, `/api/v1/auth/login`, `/api/v1/auth/refresh` и `/api/v1/auth/logout`. Остальные POST-запросы без CSRF-токена получают HTTP 403. Оба ответа используют формат `application/problem+json`.

Для работы с паролями внедряйте `PasswordEncoder`. Сервис использует `BCryptPasswordEncoder` с параметром сложности 12. Перед созданием `User` передайте пароль в `encode` и сохраните только полученный хеш. Для проверки используйте `matches(rawPassword, storedHash)`. При каждом вызове `encode` BCrypt генерирует новую соль.

## Общие библиотеки

### Проверка общих компонентов

Для запуска тестов всех трёх библиотек выполните из корня проекта в PowerShell:

```powershell
.\mvnw.cmd -pl "shared/common-web,shared/common-security,shared/common-events" -am test
```

В Bash замените `.\mvnw.cmd` на `./mvnw`. Docker для этой проверки не нужен. HTTP-тесты запускают временный сервер на свободном порту `127.0.0.1`.

| Модуль | Что проверяют тесты |
| --- | --- |
| `common-web` | HTTP-ошибки, валидацию, передачу Correlation-ID при параллельных вызовах, JSON-логи, OpenAPI и Swagger UI |
| `common-security` | Отсутствие Spring MVC и WebFlux в зависимостях библиотеки |
| `common-events` | Формат JSON, обязательные поля, сохранение идентификаторов и точности времени события |

Отчёты Maven Surefire находятся в каталоге `target/surefire-reports` каждого модуля.

### Common Events

[common-events](shared/common-events/pom.xml) содержит общий формат события [EventEnvelope<T>](shared/common-events/src/main/java/io/orderflow/common/events/EventEnvelope.java). Модуль работает без Spring и Kafka. Чтобы подключить его, добавьте в `dependencies` сервиса:

```xml
<dependency>
    <groupId>io.orderflow</groupId>
    <artifactId>common-events</artifactId>
</dependency>
```

Для нового события передайте тип, версию схемы, идентификатор агрегата, текущий `correlationId` и данные события. Например, для заказа:

```java
record OrderCreated(String orderId) {}

var payload = new OrderCreated("order-1001");
var event = EventEnvelope.create("OrderCreated", 1, payload.orderId(), "request-505", payload);
```

Пример JSON:

```json
{
  "eventId": "cda90608-e865-4b71-9c55-3ffae7e36d25",
  "eventType": "OrderCreated",
  "eventVersion": 1,
  "aggregateId": "order-1001",
  "correlationId": "request-505",
  "occurredAt": "2026-12-12T10:00:00Z",
  "payload": {"orderId": "order-1001"}
}
```

- `eventId` — UUID отдельного события. При повторной отправке используйте исходное событие, чтобы сохранить его идентификатор и время `occurredAt`.
- `eventType` и `eventVersion` определяют схему `payload`. Нумерация версий начинается с 1. Для данных события предпочтительны неизменяемые объекты.
- `aggregateId` связывает событие с объектом, например заказом. `correlationId` связывает события одного запроса и подчиняется тем же правилам, что и HTTP-заголовок `Correlation-ID`.

Для строкового времени UTC в Jackson 2 зарегистрируйте `JavaTimeModule` и отключите `WRITE_DATES_AS_TIMESTAMPS`. При чтении укажите тип данных через `new TypeReference<EventEnvelope<OrderCreated>>() {}`. Пример проверяется в [EventEnvelopeTest](shared/common-events/src/test/java/io/orderflow/common/events/EventEnvelopeTest.java).

### Common Security

[common-security](shared/common-security/pom.xml) объединяет [проверку Access Token и преобразование ролей](shared/common-security/src/main/java/io/orderflow/common/security/AccessTokens.java) и константы [заголовков пользователя](#передача-пользователя-в-микросервисы) в пакете `io.orderflow.common.security`. Версию `spring-security-core` задаёт Spring Boot BOM. Модуль не зависит от Spring MVC или WebFlux. Шлюз проверяет JWT, а правила доступа каждый сервис определяет самостоятельно.

Чтобы подключить библиотеку, добавьте в `dependencies` нужного сервиса:

```xml
<dependency>
    <groupId>io.orderflow</groupId>
    <artifactId>common-security</artifactId>
</dependency>
```

Для сборки из корня проекта выполните `.\mvnw.cmd -pl shared/common-security -am verify` в PowerShell или `./mvnw -pl shared/common-security -am verify` в Bash.

### Common Web

[common-web](shared/common-web/pom.xml) — JAR-библиотека для общих HTTP-компонентов в пакете `io.orderflow.common.web`. Она зависит от `spring-web`. Сервисы подключают её по необходимости через раздел `dependencies` своего POM. Версию задаёт родительский POM.

```xml
<dependency>
    <groupId>io.orderflow</groupId>
    <artifactId>common-web</artifactId>
</dependency>
```

Для проверки библиотеки из корня проекта выполните `.\mvnw.cmd -pl shared/common-web -am verify` в PowerShell или `./mvnw -pl shared/common-web -am verify` в Bash.

### OpenAPI и Swagger UI

В веб-сервисе со Spring Boot подключите `common-web` и один стартер springdoc. Версию задаёт BOM в корневом POM. Для Spring MVC добавьте в `dependencies`:

```xml
<dependency>
    <groupId>org.springdoc</groupId>
    <artifactId>springdoc-openapi-starter-webmvc-ui</artifactId>
</dependency>
```

Для WebFlux используйте `springdoc-openapi-starter-webflux-ui` вместо MVC-стартера. После запуска приложения откройте на его порту `/swagger-ui.html` для интерактивного просмотра или `/v3/api-docs` для JSON-спецификации. Сама библиотека HTTP-сервер не запускает.

[Общая конфигурация](shared/common-web/src/main/java/io/orderflow/common/web/OpenApiAutoConfiguration.java) добавляет заголовок `Correlation-ID` к операциям и их ответам. Заголовок документа по умолчанию состоит из `spring.application.name` и суффикса ` API`. Заменить его можно через `orderflow.openapi.title`, а версию `v1` — через `orderflow.openapi.version`.

Для защищённых операций используйте `@SecurityRequirement(name = "bearerAuth")`. Эта аннотация описывает JWT в Swagger UI. Контроль доступа настраивается отдельно в Spring Security. Чтобы сослаться на общую схему ошибки в документации операции, добавьте соответствующий ответ:

```java
@ApiResponse(responseCode = "400", description = "Некорректный запрос",
        content = @Content(mediaType = "application/problem+json",
                schema = @Schema(ref = "#/components/schemas/ApiProblem")))
```

Для отключения обеих точек входа задайте `springdoc.api-docs.enabled=false` и `springdoc.swagger-ui.enabled=false`.

### Сквозной идентификатор HTTP-запроса

При подключении `common-web` Spring Boot автоматически регистрирует фильтр для используемого веб-стека. Клиент может передать один заголовок `Correlation-ID`, например `Correlation-ID: order-42.v1`. Допустимы от 1 до 128 латинских букв, цифр и символов `.`, `_`, `-`. Если заголовок отсутствует, повторяется или не проходит проверку, фильтр создаёт UUID. Итоговый ID возвращается в заголовке ответа.

- **Spring MVC.** Во время обработки запроса ID доступен в атрибуте запроса и SLF4J MDC под ключом `correlationId`. После завершения обработки фильтр восстанавливает прежнее значение MDC.
- **Исходящие вызовы MVC.** Внедряйте `RestClient.Builder` из Spring Boot. Настроенный перехватчик передаёт текущий ID из MDC, заменяя одноимённый заголовок. Вне запроса он использует явно заданный ID или генерирует UUID. При ручном создании клиента через `RestClient.create()` этот перехватчик не подключается.
- **Spring WebFlux.** Фильтр передаёт ID дальше в заголовке запроса и в Reactor Context под ключом `correlationId`. Перед отправкой ответа он оставляет одно значение заголовка, даже если его вернул и нижестоящий сервис.

Этот механизм охватывает HTTP. Передачу контекста в произвольные фоновые потоки и сообщения Kafka нужно настраивать отдельно.

### Структурированные логи

В приложениях Spring Boot с `common-web` и стандартным Logback каждое событие SLF4J выводится в консоль одной строкой JSON в формате Logstash. Задайте `spring.application.name` для каждого сервиса, например `order-service`. Если имя не задано, поле `service` получит значение `orderflow`.

Для полей, по которым нужен поиск, используйте `addKeyValue`:

```java
log.atInfo().addKeyValue("orderId", 42).log("Заказ создан");
```

Пример записи внутри HTTP-запроса:

```json
{"@timestamp":"2026-12-12T19:04:37.718+03:00","@version":"1","message":"Заказ создан","logger_name":"io.orderflow.order.OrderService","thread_name":"http-nio-8084-exec-1","level":"INFO","level_value":20000,"correlationId":"order-42.v1","orderId":42,"service":"order-service"}
```

В MVC фильтр помещает `correlationId` в MDC. В WebFlux Micrometer переносит его из Reactor Context в MDC при смене потока (`spring.reactor.context-propagation=auto`). Вне контекста запроса поле отсутствует. При передаче исключения в логгер стек вызовов записывается в `stack_trace`.

Настройки приложения имеют приоритет над значениями библиотеки. Например, `logging.structured.format.console=ecs` переключает формат на ECS. Не помещайте пароли, токены и полные тела запросов в сообщения, MDC и дополнительные поля.

### Формат ошибок HTTP

В [ApiProblemType](shared/common-web/src/main/java/io/orderflow/common/web/ApiProblemType.java) сервис задаёт постоянный код, HTTP-статус и заголовок ошибки. Метод `create` возвращает новый Spring `ProblemDetail` для каждого запроса. Для ответа используйте статус из `ProblemDetail` и тип содержимого `application/problem+json` по [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457.html).

```java
var notFound = new ApiProblemType("ORDER_NOT_FOUND", HttpStatus.NOT_FOUND, "Order not found");
ProblemDetail problem = notFound.create("Заказ не найден.", URI.create("/api/v1/orders/42"));
```

```json
{
  "type": "/problems/order-not-found",
  "title": "Order not found",
  "status": 404,
  "detail": "Заказ не найден.",
  "instance": "/api/v1/orders/42",
  "code": "ORDER_NOT_FOUND"
}
```

Для обработки ошибки клиент использует стабильный код `code` в формате `UPPER_SNAKE_CASE`. Из него формируется URI типа ошибки `type`. Поле `instance` содержит путь запроса без параметров и фрагмента. Передавайте в `detail` только текст для клиента. Технические сведения и сообщения внутренних исключений оставляйте в серверных логах.

### Глобальный обработчик исключений

В сервисе на Spring MVC с Jackson подключите `common-web` и добавьте `@Import(GlobalExceptionHandler.class)` к классу приложения, если сканирование компонентов не охватывает пакет `io.orderflow.common.web`. Зависимость `spring-webmvc` опциональна. Для реактивного API Gateway этот обработчик не подключается.

Чтобы вернуть ожидаемую ошибку из примера выше, используйте `throw new ApiException(notFound, "Заказ не найден.");`. Текст второго аргумента виден клиенту.

[GlobalExceptionHandler](shared/common-web/src/main/java/io/orderflow/common/web/GlobalExceptionHandler.java) обрабатывает исключения на уровне Spring MVC. Для стандартных ошибок MVC он сохраняет HTTP-статус и заголовки, включая `Allow` при 405 и `Accept` при 415. Неожиданное исключение записывается в журнал, а клиент получает 500 с кодом `INTERNAL_SERVER_ERROR` без текста исключения и стека вызовов.

### Ошибки валидации

В MVC-сервисе подключите `spring-boot-starter-validation`. Для проверки тела запроса используйте `@Valid @RequestBody`, а для вложенных объектов и списков добавьте `@Valid` к соответствующим полям. Для параметров метода ставьте ограничения, например `@Positive`, непосредственно на аргументы контроллера.

При нарушении ограничений запроса обработчик возвращает HTTP 400 и `application/problem+json`. Пример ответа для заказа с некорректным адресом почты и нулевым количеством товара:

```json
{
  "type": "/problems/validation-failed",
  "title": "Validation failed",
  "status": 400,
  "detail": "Проверьте указанные поля запроса.",
  "instance": "/api/v1/orders",
  "code": "VALIDATION_FAILED",
  "errors": [
    {"field": "email", "message": "Некорректный адрес."},
    {"field": "items[0].quantity", "message": "Количество должно быть положительным."}
  ]
}
```

Для одного поля возможны несколько записей. Список отсортирован по имени поля и сообщению. `$` обозначает ошибку всего запроса. Для отсутствующих обязательных параметров и заголовков используется их имя в HTTP-запросе. Сообщения ограничений видны клиенту, поэтому не подставляйте в них введённые значения.

Нечитаемый JSON по-прежнему даёт `BAD_REQUEST`. Если проверку не прошёл результат метода контроллера, клиент получает HTTP 500 без подробностей валидации.

## Локальная инфраструктура

Для запуска пяти сервисов из [compose.yaml](compose.yaml) нужен Docker с Linux-контейнерами и Docker Compose с поддержкой `up --wait`. JDK для этого шага не требуется. Запустите Docker Desktop или Docker Engine и выполните из корня репозитория:

```sh
docker info
docker compose version
```

### Ключи JWT

Перед первым запуском приложений выполните из корня проекта

```sh
java infrastructure/GenerateJwtKeys.java
```

[Генератор](infrastructure/GenerateJwtKeys.java) создаёт каталог `.keys` с двумя разными ключами RSA 3072 бит и открытым ключом проверки Access Token. Если каталог существует, генератор завершится без перезаписи. Git игнорирует каталог и файлы PEM. В тестах ключи создаются временно.

| Переменная | Значение по умолчанию | Кто читает |
| --- | --- | --- |
| `AUTH_JWT_ACCESS_PRIVATE_KEY` | `file:./.keys/access-private.pem` | Auth Service |
| `AUTH_JWT_REFRESH_PRIVATE_KEY` | `file:./.keys/refresh-private.pem` | Auth Service |
| `AUTH_JWT_ACCESS_PUBLIC_KEY` | `file:./.keys/access-public.pem` | API Gateway и сервисы, проверяющие Access Token |

Укажите абсолютные URI `file:`, если рабочий каталог отличается от корня проекта. Поддерживаются закрытые ключи PKCS#8 и открытые X.509 в PEM, минимум 2048 бит. Вне локальной разработки храните закрытые ключи в хранилище секретов с доступом только для Auth Service. После перехода с HS256 старые переменные `AUTH_JWT_ACCESS_SECRET` и `AUTH_JWT_REFRESH_SECRET` больше не используются. Выполните вход заново.

### Переменные окружения

Если `.env` уже существует, сохраните текущие пароли и добавьте только недостающие переменные из [`.env.example`](.env.example). Для первого запуска выберите один из двух способов.

**Автоматически в PowerShell 7.2 и новее.** Блок создаёт `.env` с девятью случайными паролями, путями к [ключам JWT](#ключи-jwt) и портами из шаблона. Команда `New-Item` без `-Force` не перезаписывает существующий файл.

```powershell
$lines = Get-Content .env.example | ForEach-Object {
    if ($_ -match '_(PASSWORD|SECRET)=$') {
        $_ + [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
    } else {
        $_
    }
}
New-Item -Path .env -ItemType File -Value ($lines -join "`n") | Out-Null
```

**Вручную в любой ОС.** Скопируйте `.env.example` в `.env` в корне проекта. Заполните все поля с окончанием `_PASSWORD` разными случайными значениями, например по 64 шестнадцатеричных символа. Compose отклонит конфигурацию с пустым паролем.

- `POSTGRES_PASSWORD` — пароль администратора PostgreSQL.
- `REDIS_PASSWORD` — пароль Redis.
- Семь паролей сервисов перечислены в [таблице PostgreSQL](#postgresql-17).

Git игнорирует `.env`. Храните реальные пароли только в локальном файле. Для проверки используйте `docker compose config --quiet`, поскольку без `--quiet` команда выводит подставленные пароли.

### Запуск и проверка готовности

После заполнения `.env` запустите инфраструктуру из корня проекта и дождитесь готовности всех пяти контейнеров:

```sh
docker compose config --quiet
docker compose up -d --wait --wait-timeout 180
docker compose ps
```

У каждого сервиса в столбце `STATUS` должен появиться статус `healthy`. Compose запускает Kafka UI после первой успешной проверки Kafka.

| Сервис | Условие готовности | Интервал |
| --- | --- | --- |
| PostgreSQL | `pg_isready` подтверждает приём TCP-подключений | 10 с |
| Redis | После авторизации команда `PING` возвращает `PONG` | 10 с |
| Kafka | Брокер отвечает на запрос списка топиков | 30 с |
| Kafka UI | API панели сообщает статус кластера `ONLINE` | 15 с |
| Mailpit | Встроенная команда `/mailpit readyz` завершается успешно | 15 с |

Если сервис остался в состоянии `starting` или перешёл в `unhealthy`, проверьте его логи и результаты последних проверок. Например, для Kafka:

```sh
docker compose logs --tail 100 kafka
docker inspect --format '{{json .State.Health}}' "$(docker compose ps -q kafka)"
```

### Адреса и порты

Все порты опубликованы на `127.0.0.1`. Если порт занят, измените его в `.env` и повторите запуск. Адреса внутри Docker при этом сохраняются.

| Сервис | С компьютера | Из контейнера | Переменная |
| --- | --- | --- | --- |
| PostgreSQL | `127.0.0.1:15432` | `postgres:5432` | `POSTGRES_PORT` |
| Redis | `127.0.0.1:6379` | `redis:6379` | `REDIS_PORT` |
| Kafka | `127.0.0.1:9092` | `kafka:29092` | `KAFKA_PORT` |
| Kafka UI | [Открыть панель](http://127.0.0.1:8090) | `kafka-ui:8080` | `KAFKA_UI_PORT` |
| Mailpit SMTP | `127.0.0.1:1025` | `mailpit:1025` | `MAILPIT_SMTP_PORT` |
| Mailpit UI | [Открыть почту](http://127.0.0.1:8025) | `mailpit:8025` | `MAILPIT_UI_PORT` |

Mailpit доступен в сети `app`, остальные сервисы — в сети `data`. PostgreSQL, Redis и Kafka хранят данные в именованных томах `postgres-data`, `redis-data` и `kafka-data` соответственно.

### PostgreSQL 17

| Сервис | База данных | Владелец | Переменная пароля |
| --- | --- | --- | --- |
| Auth Service | `auth_db` | `auth_user` | `AUTH_DB_PASSWORD` |
| Product Service | `product_db` | `product_user` | `PRODUCT_DB_PASSWORD` |
| Order Service | `order_db` | `order_user` | `ORDER_DB_PASSWORD` |
| Inventory Service | `inventory_db` | `inventory_user` | `INVENTORY_DB_PASSWORD` |
| Payment Service | `payment_db` | `payment_user` | `PAYMENT_DB_PASSWORD` |
| Delivery Service | `delivery_db` | `delivery_user` | `DELIVERY_DB_PASSWORD` |
| Notification Service | `notification_db` | `notification_user` | `NOTIFICATION_DB_PASSWORD` |

Каждому сервису назначена собственная роль с правами на миграции в своей базе. Подключение к базам других сервисов закрыто. Cart Service использует Redis, а API Gateway отдельная база не требуется.

Из корня проекта проверьте конфигурацию, запустите PostgreSQL и проверьте готовность сервера:

```sh
docker compose config --quiet
docker compose up -d postgres
docker compose exec postgres pg_isready -h postgres -U postgres
```

Для подключения с компьютера используйте `127.0.0.1:15432` по умолчанию, а из контейнеров в сети `data` — `postgres:5432`. Начальная база и пользователь — `postgres`. Для интерактивного подключения выполните `docker compose exec postgres psql -h postgres -U postgres -d postgres` и введите пароль из `.env`.

На пустом томе PostgreSQL автоматически выполняет [скрипт создания баз и ролей](infrastructure/postgres/01-services.sh). Если том уже существовал, после обновления `.env` и запуска контейнера выполните:

```sh
docker compose exec postgres sh /docker-entrypoint-initdb.d/01-services.sh
```

Скрипт создаёт недостающие роли и базы и отзывает общие права `PUBLIC` на базы сервисов. Повторный запуск сохраняет данные и пароли существующих ролей. Изменение `.env` само по себе не меняет пароли в PostgreSQL.

### Redis 8.2

Запустите Redis и проверьте подключение. Введите значение `REDIS_PASSWORD` при запросе пароля. Ожидаемый ответ — `PONG`.

```sh
docker compose up -d redis
docker compose exec redis redis-cli --askpass PING
```

С компьютера подключайтесь к `127.0.0.1:6379`, из контейнеров в сети `data` — к `redis:6379`. Переменная `REDIS_PORT` меняет только порт на компьютере. Redis записывает операции в журнал AOF на томе `redis-data` и синхронизирует его с диском раз в секунду.

### Apache Kafka 4.2.2

Один узел KRaft совмещает роли брокера и контроллера. ZooKeeper не требуется. Запустите Kafka и после старта проверьте состояние контроллера:

```sh
docker compose up -d kafka
docker compose exec kafka /opt/kafka/bin/kafka-metadata-quorum.sh --bootstrap-server kafka:29092 describe --status
```

Ожидаемое значение `LeaderId` — `1`. Для `bootstrap.servers` выберите адрес по месту запуска клиента.

| Клиент | Адрес |
| --- | --- |
| Приложение на компьютере | `127.0.0.1:9092` |
| Контейнер в сети `data` | `kafka:29092` |

Если порт 9092 занят, задайте `KAFKA_PORT` в `.env` и повторите запуск. Внутренний адрес останется прежним. Порт контроллера 9093 на хост не публикуется.

Том `kafka-data` хранит сообщения и метаданные KRaft. Сохраняйте значение `CLUSTER_ID` при повторном использовании тома. Конфигурация предназначена для локальной разработки. Трафик передаётся без шифрования и аутентификации, репликация между узлами отсутствует.

### Kafka UI

Выполните `docker compose up -d kafka-ui`. Compose запустит и Kafka, если брокер ещё не работает. Откройте [Kafbat UI](http://127.0.0.1:8090) и дождитесь статуса `ONLINE` у кластера `orderflow`. Панель подключается к брокеру по адресу `kafka:29092` в сети `data`.

- **Topics** — создание и настройка топиков. Откройте топик и вкладку **Messages**, чтобы посмотреть сообщения или отправить тестовое.
- **Consumers** — группы потребителей, их участники и отставание от последних сообщений (lag).

Панель позволяет изменять и удалять данные без авторизации. Порт опубликован только на `127.0.0.1`. Если порт 8090 занят, задайте `KAFKA_UI_PORT` в `.env`, повторите запуск и откройте панель на выбранном порту.

### Mailpit

Запустите `docker compose up -d mailpit` и откройте [локальный почтовый ящик](http://127.0.0.1:8025). Mailpit перехватывает тестовые письма без пересылки внешним получателям. Для просмотра письма выберите его в списке входящих.

| Где запущен Notification Service | `spring.mail.host` | `spring.mail.port` |
| --- | --- | --- |
| На компьютере | `127.0.0.1` | `1025` |
| В контейнере в сети `app` | `mailpit` | `1025` |

Для локального SMTP оставьте авторизацию и TLS выключенными. Порты на компьютере можно переопределить в `.env` через `MAILPIT_SMTP_PORT` и `MAILPIT_UI_PORT`. После изменения повторите запуск. Внутренний адрес `mailpit:1025` останется прежним.

Письма хранятся временно и не сохраняются при пересоздании контейнера.

### Остановка инфраструктуры

Команда `docker compose down` сохраняет именованные тома. Флаг `--volumes` удаляет их вместе с данными.

## Автоматическая проверка сборки

[Maven CI](.github/workflows/ci.yml) запускается в GitHub Actions при отправке изменений в `main` и при открытии или обновлении pull request в `main`. Для ручного запуска выберите **Actions → Maven CI → Run workflow**.

На Ubuntu с Temurin JDK 21 команда `./mvnw --batch-mode --no-transfer-progress clean verify` проверяет стиль кода и собирает все модули. По мере добавления тестов Maven будет запускать их в той же сборке.

## Стиль кода

Редакторы с поддержкой [EditorConfig](.editorconfig) применяют общие настройки форматирования. Для Java используйте четыре пробела на уровень отступа, ограничивайте строки кода 120 символами, ставьте фигурные скобки в условиях и циклах и указывайте классы в импортах явно.

На фазе Maven `validate` Checkstyle проверяет `src/main/java` и `src/test/java` каждого модуля по [общим правилам](config/checkstyle/checkstyle.xml). При нарушениях сборка останавливается. Исправьте указанные строки в редакторе и повторите проверку.

| Проверка | PowerShell | Linux, macOS или Git Bash |
| --- | --- | --- |
| Все модули | `.\mvnw.cmd validate` | `./mvnw validate` |
| Только Order Service | `.\mvnw.cmd -pl order-service validate` | `./mvnw -pl order-service validate` |

## Управление зависимостями

В [родительском POM](pom.xml) секция `dependencyManagement` импортирует два Maven BOM. Свойства `spring-boot.version` и `spring-cloud.version` задают их версии. Дочерние модули объявляют нужные библиотеки в `dependencies` и могут опускать `version` для зависимостей из этих BOM.

Открытая поддержка веток [Spring Boot 3.5.16](https://spring.io/blog/2026/06/25/spring-boot-3-5-16-available-now/) и [Spring Cloud 2025.0.3](https://spring.io/blog/2026/06/11/spring-cloud-2025-0-3-aka-northfields-has-been-released/) завершилась. Перед промышленным развёртыванием стоит перейти на поддерживаемую пару версий.

## Как будет проходить заказ

1. Покупатель регистрируется, входит в систему и добавляет товары из каталога в корзину. Корзина хранится в Redis. Товары на этом этапе остаются доступными другим покупателям.
2. При оформлении заказа Order Service проверяет актуальные цены и сохраняет состав заказа, цены и итоговую сумму.
3. Inventory Service резервирует все позиции в одной транзакции. Если хотя бы одной позиции не хватает, заказ отклоняется без частичного резерва и списания денег.
4. Payment Service запрашивает оплату у имитатора платёжного провайдера. После подтверждения оплаты склад списывает зарезервированные товары, а Order Service подтверждает заказ.
5. Delivery Service оформляет доставку. Покупатель может посмотреть историю статусов заказа и получает уведомления по электронной почте.

При отмене до отправки система освобождает резерв или восстанавливает списанные остатки. Если оплата уже прошла, в процесс отмены входит возврат средств.

## Ключевые сценарии для проверки

| Сценарий | Ожидаемый результат |
| --- | --- |
| 100 покупателей одновременно заказывают по одной единице товара при остатке 5 | При исправной инфраструктуре склад создаёт 5 резервов и отклоняет 95 запросов. Доступный остаток равен нулю. |
| Покупатель повторяет запрос после обрыва связи | С тем же ключом идемпотентности покупатель получает тот же заказ. |
| Провайдер списал деньги, но ответ потерялся | Сервис сверяет статус исходной операции. До выяснения результата система сохраняет резерв и не инициирует новое списание. |
| Оплата отклонена, а команда отмены пришла дважды | Склад возвращает товар в доступный остаток один раз. |
| Kafka недоступна при создании заказа | Событие сохраняется вместе с заказом в PostgreSQL. После восстановления Kafka сервис публикует его из таблицы Outbox. |

## Архитектура

Клиент обращается к API Gateway. Сервисы обмениваются данными через HTTP, а команды и события обработки заказа передают через Apache Kafka. Каждый сервис управляет собственными данными.

| Компонент | Ответственность |
| --- | --- |
| API Gateway | Маршрутизация запросов, проверка JWT, доступ по ролям (RBAC) и ограничение частоты запросов |
| Auth Service | Регистрация, вход, роли и обновление токенов |
| Product Service | Каталог, категории, поиск и цены |
| Cart Service | Корзина покупателя в Redis |
| Order Service | Создание и отмена заказов, история статусов и координация Saga |
| Inventory Service | Учёт остатков, резервирование, списание и возврат товаров |
| Payment Service | Оплата, сверка статуса операций и возврат средств |
| Delivery Service | Оформление и отслеживание доставки |
| Notification Service | Асинхронная отправка писем и повторные попытки при сбоях |

Order Service будет хранить состояние каждого шага **Saga** в PostgreSQL. После перезапуска он сможет продолжить обработку с последнего подтверждённого шага или запустить компенсацию, например освобождение резерва.

Для надёжной публикации сообщений сервисы будут использовать **Transactional Outbox**. Изменение данных и запись исходящего сообщения выполняются в одной транзакции. Поскольку сообщение может прийти повторно, получатель проверяет его идентификатор перед обработкой.

## Планируемый стек

| Область | Технологии |
| --- | --- |
| Приложения и сборка | Java 21, Spring Boot 3, Maven Multi-Module |
| HTTP API и доступ | Spring Web, Spring Cloud Gateway, Spring Security, JWT, OpenAPI |
| Хранение данных | PostgreSQL, Spring Data JPA, Liquibase, Redis |
| Обмен сообщениями и обработка сбоев | Apache Kafka, Resilience4j |
| Тестирование | JUnit 5, Mockito, Testcontainers, WireMock, k6, Mailpit |
| Метрики, логи и трассировка | Micrometer, Prometheus, Grafana, Loki, OpenTelemetry, Tempo |
| Инфраструктура и автоматизация | Docker Compose, GitHub Actions |
