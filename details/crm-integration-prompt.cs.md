# Jak odesílat dávky účtenek z aplikace pro Android do CRM přes Cloudflare Tunnel

> **V TÉTO RELACI JE ZAKÁZÁNO PROVÁDĚT JAKÉKOLI ZMĚNY V CRM. Smíš pouze číst dostupné podklady a odpovědět textem v chatu.** Zákaz se vztahuje na produkční, testovací i lokální prostředí a také na infrastrukturu Cloudflare.

- Nevytvářej ani neupravuj soubory, větve, commity, úkoly ani pull requesty. Neměň kód, databáze, data, úložiště, nastavení, oprávnění, směrování, DNS ani konfiguraci služeb Cloudflare Tunnel a Cloudflare Access. Nevytvářej uživatelské účty, klíče ani tokeny.
- Nespouštěj aplikaci, migrace, sestavení, testy, nasazení ani příkazy, které mění stav systému. Neposílej požadavky do CRM ani do služeb Cloudflare, nenahrávej soubory a neověřuj dostupnost adres. Příklady požadavků uváděj pouze jako text.
- Prostuduj dostupné zdrojové kódy, schémata, dokumentaci a anonymizované příklady konfigurace. Neotvírej soubory s tajnými údaji ani skutečné účtenky. Do odpovědi nezahrnuj osobní údaje, hesla, soubory cookie, klíče ani hodnoty tokenů.
- Pokud by ověření vyžadovalo přístup k běžícímu systému nebo změnu nastavení, pouze popiš, co musí potvrdit správce. I když je řešení zřejmé, ponech jeho realizaci na samostatnou relaci.

## Zadání

Pracuješ na našem CRM. Zjisti, zda už nyní můžeme z aplikace pro Android odesílat do CRM dávky účtenek a co bude potřeba k bezpečné integraci. Jediným známým požadavkem na síťové připojení je přenos přes HTTPS prostřednictvím Cloudflare Tunnel. Zatím nevíme, zda je nastaveno příslušné směrování, zda se používá Cloudflare Access ani zda je k dispozici API pro nahrávání souborů a vhodné úložiště.

Začni stručným shrnutím bodů A–D pro vlastníka systému. Poté připrav technický návod pro vývojáře aplikace pro Android. Každý závěr označ jako **„ověřeno“**, **„nepodařilo se zjistit“** nebo **„návrh“**. Ověřené funkce dolož odkazy na příslušné soubory a funkce ve zdrojovém kódu nebo na dokumentaci. Pokud v dostupných podkladech nějaká informace chybí, uveď, kdo ji může doplnit.

## Co už aplikace pro Android umí

