# Příjem dokladů z Androidu

**Ingest API v1** · Android 0.19.0 · `https://cfo.here/api/ingest/v1`

[Kontrakt API](#kontrakt-api) · [Otázky pro backend](#otázky-pro-backend) · [Ověření](#jak-ověříme-připravenost) · [Příklady HTTP a JSON](#příklady-http-a-json)

Dobrý den, prosíme o zprovoznění příjmu účtenek a přijatých faktur z Androidu do účetní aplikace. Mobilní část je připravená a otestovaná proti simulovanému API. Prosíme o kontrolu níže uvedeného kontraktu, doplnění chybějících funkcí na backendu a zpřístupnění testovacího prostředí. Pokud se vaše API liší, pošlete nám prosím příklad skutečné odpovědi bez citlivých údajů.

Přímé odeslání přes API má fungovat bez e-mailu a ručního nahrávání. **Odeslání přes Gmail zůstává samostatnou volbou v telefonu.** Backend pro něj nemusí nic implementovat.

## Co prosíme připravit

- [ ] V **Nastavení → Mobilní aplikace** umožnit vytvoření a zneplatnění tokenu zařízení s předponou `ctl_dev_`. Určit, ke kterým klientům má zařízení přístup.
- [ ] Nastavit Cloudflare Access pro servisní token a ověřit, že se hlavička `Authorization` dostane až k API. Na každé operaci ověřit oprávnění ke konkrétnímu klientovi nebo dávce, včetně dotazu podle samotného `batchId`.
- [ ] Zprovoznit čtyři operace níže. Přijaté soubory bezpečně uložit, přiřadit správnému klientovi a předat ke zpracování. Zajistit opakování bez duplicit.
- [ ] Zpřístupnit testovacího klienta s fiktivními daty. Sdělte nám prosím, kde v účetní aplikaci najdeme přijaté doklady a kdo potvrdí výsledek testu. Přístupové údaje předejte odděleně bezpečným kanálem.

## Kontrakt API

Cesty v tabulce navazují na základní adresu v záhlaví. Všechny požadavky používají HTTPS a [společné hlavičky](#a-hlavičky). API vrací JSON v UTF-8 včetně chyb. Token zařízení ani oba údaje Cloudflare nesmějí být v protokolech, analytice, chybových hlášeních ani tělech odpovědí.

| Operace | Očekávané chování |
|---|---|
| [`GET /clients`](#b-seznam-klientů) | `200` a objekt s polem `clients`, které obsahuje všechny dostupné klienty. Každý má jedinečné kladné celočíselné `id` a neprázdné `name`. IČ a DIČ posílejte jako řetězce kvůli počátečním nulám. Poskytovatel schránky je `microsoft` nebo `imap`. Prázdný seznam je `{"clients":[]}`. |
| [`POST /clients/{id}/batches`](#c-odeslání-dávky) | Přijme `multipart/form-data`. Po bezpečném uložení vrátí `201`, při opakování `200` s `replayed: true`. V obou případech vrátí [výsledek celé dávky](#d-výsledek-příjmu) včetně `batchId` a výsledku každého souboru. |
| [`GET /batches/{batchId}`](#e-stav-dávky) | `200` a detail stejné dávky včetně výsledků příjmu, aktuálních stavů, částí rozdělených PDF, `summary` a `finished`. V cestě je UUID přidělené serverem. |
| [`GET /clients/{id}/batches?limit=20`](#f-historie-dávek) | `200` a nejvýše 20 posledních dávek klienta od nejnovější. Navrhujeme objekt s polem `batches`. Android umí přečíst také samotné pole. |

Telefon obnovuje seznam při otevření aplikace a tahem dolů. Ukládá ho pro práci offline a vyhledává podle názvu, IČ a zkratky. Klient se vždy vybírá ze seznamu. Adresy schránek neslouží k doručení přes API.

### Obsah dávky a limity

| Pole formuláře | Pravidlo |
|---|---|
| `files` | 1 až 200 souborů v pořadí odeslání. Pro každý soubor samostatná část se stejným názvem `files`, bez hranatých závorek. |
| `kind` | `receipt` – účtenka, výchozí hodnota. `received` – přijatá faktura. `auto` – typ určí server. Platí pro celou dávku. |
| `note` | Nepovinná poznámka v UTF-8, nejvýše 500 znaků. Prázdné pole může chybět. |
| `clientBatchId` | UUID vytvořené v telefonu jednou pro danou dávku. Musí se shodovat s hlavičkou `Idempotency-Key`. |

Přijímejte PDF, JPEG, PNG a ZIP obsahující tyto formáty. Ověřte skutečný obsah a bezpečně zpracujte ZIP. Android převede HEIC/HEIF na JPEG a spojené stránky jednoho dokladu odešle jako jedno vícestránkové PDF. Server převede každý samostatný obrázek na jedno PDF. Zachovejte pořadí stránek.

Android počítá **50 000 000 bajtů na soubor** a **200 000 000 bajtů na celé tělo požadavku** včetně hranic a polí formuláře. Prosíme ověřit průchod přes Cloudflare, proxy i backend. Limity provozu jsou 120 požadavků za minutu, nejvýše 2 souběžně odesílané dávky a 120 dávek za hodinu.

### Potvrzení, opakování a stav

1. Server přidělí vlastní UUID `batchId` a vrátí původní `clientBatchId` a `clientId`. Potvrzení odešlete až po trvalém uložení přijatých souborů a výsledku dávky. Po platné odpovědi `201` nebo `200` s `batchId` telefon smaže pracovní kopie z fronty. Originály v archivu zůstanou.
2. Pokud se odpověď ztratí, telefon zopakuje stejnou dávku se stejným klíčem. Vraťte původní `batchId`, stejné výsledky a `replayed: true`. Ani při souběhu nevytvářejte další doklady ani úlohy zpracování. Hodnota `duplicate` označuje již existující doklad v nové dávce. Opakování celé dávky nemění původní `created` na `duplicate`.
3. Vraťte počty `fileCount`, `created`, `duplicates`, `rejected` a pole `items`. Číslujte `position` od nuly. U každé položky uveďte `fileName`, případný `archive`, `outcome` (`created`, `duplicate`, `rejected`), `documentId`, `code` a `reason`. Při odmítnutí přidejte srozumitelný důvod v češtině. Při částečném úspěchu zachovejte výsledky všech položek.
4. `status: "complete"` potvrzuje příjem dávky. Dokončení zpracování oznamuje `finished: true`. V detailu používejte `pending` (čeká), `extracting` (vytěžování), `review` (ke kontrole), `done` (hotovo), `error` (chyba), `split` (rozděleno), `deleted` (smazáno). U `split` vraťte části v `items[].parts` s vlastním stavem. Při otevřeném detailu Android obnovuje nedokončenou dávku přibližně po 20 sekundách.

### Chyby a reakce telefonu

Vraťte [JSON s poli `error` a `message`](#g-chyby). Uživatel uvidí český text `message`. Při přesměrování na `*.cloudflareaccess.com` nebo HTML místo JSON Android upozorní na údaje Cloudflare. Přesměrování nenásleduje.

| HTTP | Co potřebujeme od serveru a co udělá Android |
|---|---|
| `401 invalid_token` | Neplatný nebo zrušený token zařízení. Telefon požádá o nový. |
| `404 client_not_found` | Klient již není dostupný. Telefon obnoví seznam klientů. |
| `413` | **Z této dávky nic neukládejte.** Telefon rozdělí více souborů do menších dávek s novými UUID. Jediný příliš velký soubor musí uživatel zmenšit. |
| `415` | API odmítlo formát požadavku. Telefon oznámí chybu integrace. |
| `429` | Pošlete `Retry-After` v sekundách nebo jako datum HTTP. Telefon počká a použije stejný klíč. |
| `5xx` nebo výpadek sítě | Telefon zopakuje požadavek s exponenciálně rostoucí prodlevou a stejným UUID. |

## Otázky pro backend

**Před prvním společným testem**

1. Je testovací API dostupné na adrese v záhlaví? Android 0.19.0 má adresu pevně nastavenou. Jiná adresa vyžaduje testovací sestavení.
2. Kdo vydá testovací token zařízení a servisní token Cloudflare? Který klient bude povolený a na kterém ověříme zamítnutí přístupu?
3. Projde celých 200 MB přes všechny vrstvy? Android má pro čtení i zápis časový limit 90 sekund. Může server potvrdit uložení a následné vytěžování provést na pozadí?
4. Jak dlouho a pro jakou kombinaci organizace, klienta a zařízení uchováváte klíče idempotence? Co se stane po výměně tokenu, při souběžném opakování nebo při stejném klíči s jiným obsahem?
5. Můžete potvrdit [příklady detailu](#e-stav-dávky) a [historie](#f-historie-dávek)? Potřebujeme znát tvar `summary`, `parts`, `createdAt` a okamžik, kdy `review` nebo `error` dovolí nastavit `finished: true`.

**Před nasazením do provozu**

6. Podle čeho poznáte duplicitní doklad v nové dávce? Jak má uživatel opravit už přijatý doklad po opětovném vyfocení?
7. Jak u ZIP počítáte `fileCount`, `position` a limit 200 souborů? Jaký je limit po rozbalení a co vrátíte pro poškozený nebo zaheslovaný archiv?
8. Platí limity podle zařízení, klienta, organizace či IP adresy? Započítávají se opakování a dotazy na stav?
9. Kdo smí zobrazit originály a historii? Jak dlouho se uchovávají a jak při ztrátě telefonu zrušíme přístup jedinému zařízení?

## Jak ověříme připravenost

- [ ] Zařízení vidí jen povolené klienty. Cizí `clientId` ani známé cizí `batchId` neumožní přístup. Zrušený token vrátí `401`.
- [ ] Smíšená dávka vrátí přijatý doklad, duplicitu a odmítnutí s důvodem. V účetní aplikaci ověříme klienta, počet dokladů a pořadí stran PDF.
- [ ] Po ztrátě odpovědi i při souběžném opakování vznikne jediná dávka. Po `413` budou uloženy jen menší dávky. Po `429` se dodrží prodleva.
- [ ] Dávka vytvořená offline se po obnovení připojení odešle. Historie a detail ukážou stejné ID, stav jednotlivých částí a konečné `finished`.

---

## Příklady HTTP a JSON

Všechny údaje jsou fiktivní. Příklady E a F představují návrh struktury k potvrzení.

```mermaid
sequenceDiagram
    participant M as Android
    participant A as Ingest API
    participant Q as Zpracování
    M->>A: GET /clients
    A-->>M: 200 clients
    M->>A: POST /clients/12/batches · klíč K
    A->>Q: batchId B
    A--xM: 201 · ztracená odpověď
    M->>A: POST /clients/12/batches · klíč K
    A-->>M: 200 · batchId B · replayed true
    M->>A: GET /batches/B
    A-->>M: 200 · finished false
    Q-->>A: Výsledky
    M->>A: GET /batches/B
    A-->>M: 200 · finished true
```

### A. Hlavičky

Pro každý požadavek

```http
Authorization: Bearer <DEVICE_TOKEN>
CF-Access-Client-Id: <CF_CLIENT_ID>
CF-Access-Client-Secret: <CF_CLIENT_SECRET>
Accept: application/json
```

### B. Seznam klientů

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

### C. Odeslání dávky

Ukázka multipart požadavku. Zástupné hodnoty v lomených závorkách nahraďte údaji a binárním obsahem souborů.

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

### D. Výsledek příjmu

`201 Created` · První přijetí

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

### E. Stav dávky

`GET /batches/4ee68d1d-7f51-4931-b020-21b9f4d44782` → `200 OK`

V příkladu se v souhrnu počítají koncové položky včetně částí, bez jejich rodiče.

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

### F. Historie dávek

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

### G. Chyby

`401 Unauthorized`

```json
{"error":"invalid_token","message":"Token zařízení je neplatný nebo byl zrušen."}
```

`404 Not Found`

```json
{"error":"client_not_found","message":"Klient nebyl nalezen nebo k němu nemáte přístup."}
```

`429 Too Many Requests` · Příklad prodlevy

```http
HTTP/1.1 429 Too Many Requests
Content-Type: application/json; charset=utf-8
Retry-After: 60

{"error":"rate_limited","message":"Zkuste to znovu za 60 sekund."}
```
