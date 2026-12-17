# Příjem dokladů z Androidu / Приём документов из Android

**Ingest API v1** · Android 0.19.0 · `https://cfo.here/api/ingest/v1`

[Česky](#česky) · [По-русски](#по-русски) · [HTTP a JSON / HTTP и JSON](#http-json)

## Česky

[Otázky pro backend](#otázky-pro-backend) · [Ověření](#jak-ověříme-připravenost)

Dobrý den, prosíme o zprovoznění příjmu účtenek a přijatých faktur z Androidu do účetní aplikace. Mobilní část je připravená a otestovaná proti simulovanému API. Prosíme o kontrolu níže uvedeného kontraktu, doplnění chybějících funkcí na backendu a zpřístupnění testovacího prostředí. Pokud se vaše API liší, pošlete nám prosím příklad skutečné odpovědi bez citlivých údajů.

Přímé odeslání přes API má fungovat bez e-mailu a ručního nahrávání. **Odeslání přes Gmail zůstává samostatnou volbou v telefonu.** Backend pro něj nemusí nic implementovat.

### Co prosíme připravit

- [ ] V **Nastavení → Mobilní aplikace** umožnit vytvoření a zneplatnění tokenu zařízení s předponou `ctl_dev_`. Určit, ke kterým klientům má zařízení přístup.
- [ ] Nastavit Cloudflare Access pro servisní token a ověřit, že se hlavička `Authorization` dostane až k API. Na každé operaci ověřit oprávnění ke konkrétnímu klientovi nebo dávce, včetně dotazu podle samotného `batchId`.
- [ ] Zprovoznit čtyři operace níže. Přijaté soubory bezpečně uložit, přiřadit správnému klientovi a předat ke zpracování. Zajistit opakování bez duplicit.
- [ ] Zpřístupnit testovacího klienta s fiktivními daty. Sdělte nám prosím, kde v účetní aplikaci najdeme přijaté doklady a kdo potvrdí výsledek testu. Přístupové údaje předejte odděleně bezpečným kanálem.

### Kontrakt API

Cesty v tabulce navazují na základní adresu v záhlaví. Všechny požadavky používají HTTPS a [společné hlavičky](#a-headers). API vrací JSON v UTF-8 včetně chyb. Token zařízení ani oba údaje Cloudflare nesmějí být v protokolech, analytice, chybových hlášeních ani tělech odpovědí.

| Operace | Očekávané chování |
|---|---|
| [`GET /clients`](#b-clients) | `200` a objekt s polem `clients`, které obsahuje všechny dostupné klienty. Každý má jedinečné kladné celočíselné `id` a neprázdné `name`. IČ a DIČ posílejte jako řetězce kvůli počátečním nulám. Poskytovatel schránky je `microsoft` nebo `imap`. Prázdný seznam je `{"clients":[]}`. |
| [`POST /clients/{id}/batches`](#c-upload) | Přijme `multipart/form-data`. Po bezpečném uložení vrátí `201`, při opakování `200` s `replayed: true`. V obou případech vrátí [výsledek celé dávky](#d-result) včetně `batchId` a výsledku každého souboru. |
| [`GET /batches/{batchId}`](#e-status) | `200` a detail stejné dávky včetně výsledků příjmu, aktuálních stavů, částí rozdělených PDF, `summary` a `finished`. V cestě je UUID přidělené serverem. |
| [`GET /clients/{id}/batches?limit=20`](#f-history) | `200` a nejvýše 20 posledních dávek klienta od nejnovější. Navrhujeme objekt s polem `batches`. Android umí přečíst také samotné pole. |

Telefon obnovuje seznam při otevření aplikace a tahem dolů. Ukládá ho pro práci offline a vyhledává podle názvu, IČ a zkratky. Klient se vždy vybírá ze seznamu. Adresy schránek neslouží k doručení přes API.

#### Obsah dávky a limity

| Pole formuláře | Pravidlo |
|---|---|
| `files` | 1 až 200 souborů v pořadí odeslání. Pro každý soubor samostatná část se stejným názvem `files`, bez hranatých závorek. |
| `kind` | `receipt` – účtenka, výchozí hodnota. `received` – přijatá faktura. `auto` – typ určí server. Platí pro celou dávku. |
| `note` | Nepovinná poznámka v UTF-8, nejvýše 500 znaků. Prázdné pole může chybět. |
| `clientBatchId` | UUID vytvořené v telefonu jednou pro danou dávku. Musí se shodovat s hlavičkou `Idempotency-Key`. |

Přijímejte PDF, JPEG, PNG a ZIP obsahující tyto formáty. Ověřte skutečný obsah a bezpečně zpracujte ZIP. Android převede HEIC/HEIF na JPEG a spojené stránky jednoho dokladu odešle jako jedno vícestránkové PDF. Server převede každý samostatný obrázek na jedno PDF. Zachovejte pořadí stránek.

Android počítá **50 000 000 bajtů na soubor** a **200 000 000 bajtů na celé tělo požadavku** včetně hranic a polí formuláře. Prosíme ověřit průchod přes Cloudflare, proxy i backend. Limity provozu jsou 120 požadavků za minutu, nejvýše 2 souběžně odesílané dávky a 120 dávek za hodinu.

#### Potvrzení, opakování a stav

1. Server přidělí vlastní UUID `batchId` a vrátí původní `clientBatchId` a `clientId`. Potvrzení odešlete až po trvalém uložení přijatých souborů a výsledku dávky. Po platné odpovědi `201` nebo `200` s `batchId` telefon smaže pracovní kopie z fronty. Originály v archivu zůstanou.
2. Pokud se odpověď ztratí, telefon zopakuje stejnou dávku se stejným klíčem. Vraťte původní `batchId`, stejné výsledky a `replayed: true`. Ani při souběhu nevytvářejte další doklady ani úlohy zpracování. Hodnota `duplicate` označuje již existující doklad v nové dávce. Opakování celé dávky nemění původní `created` na `duplicate`.
3. Vraťte počty `fileCount`, `created`, `duplicates`, `rejected` a pole `items`. Číslujte `position` od nuly. U každé položky uveďte `fileName`, případný `archive`, `outcome` (`created`, `duplicate`, `rejected`), `documentId`, `code` a `reason`. Při odmítnutí přidejte srozumitelný důvod v češtině. Při částečném úspěchu zachovejte výsledky všech položek.
4. `status: "complete"` potvrzuje příjem dávky. Dokončení zpracování oznamuje `finished: true`. V detailu používejte `pending` (čeká), `extracting` (vytěžování), `review` (ke kontrole), `done` (hotovo), `error` (chyba), `split` (rozděleno), `deleted` (smazáno). U `split` vraťte části v `items[].parts` s vlastním stavem. Při otevřeném detailu Android obnovuje nedokončenou dávku přibližně po 20 sekundách.

#### Chyby a reakce telefonu

Vraťte [JSON s poli `error` a `message`](#g-errors). Uživatel uvidí český text `message`. Při přesměrování na `*.cloudflareaccess.com` nebo HTML místo JSON Android upozorní na údaje Cloudflare. Přesměrování nenásleduje.

| HTTP | Co potřebujeme od serveru a co udělá Android |
|---|---|
| `401 invalid_token` | Neplatný nebo zrušený token zařízení. Telefon požádá o nový. |
| `404 client_not_found` | Klient již není dostupný. Telefon obnoví seznam klientů. |
| `413` | **Z této dávky nic neukládejte.** Telefon rozdělí více souborů do menších dávek s novými UUID. Jediný příliš velký soubor musí uživatel zmenšit. |
| `415` | API odmítlo formát požadavku. Telefon oznámí chybu integrace. |
| `429` | Pošlete `Retry-After` v sekundách nebo jako datum HTTP. Telefon počká a použije stejný klíč. |
| `5xx` nebo výpadek sítě | Telefon zopakuje požadavek s exponenciálně rostoucí prodlevou a stejným UUID. |

### Otázky pro backend

**Před prvním společným testem**

1. Je testovací API dostupné na adrese v záhlaví? Android 0.19.0 má adresu pevně nastavenou. Jiná adresa vyžaduje testovací sestavení.
2. Kdo vydá testovací token zařízení a servisní token Cloudflare? Který klient bude povolený a na kterém ověříme zamítnutí přístupu?
3. Projde celých 200 MB přes všechny vrstvy? Android má pro čtení i zápis časový limit 90 sekund. Může server potvrdit uložení a následné vytěžování provést na pozadí?
4. Jak dlouho a pro jakou kombinaci organizace, klienta a zařízení uchováváte klíče idempotence? Co se stane po výměně tokenu, při souběžném opakování nebo při stejném klíči s jiným obsahem?
5. Můžete potvrdit [příklady detailu](#e-status) a [historie](#f-history)? Potřebujeme znát tvar `summary`, `parts`, `createdAt` a okamžik, kdy `review` nebo `error` dovolí nastavit `finished: true`.

**Před nasazením do provozu**

6. Podle čeho poznáte duplicitní doklad v nové dávce? Jak má uživatel opravit už přijatý doklad po opětovném vyfocení?
7. Jak u ZIP počítáte `fileCount`, `position` a limit 200 souborů? Jaký je limit po rozbalení a co vrátíte pro poškozený nebo zaheslovaný archiv?
8. Platí limity podle zařízení, klienta, organizace či IP adresy? Započítávají se opakování a dotazy na stav?
9. Kdo smí zobrazit originály a historii? Jak dlouho se uchovávají a jak při ztrátě telefonu zrušíme přístup jedinému zařízení?

### Jak ověříme připravenost

- [ ] Zařízení vidí jen povolené klienty. Cizí `clientId` ani známé cizí `batchId` neumožní přístup. Zrušený token vrátí `401`.
- [ ] Smíšená dávka vrátí přijatý doklad, duplicitu a odmítnutí s důvodem. V účetní aplikaci ověříme klienta, počet dokladů a pořadí stran PDF.
- [ ] Po ztrátě odpovědi i při souběžném opakování vznikne jediná dávka. Po `413` budou uloženy jen menší dávky. Po `429` se dodrží prodleva.
- [ ] Dávka vytvořená offline se po obnovení připojení odešle. Historie a detail ukážou stejné ID, stav jednotlivých částí a konečné `finished`.

---

## По-русски

[Вопросы к команде бэкенда](#вопросы-к-команде-бэкенда) · [Проверка](#как-проверим-готовность)

Здравствуйте! Просим настроить приём чеков и входящих счетов-фактур из Android в бухгалтерскую систему. Мобильная часть готова и проверена на имитации API. Пожалуйста, сверьте контракт ниже с вашей реализацией, добавьте недостающие функции на бэкенде и предоставьте тестовую среду. Если API отличается, пришлите пример фактического ответа без конфиденциальных данных.

Прямая отправка через API должна работать без электронной почты и ручной загрузки. **Отправка через Gmail остаётся отдельной функцией телефона.** Для неё доработки бэкенда не требуются.

### Что просим подготовить

- [ ] В разделе **Настройки → Мобильные приложения** добавить создание и отзыв токена устройства с префиксом `ctl_dev_`. Настроить список доступных устройству клиентов.
- [ ] Настроить Cloudflare Access для сервисного токена и проверить, что заголовок `Authorization` доходит до API. В каждой операции проверять права на конкретного клиента или пакет, в том числе при запросе только по `batchId`.
- [ ] Реализовать четыре операции ниже. Сохранять принятые файлы, привязывать к нужному клиенту и передавать на обработку. Обеспечить повторную отправку без дубликатов.
- [ ] Предоставить тестового клиента с вымышленными данными. Сообщить, где в бухгалтерской системе появятся документы и кто подтвердит результат проверки. Передать данные доступа отдельно по защищённому каналу.

### Контракт API

Пути в таблице добавляются к базовому адресу в начале документа. Все запросы используют HTTPS и [общие заголовки](#a-headers). API возвращает JSON в UTF-8, включая ошибки. Токен устройства и оба значения Cloudflare нельзя включать в логи, аналитику, сообщения об ошибках и тела ответов.

| Операция | Ожидаемое поведение |
|---|---|
| [`GET /clients`](#b-clients) | `200` и объект с массивом `clients` всех доступных клиентов. У каждого уникальный положительный целочисленный `id` и непустое `name`. Передавайте IČ и DIČ строками, чтобы сохранить начальные нули. Провайдер почтового ящика — `microsoft` или `imap`. Пустой список — `{"clients":[]}`. |
| [`POST /clients/{id}/batches`](#c-upload) | Принимает `multipart/form-data`. После надёжного сохранения возвращает `201`, при повторе — `200` с `replayed: true`. В обоих случаях нужен [результат всего пакета](#d-result) с `batchId` и результатом каждого файла. |
| [`GET /batches/{batchId}`](#e-status) | `200` и подробности того же пакета, включая результаты приёма, текущие статусы, части разделённых PDF, `summary` и `finished`. В пути используется UUID, присвоенный сервером. |
| [`GET /clients/{id}/batches?limit=20`](#f-history) | `200` и до 20 последних пакетов клиента, начиная с самого нового. Предлагаем объект с массивом `batches`. Android также принимает массив без обёртки. |

Телефон обновляет справочник при открытии приложения и по жесту вниз. Он сохраняет список для работы без сети и ищет по названию, IČ и сокращению. Клиента всегда выбирают из списка. Адреса почтовых ящиков для доставки через API не используются.

#### Состав пакета и ограничения

| Поле формы | Правило |
|---|---|
| `files` | От 1 до 200 файлов в порядке отправки. Для каждого файла отдельная часть с одинаковым именем `files`, без квадратных скобок. |
| `kind` | `receipt` — чек, значение по умолчанию. `received` — входящий счёт-фактура. `auto` — тип определяет сервер. Значение действует на весь пакет. |
| `note` | Необязательная заметка в UTF-8, до 500 символов. Пустое поле может отсутствовать. |
| `clientBatchId` | UUID, который телефон создаёт один раз для данного пакета. Должен совпадать с заголовком `Idempotency-Key`. |

Принимайте PDF, JPEG, PNG и ZIP с файлами этих форматов. Проверяйте фактическое содержимое файлов и безопасно обрабатывайте ZIP. Android преобразует HEIC/HEIF в JPEG и передаёт объединённые страницы одного документа в одном многостраничном PDF. Сервер преобразует каждое отдельное изображение в один PDF. Сохраняйте порядок страниц.

Android применяет лимиты **50 000 000 байт на файл** и **200 000 000 байт на всё тело запроса** с учётом разделителей и полей формы. Просим проверить прохождение такого запроса через Cloudflare, прокси и бэкенд. Ограничения частоты — 120 запросов в минуту, до 2 одновременно отправляемых пакетов и 120 пакетов в час.

#### Подтверждение, повторы и статусы

1. Сервер присваивает собственный UUID `batchId` и возвращает исходные `clientBatchId` и `clientId`. Подтверждайте приём только после надёжного сохранения принятых файлов и результата пакета. После корректного ответа `201` или `200` с `batchId` телефон удалит рабочие копии из очереди. Оригиналы останутся в архиве.
2. Если ответ потерялся, телефон повторит тот же пакет с тем же ключом. Верните исходный `batchId`, те же результаты и `replayed: true`. Даже при одновременных запросах не создавайте повторных документов и задач обработки. Значение `duplicate` означает, что документ из нового пакета уже есть в системе. Повтор всего пакета не превращает исходный `created` в `duplicate`.
3. Верните счётчики `fileCount`, `created`, `duplicates`, `rejected` и массив `items`. Нумеруйте `position` с нуля. Для каждого элемента укажите `fileName`, при наличии `archive`, результат `outcome` (`created`, `duplicate`, `rejected`), `documentId`, `code` и `reason`. При отказе дайте понятную причину на чешском языке. При частичном успехе сохраните результаты всех элементов.
4. `status: "complete"` подтверждает приём пакета. О завершении обработки сообщает `finished: true`. Для отдельных документов используйте `pending` (ожидает), `extracting` (извлекаются данные), `review` (нужна проверка), `done` (готово), `error` (ошибка), `split` (разделён), `deleted` (удалён). Для `split` верните части в `items[].parts` с собственным статусом каждой части. Пока открыты подробности незавершённого пакета, Android обновляет их примерно раз в 20 секунд.

#### Ошибки и реакция телефона

Верните [JSON с полями `error` и `message`](#g-errors). Пользователь увидит чешский текст `message`. Если вместо JSON придёт HTML или перенаправление на `*.cloudflareaccess.com`, Android предложит проверить данные Cloudflare. Приложение не следует за перенаправлением.

| HTTP | Что требуется от сервера и как отреагирует Android |
|---|---|
| `401 invalid_token` | Токен устройства недействителен или отозван. Телефон попросит новый. |
| `404 client_not_found` | Клиент больше недоступен. Телефон обновит список клиентов. |
| `413` | **Не сохраняйте ничего из этого пакета.** Телефон разделит несколько файлов на меньшие пакеты с новыми UUID. Один слишком большой файл пользователю придётся уменьшить. |
| `415` | API отклонил формат запроса. Телефон сообщит об ошибке интеграции. |
| `429` | Передайте `Retry-After` в секундах или в формате HTTP-даты. Телефон выждет этот срок и использует тот же ключ. |
| `5xx` или обрыв сети | Телефон повторит запрос с экспоненциально растущей задержкой и тем же UUID. |

### Вопросы к команде бэкенда

**До первого совместного теста**

1. Доступен ли тестовый API по адресу в начале документа? В Android 0.19.0 адрес закреплён в коде. Для другого адреса понадобится тестовая сборка.
2. Кто выдаст тестовый токен устройства и сервисный токен Cloudflare? К какому клиенту откроем доступ и на каком проверим отказ?
3. Пройдут ли 200 МБ через все уровни? В Android тайм-ауты чтения и записи составляют по 90 секунд. Может ли сервер подтвердить сохранение и продолжить извлечение данных в фоне?
4. Как долго хранятся ключи идемпотентности и какова их область действия по организации, клиенту и устройству? Что произойдёт при замене токена, одновременных повторах или отправке другого содержимого с тем же ключом?
5. Подтверждаете ли вы [пример детализации](#e-status) и [пример истории](#f-history)? Нужно согласовать структуру `summary`, `parts`, `createdAt` и момент, когда при `review` или `error` можно вернуть `finished: true`.

**До запуска в работу**

6. Как определяется дубликат документа в новом пакете? Как пользователь сможет исправить уже принятый документ после пересъёмки?
7. Как для ZIP считаются `fileCount`, `position` и ограничение в 200 файлов? Каков лимит после распаковки и что придёт в ответ на повреждённый или защищённый паролем архив?
8. Лимиты действуют на устройство, клиента, организацию или IP-адрес? Учитываются ли повторы и запросы статуса?
9. Кто сможет просматривать оригиналы и историю? Сколько они хранятся и как при потере телефона отозвать доступ только у этого устройства?

### Как проверим готовность

- [ ] Устройство видит только разрешённых клиентов. Чужой `clientId` и известный чужой `batchId` не дают доступа. Отозванный токен возвращает `401`.
- [ ] Смешанный пакет возвращает принятый документ, дубликат и отказ с причиной. В бухгалтерской системе проверяем клиента, число документов и порядок страниц PDF.
- [ ] При потере ответа и одновременных повторах создаётся один пакет. После `413` сохраняются только меньшие пакеты. После `429` соблюдается задержка.
- [ ] Пакет, созданный без сети, отправляется после восстановления связи. История и подробности показывают один и тот же ID, статусы частей и итоговое значение `finished`.

---

## HTTP, JSON

[Česky](#česky) · [По-русски](#по-русски)

Všechny údaje jsou fiktivní. Příklady E a F představují návrh struktury k potvrzení.

Все данные вымышлены. Структуру примеров E и F предлагаем согласовать.

```mermaid
sequenceDiagram
    participant M as Android
    participant A as Ingest API
    participant Q as Zpracování / Обработка
    M->>A: GET /clients
    A-->>M: 200 clients
    M->>A: POST /clients/12/batches · key K
    A->>Q: batchId B
    A--xM: 201 · ztracená odpověď / ответ потерян
    M->>A: POST /clients/12/batches · key K
    A-->>M: 200 · batchId B · replayed true
    M->>A: GET /batches/B
    A-->>M: 200 · finished false
    Q-->>A: Výsledky / Результаты
    M->>A: GET /batches/B
    A-->>M: 200 · finished true
```

### A. Headers

Pro každý požadavek / Для каждого запроса

```http
Authorization: Bearer <DEVICE_TOKEN>
CF-Access-Client-Id: <CF_CLIENT_ID>
CF-Access-Client-Secret: <CF_CLIENT_SECRET>
Accept: application/json
```

### B. Clients

`GET /clients` → `200 OK`

```json
{
  "clients": [
    {
      "id": 12,
      "name": "Ukázková firma s.r.o.",
      "ic": "00123456",
      "dic": "CZ00123456",
      "abbreviation": "UKF",
      "mailboxes": [
        {
          "id": 1,
          "label": "Účetnictví",
          "provider": "imap",
          "address": "doklady@example.test",
          "enabled": true
        }
      ],
      "emails": ["doklady@example.test"]
    }
  ]
}
```

### C. Upload

Ukázka multipart požadavku. Zástupné hodnoty v lomených závorkách nahraďte údaji a binárním obsahem souborů.

Пример multipart-запроса. Вместо обозначений в угловых скобках передаются данные доступа и двоичное содержимое файлов.

```http
POST /api/ingest/v1/clients/12/batches HTTP/1.1
Host: cfo.here
Authorization: Bearer <DEVICE_TOKEN>
CF-Access-Client-Id: <CF_CLIENT_ID>
CF-Access-Client-Secret: <CF_CLIENT_SECRET>
Accept: application/json
Idempotency-Key: 28c6fe3e-386e-4e15-8a40-8ed386df79b1
Content-Type: multipart/form-data; boundary=28c6fe3e-386e-4e15-8a40-8ed386df79b1

--28c6fe3e-386e-4e15-8a40-8ed386df79b1
Content-Disposition: form-data; name="kind"

auto
--28c6fe3e-386e-4e15-8a40-8ed386df79b1
Content-Disposition: form-data; name="clientBatchId"

28c6fe3e-386e-4e15-8a40-8ed386df79b1
--28c6fe3e-386e-4e15-8a40-8ed386df79b1
Content-Disposition: form-data; name="note"

Testovací dávka
--28c6fe3e-386e-4e15-8a40-8ed386df79b1
Content-Disposition: form-data; name="files"; filename="1-scan.pdf"
Content-Type: application/pdf

<PDF_BYTES>
--28c6fe3e-386e-4e15-8a40-8ed386df79b1
Content-Disposition: form-data; name="files"; filename="2-scan.jpg"
Content-Type: image/jpeg

<JPEG_BYTES>
--28c6fe3e-386e-4e15-8a40-8ed386df79b1
Content-Disposition: form-data; name="files"; filename="3-scan.png"
Content-Type: image/png

<INVALID_PNG_BYTES>
--28c6fe3e-386e-4e15-8a40-8ed386df79b1--
```

### D. Result

`201 Created` · První přijetí / Первый приём

```json
{
  "batchId": "4ee68d1d-7f51-4931-b020-21b9f4d44782",
  "clientBatchId": "28c6fe3e-386e-4e15-8a40-8ed386df79b1",
  "clientId": 12,
  "status": "complete",
  "fileCount": 3,
  "created": 1,
  "duplicates": 1,
  "rejected": 1,
  "items": [
    {
      "position": 0, "fileName": "1-scan.pdf", "archive": null,
      "outcome": "created", "documentId": 501, "code": null, "reason": null
    },
    {
      "position": 1, "fileName": "2-scan.jpg", "archive": null,
      "outcome": "duplicate", "documentId": 402, "code": null, "reason": null
    },
    {
      "position": 2, "fileName": "3-scan.png", "archive": null,
      "outcome": "rejected", "documentId": null,
      "code": "invalid_image", "reason": "Obrázek je poškozený."
    }
  ]
}
```

`200 OK` · Při opakování vraťte celý objekt výše s doplněným polem `"replayed": true`.

При повторе верните весь объект выше с дополнительным полем `"replayed": true`.

### E. Status

`GET /batches/4ee68d1d-7f51-4931-b020-21b9f4d44782` → `200 OK`

V příkladu se v souhrnu počítají koncové položky včetně částí, bez jejich rodiče.

В примере сводка учитывает конечные элементы, включая части без разделённого родительского документа.

```json
{
  "batchId": "4ee68d1d-7f51-4931-b020-21b9f4d44782",
  "clientBatchId": "28c6fe3e-386e-4e15-8a40-8ed386df79b1",
  "clientId": 12,
  "status": "complete",
  "fileCount": 3,
  "created": 1,
  "duplicates": 1,
  "rejected": 1,
  "finished": false,
  "summary": {"done": 2, "extracting": 1, "error": 1},
  "items": [
    {
      "position": 0, "fileName": "1-scan.pdf", "archive": null,
      "outcome": "created", "documentId": 501, "code": null, "reason": null,
      "state": "split",
      "parts": [
        {"documentId": 502, "fileName": "1-scan-1.pdf", "state": "done"},
        {"documentId": 503, "fileName": "1-scan-2.pdf", "state": "extracting"}
      ]
    },
    {
      "position": 1, "fileName": "2-scan.jpg", "archive": null,
      "outcome": "duplicate", "documentId": 402, "code": null, "reason": null,
      "state": "done"
    },
    {
      "position": 2, "fileName": "3-scan.png", "archive": null,
      "outcome": "rejected", "documentId": null,
      "code": "invalid_image", "reason": "Obrázek je poškozený.", "state": "error"
    }
  ]
}
```

### F. History

`GET /clients/12/batches?limit=20` → `200 OK`

```json
{
  "batches": [
    {
      "batchId": "4ee68d1d-7f51-4931-b020-21b9f4d44782",
      "clientBatchId": "28c6fe3e-386e-4e15-8a40-8ed386df79b1",
      "clientId": 12,
      "createdAt": "2026-12-17T10:15:00Z",
      "status": "complete",
      "fileCount": 3,
      "finished": false,
      "summary": {"done": 2, "extracting": 1, "error": 1}
    }
  ]
}
```

### G. Errors

`401 Unauthorized`

```json
{"error":"invalid_token","message":"Token zařízení je neplatný nebo byl zrušen."}
```

`404 Not Found`

```json
{"error":"client_not_found","message":"Klient nebyl nalezen nebo k němu nemáte přístup."}
```

`429 Too Many Requests` · Příklad prodlevy / Пример задержки

```http
HTTP/1.1 429 Too Many Requests
Content-Type: application/json; charset=utf-8
Retry-After: 60

{"error":"rate_limited","message":"Zkuste to znovu za 60 sekund."}
```

[Česky](#česky) · [По-русски](#по-русски)