Repozitář aplikace pro Android najdeš na adrese [https://github.com/medin-misha/vlad-receipts](https://github.com/medin-misha/vlad-receipts) ve větvi `main`. Pokud k němu máš přístup, otevři ho pouze pro čtení. Začni souborem [README](https://github.com/medin-misha/vlad-receipts/blob/main/README.md) a [zdrojovým kódem aplikace](https://github.com/medin-misha/vlad-receipts/tree/main/app/src/main/java/dev/vlad/receipts). V souboru `ReceiptStore.kt` se podívej, jak se vytváří PDF. V souboru `SeriesStore.kt` zjisti, jak se ukládají identifikátory a pořadí účtenek. V souboru `ReceiptsModel.kt` se podívej, jak uživatel přidává účtenky do existující dávky a jak může účtenku vyfotit znovu. Pokud repozitář není dostupný, vycházej z následujícího popisu a uveď, že se zdrojový kód aplikace nepodařilo ověřit.

Aplikace `dev.vlad.receipts` je napsaná v Kotlinu pro Android 10 a novější. Každou účtenku ukládá jako samostatný jednostránkový soubor PDF, který obsahuje obrázek bez textové vrstvy. Aplikace zná název a velikost souboru a může ho číst jako datový proud. Lokální URI se schématem `content://` slouží pouze telefonu. Do CRM je potřeba přenést samotný obsah souboru PDF.

Každá dávka má stálé UUID, název, čas vytvoření a uspořádaný seznam účtenek. Každá účtenka má vlastní UUID a volitelný název. Do dávky lze později přidávat další účtenky. Jednotlivé účtenky lze přejmenovat, znovu vyfotit nebo smazat. Při opětovném vyfocení zůstává UUID účtenky stejné, ale obsah PDF se změní. Aplikace zatím neeviduje verze souborů ani stav synchronizace. Dosud nepodporuje síťovou komunikaci ani přihlášení do CRM.

## A. Kam lze v CRM nahrávat účtenky?

1. Lze k tomuto účelu využít některou ze stávajících sekcí pro výdaje, dokumenty, přílohy nebo příchozí soubory? Kde zaměstnanec nahrané účtenky uvidí? Popiš, jak se tam v uživatelském rozhraní dostane.
2. Má tato sekce API, které může využít mobilní aplikace? Popiš zvlášť možnosti webového rozhraní a možnosti API. Kde je v kódu definována cesta k příslušnému koncovému bodu, kde se požadavek zpracovává, kde se kontrolují oprávnění a kde se soubor ukládá?
3. K jakému typu záznamu se účtenka přiřazuje? Lze přenést celou dávku, zachovat pořadí účtenek a později přidat další PDF? Které identifikátory musí mobilní aplikace znát a odkud je získá?

## B. Jak se budou účtenky ukládat?

1. Kde se ukládají původní soubory PDF a kde jejich metadata? Jak jsou navzájem propojeny soubor, dávka, organizace, zaměstnanec a záznam v CRM? Které údaje musí odeslat telefon a které CRM zjistí samo?
2. Kdo může soubory prohlížet, stahovat, nahrazovat a mazat? Jak jsou oddělena data jednotlivých organizací? Jak dlouho se data uchovávají a jaká pravidla platí pro zálohování, mazání, obnovu a audit?
3. Jak postupovat při doplnění již odeslané dávky, změně názvu, opětovném vyfocení nebo smazání účtenky? Rozliš opakované doručení stejného PDF a novou verzi účtenky se stejným UUID. Uveď, o čem musí rozhodnout vlastník systému. Nepředpokládej, že smazání účtenky v telefonu opravňuje aplikaci ke smazání originálu v CRM.

## C. Jak bezpečně přenášet PDF přes Cloudflare Tunnel?

1. Popiš cestu požadavku od telefonu až do úložiště. Vysvětli zvlášť úlohu služby Cloudflare Tunnel, služby Cloudflare Access, pokud se používá, a kontroly oprávnění v CRM. Kde a jak se ověřuje totožnost zaměstnance, jeho příslušnost k organizaci a oprávnění nahrát soubor ke konkrétnímu vybranému záznamu?
2. Doporuč jeden vhodný způsob přihlášení pro Android. Pokud je k dispozici OAuth/OIDC, posuď přihlášení přes systémový prohlížeč pomocí autorizačního toku Authorization Code s PKCE S256. Jak aplikace získá přístup, jak bezpečně uloží a obnoví přístupové údaje a jak lze přístup odvolat? Jak postupovat při ztrátě telefonu?
3. Pokud je zapnutý Cloudflare Access, jak po přihlášení autorizovat samotný HTTP požadavek, kterým aplikace nahrává soubor? Kde se ověřuje podpis tokenu, jeho vydavatel, zamýšlený příjemce a doba platnosti? Jak aplikace rozliší přihlašovací stránku nebo zamítnutí přístupu ze strany Cloudflare od odpovědi CRM? Pokud je potřeba zprostředkující server, vysvětli proč.
4. Nenavrhuj ukládat do APK heslo, sdílený klíč API, tajnou část servisního tokenu Cloudflare ani token tunelu. Nenavrhuj vypnutí ověřování TLS, obcházení služby Access ani zpřístupnění serveru přímo z internetu.
5. Jaká omezení velikosti souborů, četnosti požadavků a doby nahrávání platí v jednotlivých částech přenosu? Jak se ověřuje obsah PDF a název souboru? Jak je omezeno stahování? Jak se zabrání tomu, aby se do protokolů dostaly dokumenty, tokeny nebo osobní údaje?

## D. Jaké funkce je potřeba do CRM doplnit?

Uveď minimální úpravy potřebné pro první funkční scénář. U každé popiš, co lze využít už nyní, co chybí, kdo za úpravu odpovídá a jak bude možné později ověřit její funkčnost. Rozděl úkoly na úpravy CRM, nastavení Cloudflare a práci na aplikaci pro Android. Pokud už CRM vše potřebné podporuje, vysvětli, jak stávající funkce využít. Nic neimplementuj.

Rozeber následující příklad. Dávka obsahuje tři účtenky. První byla přijata. Druhou server uložil, ale odpověď do telefonu nedorazila. Třetí se nepodařilo nahrát. Později zaměstnanec znovu vyfotil druhou účtenku a přidal čtvrtou. Jak aplikace zjistí stav každého souboru, odešle chybějící soubory, zabrání vzniku duplicit a rozliší nahrazení souboru od opakovaného odeslání? Kdy může uživateli zobrazit zprávu „Dávka byla odeslána“?

## Co předat vývojáři aplikace pro Android

- Doporuč pořadí požadavků při odesílání jedné dávky. Upřesni, zda soubory odesílat jednotlivě, nebo společně, jak získat identifikátory dávky a dokumentů a jak ověřit stav dávky, pokud se podaří nahrát jen některé soubory.
- U každé operace uveď testovací adresu HTTPS nebo její šablonu, metodu HTTP, cestu, hlavičky, formát těla požadavku, název pole pro soubor, typ MIME `application/pdf`, metadata, omezení a časové limity. Jasně označ, kde popisuješ stávající API a kde navrhuješ nové.
- Uveď příklad příkazu cURL se smyšlenými údaji a příklady odpovědí ve formátu JSON. Popiš, podle čeho aplikace pozná, že server soubor definitivně přijal, jak zjistí stav asynchronního zpracování a jak má řešit opakované požadavky a konflikty verzí. Pokud se používá klíč idempotence, uveď rozsah jeho platnosti a dobu uchovávání.
- Sestav tabulku s doporučeným postupem aplikace pro každý z těchto případů — vypršení platnosti přihlášení, zamítnutí přístupu, poškozené PDF, překročení limitu velikosti souboru, duplicita, překročení povolené četnosti požadavků, chyba serveru a přerušení spojení.
- Navrhni plán budoucího ověření v testovacím prostředí s fiktivními účtenkami ve formátu PDF. Zahrň i ověření oddělení dat jednotlivých organizací a opakovaného odeslání. **V této relaci žádné z těchto kontrol neprováděj.**
